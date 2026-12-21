package web;

import config.NodeConfig;
import crypto.HashUtils;
import dto.ApiResponse;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.TwoFactorSetupResponse;
import dto.auth.UserProfileResponse;
import dto.share.CreateShareLinkRequest;
import dto.share.ShareLinkResponse;
import exception.CloudException;
import io.javalin.Javalin;
import io.javalin.http.Context;
import model.FileMetadata;
import model.SharePermission;
import network.upnp.PortForwardingService;
import protocol.ErrorCode;
import repository.CloudItemRepository;
import repository.FirewallRepository;
import repository.ShareLinkRepository;
import repository.UserRepository;
import service.ChunkStorageService;
import util.MimeTypeUtils;
import util.NetworkIpUtils;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

public class EmbeddedWebServer implements AutoCloseable {

    private final NodeConfig config;
    private final CloudItemRepository itemRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final ChunkStorageService localStorageService;
    private final PortForwardingService upnpService;
    private UserRepository userRepository;
    private FirewallRepository firewallRepository;
    private Javalin app;

    public EmbeddedWebServer(
            NodeConfig config,
            CloudItemRepository itemRepository,
            ShareLinkRepository shareLinkRepository,
            ChunkStorageService localStorageService,
            PortForwardingService upnpService
    ) {
        this.config = config;
        this.itemRepository = itemRepository;
        this.shareLinkRepository = shareLinkRepository;
        this.localStorageService = localStorageService;
        this.upnpService = upnpService;
    }

    public void setUserRepository(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public void setFirewallRepository(FirewallRepository firewallRepository) {
        this.firewallRepository = firewallRepository;
    }

    public void start() {
        if (!config.isMaster()) {
            return;
        }

        this.app = Javalin.create(javalinConfig -> {
            javalinConfig.startup.showJavalinBanner = false;
            javalinConfig.bundledPlugins.enableCors(cors -> cors.addRule(it -> it.anyHost()));
            if (config.isTlsEnabled()) {
                if (config.getTlsKeyStorePath() == null || config.getTlsKeyStorePassword().isEmpty()) {
                    throw new IllegalStateException("TLS is enabled but the node keystore path/password is not configured.");
                }
                SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
                sslContextFactory.setKeyStorePath(config.getTlsKeyStorePath().toString());
                sslContextFactory.setKeyStorePassword(config.getTlsKeyStorePassword());
                javalinConfig.jetty.addConnector((server, httpConfiguration) -> {
                    httpConfiguration.addCustomizer(new SecureRequestCustomizer());
                    ServerConnector connector = new ServerConnector(
                            server,
                            new SslConnectionFactory(sslContextFactory, HttpVersion.HTTP_1_1.asString()),
                            new HttpConnectionFactory(httpConfiguration)
                    );
                    connector.setPort(config.getWebPort());
                    return connector;
                });
            }

            javalinConfig.routes.get("/", ctx -> ctx.result("Private Cloud Master Node is Online!"));
            javalinConfig.routes.post("/api/v1/auth/login", this::handleLogin);
            javalinConfig.routes.post("/api/v1/auth/2fa/setup", this::handleTwoFactorSetup);
            javalinConfig.routes.post("/api/v1/auth/2fa/confirm", this::handleTwoFactorConfirm);
            javalinConfig.routes.post("/api/v1/auth/2fa/disable", this::handleTwoFactorDisable);
            javalinConfig.routes.post("/api/v1/shares", this::handleCreateShareLink);
            javalinConfig.routes.get("/api/v1/admin/firewall", this::handleListFirewallRules);
            javalinConfig.routes.post("/api/v1/admin/firewall", this::handleBlockIp);
            javalinConfig.routes.delete("/api/v1/admin/firewall", this::handleUnblockIp);
            javalinConfig.routes.get("/s/{token}", this::handleAccessShareLink);
            javalinConfig.routes.exception(CloudException.class, (e, ctx) -> {
                ErrorCode errorCode;
                try {
                    errorCode = ErrorCode.valueOf(e.getErrorCode());
                } catch (IllegalArgumentException ignored) {
                    errorCode = ErrorCode.INTERNAL_ERROR;
                }
                int status = switch (errorCode) {
                    case UNAUTHORIZED, INVALID_2FA_CODE -> 401;
                    case ACCESS_DENIED -> 403;
                    default -> 400;
                };
                ctx.status(status).json(ApiResponse.error(errorCode, e.getMessage()));
            });
        });

        this.app.start(config.getWebPort());
        System.out.println("[Web Server] Đang chạy tại cổng " + (config.isTlsEnabled() ? "HTTPS " : "HTTP ") + config.getWebPort());
    }

    private void handleLogin(Context ctx) {
        LoginRequest req = ctx.bodyAsClass(LoginRequest.class);
        if (req.deviceId() == null || req.deviceId().isBlank()) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu deviceId"));
            return;
        }
        AuthResponse response = userRepository.authenticateAgent(req, ctx.ip());
        ctx.json(ApiResponse.ok(response));
    }

    private void handleTwoFactorSetup(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        TwoFactorSetupResponse setup = userRepository.startTwoFactorSetup(user.userId());
        ctx.json(ApiResponse.ok(setup));
    }

    private void handleTwoFactorConfirm(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        TwoFactorCodeRequest req = ctx.bodyAsClass(TwoFactorCodeRequest.class);
        userRepository.confirmTwoFactorSetup(user.userId(), req.code());
        ctx.json(ApiResponse.ok("Đã bật xác thực hai lớp."));
    }

    private void handleTwoFactorDisable(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        TwoFactorCodeRequest req = ctx.bodyAsClass(TwoFactorCodeRequest.class);
        userRepository.disableTwoFactor(user.userId(), req.code());
        ctx.json(ApiResponse.ok("Đã tắt xác thực hai lớp."));
    }

    private void handleCreateShareLink(Context ctx) {
        UserProfileResponse currentUser = requireAuthenticatedUser(ctx);
        if (currentUser == null) return;
        CreateShareLinkRequest req = ctx.bodyAsClass(CreateShareLinkRequest.class);
        if (req.itemId() == null || req.itemId().isBlank()) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu itemId cần chia sẻ"));
            return;
        }
        if (req.permission() == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu quyền chia sẻ"));
            return;
        }
        if (!itemRepository.findOwnerId(req.itemId()).filter(currentUser.userId()::equals).isPresent()) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }

        ShareLinkRepository.ShareLinkEntity created = shareLinkRepository.createShareLink(
                currentUser.userId(),
                req.itemId(),
                req.rawPassword(),
                req.permission(),
                req.expiresAt()
        );

        String extIp = (upnpService != null) ? upnpService.getExternalIpAddress() : null;
        String baseUrl = config.resolveShareBaseUrl(extIp, NetworkIpUtils.getLocalLanIp());
        String fullShareUrl = baseUrl + "/s/" + created.shareToken();

        ShareLinkResponse res = new ShareLinkResponse(
                created.linkId(),
                created.shareToken(),
                fullShareUrl,
                created.permission(),
                created.isPasswordProtected(),
                created.expiresAt()
        );
        ctx.json(ApiResponse.ok(res));
    }

    private void handleListFirewallRules(Context ctx) {
        UserProfileResponse user = requireAdmin(ctx);
        if (user == null) return;
        ctx.json(ApiResponse.ok(firewallRepository.findBlockedIps()));
    }

    private void handleBlockIp(Context ctx) {
        UserProfileResponse user = requireAdmin(ctx);
        if (user == null) return;
        FirewallRuleRequest req = ctx.bodyAsClass(FirewallRuleRequest.class);
        String ipAddress = normalizeIpAddress(req.ipAddress());
        if (ipAddress == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Địa chỉ IP không hợp lệ"));
            return;
        }
        firewallRepository.blockIp(ipAddress, req.reason());
        ctx.status(201).json(ApiResponse.ok("Đã chặn IP."));
    }

    private void handleUnblockIp(Context ctx) {
        UserProfileResponse user = requireAdmin(ctx);
        if (user == null) return;
        String ipAddress = normalizeIpAddress(ctx.queryParam("ip"));
        if (ipAddress == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Địa chỉ IP không hợp lệ"));
            return;
        }
        firewallRepository.unblockIp(ipAddress);
        ctx.json(ApiResponse.ok("Đã bỏ chặn IP."));
    }

    private UserProfileResponse requireAdmin(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user != null && user.role() != model.UserRole.ADMIN) {
            ctx.status(403).json(ApiResponse.error(ErrorCode.ACCESS_DENIED));
            return null;
        }
        if (firewallRepository == null) {
            ctx.status(503).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "Firewall chưa sẵn sàng"));
            return null;
        }
        return user;
    }

    private String normalizeIpAddress(String rawIp) {
        if (rawIp == null || !rawIp.matches("[0-9a-fA-F:.]+")) {
            return null;
        }
        try {
            return InetAddress.getByName(rawIp).getHostAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private UserProfileResponse requireAuthenticatedUser(Context ctx) {
        if (userRepository == null) {
            ctx.status(503).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "Dịch vụ xác thực chưa sẵn sàng"));
            return null;
        }
        String authorization = ctx.header("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            ctx.status(401).json(ApiResponse.error(ErrorCode.UNAUTHORIZED));
            return null;
        }
        UserProfileResponse user = userRepository.findByAccessToken(authorization.substring(7).trim());
        if (user == null) {
            ctx.status(401).json(ApiResponse.error(ErrorCode.UNAUTHORIZED));
        }
        return user;
    }

    private void handleAccessShareLink(Context ctx) {
        String token = ctx.pathParam("token");
        var linkOpt = shareLinkRepository.findByToken(token);

        if (linkOpt.isEmpty()) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.SHARE_LINK_NOT_FOUND));
            return;
        }

        ShareLinkRepository.ShareLinkEntity link = linkOpt.get();

        if (link.isExpired()) {
            ctx.status(410).json(ApiResponse.error(ErrorCode.SHARE_LINK_EXPIRED));
            return;
        }

        if (link.isPasswordProtected()) {
            String inputPwd = ctx.queryParam("pwd");
            if (inputPwd == null) {
                inputPwd = ctx.header("X-Share-Password");
            }
            if (inputPwd == null || inputPwd.isBlank()) {
                ctx.status(401).json(ApiResponse.error(ErrorCode.SHARE_PASSWORD_REQUIRED));
                return;
            }
            if (!link.passwordHash().equals(HashUtils.sha256(inputPwd))) {
                ctx.status(403).json(ApiResponse.error(ErrorCode.SHARE_INVALID_PASSWORD));
                return;
            }
        }

        var locOpt = itemRepository.findFileLocation(link.itemId());
        if (locOpt.isEmpty()) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }

        CloudItemRepository.StoredFileLocation location = locOpt.get();
        FileMetadata meta = location.metadata();

        if (config.getNodeId().equals(location.storageNode().nodeId())) {
            Path physicalFile = localStorageService.resolvePhysicalFilePath(meta.itemId(), meta.versionNumber());
            streamFileWithRangeSupport(ctx, physicalFile, meta, link.permission());
        } else {
            ctx.status(501).result("Đang chuyển tiếp luồng dữ liệu từ Slave Node: " + location.storageNode().nodeName());
        }
    }

    private void streamFileWithRangeSupport(Context ctx, Path filePath, FileMetadata meta, SharePermission permission) {
        if (!Files.exists(filePath)) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }

        try {
            long fileSize = Files.size(filePath);
            String mimeType = (meta.mimeType() != null) ? meta.mimeType() : MimeTypeUtils.detectMimeType(filePath);

            boolean forceDownload = "true".equalsIgnoreCase(ctx.queryParam("download"));
            boolean canPreview = MimeTypeUtils.isPreviewable(mimeType);
            String disposition = (!forceDownload && (permission == SharePermission.VIEW_ONLY || canPreview))
                    ? "inline"
                    : "attachment";

            ctx.header("Content-Type", mimeType);
            ctx.header("Content-Disposition", disposition + "; filename=\"" + meta.itemName() + "\"");
            ctx.header("Accept-Ranges", "bytes");

            String rangeHeader = ctx.header("Range");
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String[] ranges = rangeHeader.substring(6).split("-");
                long start = Long.parseLong(ranges[0]);
                long end = (ranges.length > 1 && !ranges[1].isEmpty()) ? Long.parseLong(ranges[1]) : fileSize - 1;
                long contentLength = end - start + 1;

                ctx.status(206);
                ctx.header("Content-Range", "bytes " + start + "-" + end + "/" + fileSize);
                ctx.header("Content-Length", String.valueOf(contentLength));

                try (RandomAccessFile raf = new RandomAccessFile(filePath.toFile(), "r");
                     OutputStream out = ctx.outputStream()) {
                    raf.seek(start);
                    byte[] buffer = new byte[8192];
                    long remaining = contentLength;
                    while (remaining > 0) {
                        int read = raf.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read == -1) break;
                        out.write(buffer, 0, read);
                        remaining -= read;
                    }
                }
            } else {
                ctx.header("Content-Length", String.valueOf(fileSize));
                try (InputStream in = Files.newInputStream(filePath);
                     OutputStream out = ctx.outputStream()) {
                    in.transferTo(out);
                }
            }
        } catch (Exception e) {
            System.err.println("[Web Server] Lỗi truyền tải file: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        if (app != null) {
            app.stop();
        }
    }

    private record TwoFactorCodeRequest(String code) {}
    private record FirewallRuleRequest(String ipAddress, String reason) {}
}
