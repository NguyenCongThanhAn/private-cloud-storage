package web;

import config.NodeConfig;
import dto.ApiResponse;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.TwoFactorSetupResponse;
import dto.auth.UserProfileResponse;
import dto.share.CreateShareLinkRequest;
import dto.share.ShareLinkResponse;
import dto.sync.SyncChangePage;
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
import service.WebFileService;
import util.MimeTypeUtils;
import util.NetworkIpUtils;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

public class EmbeddedWebServer implements AutoCloseable {

    private static final long DEFAULT_SHARE_LIFETIME_MS = Duration.ofDays(7).toMillis();
    private static final long MAX_SHARE_LIFETIME_MS = Duration.ofDays(365).toMillis();
    private static final long PASSWORD_LOCK_MS = Duration.ofMinutes(15).toMillis();

    private final NodeConfig config;
    private final CloudItemRepository itemRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final ChunkStorageService localStorageService;
    private final PortForwardingService upnpService;
    private UserRepository userRepository;
    private FirewallRepository firewallRepository;
    private WebFileService webFileService;
    private Javalin app;
    private final ScheduledExecutorService trashPurger = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "cloud-trash-purger");
        thread.setDaemon(true);
        return thread;
    });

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

    public void setWebFileService(WebFileService webFileService) {
        this.webFileService = webFileService;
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

            javalinConfig.routes.get("/", ctx -> serveResource(ctx, "/public/index.html", "text/html; charset=utf-8"));
            javalinConfig.routes.get("/app.css", ctx -> serveResource(ctx, "/public/app.css", "text/css; charset=utf-8"));
            javalinConfig.routes.get("/app.js", ctx -> serveResource(ctx, "/public/app.js", "text/javascript; charset=utf-8"));
            javalinConfig.routes.get("/share.js", ctx -> serveResource(ctx, "/public/share.js", "text/javascript; charset=utf-8"));
            javalinConfig.routes.get("/share.css", ctx -> serveResource(ctx, "/public/share.css", "text/css; charset=utf-8"));
            javalinConfig.routes.get("/share/{token}", this::serveSharePage);
            javalinConfig.routes.post("/api/v1/auth/login", this::handleLogin);
            javalinConfig.routes.post("/api/v1/auth/2fa/setup", this::handleTwoFactorSetup);
            javalinConfig.routes.post("/api/v1/auth/2fa/confirm", this::handleTwoFactorConfirm);
            javalinConfig.routes.post("/api/v1/auth/2fa/disable", this::handleTwoFactorDisable);
            javalinConfig.routes.post("/api/v1/shares", this::handleCreateShareLink);
            javalinConfig.routes.get("/api/v1/shares", this::handleListShareLinks);
            javalinConfig.routes.delete("/api/v1/shares/{linkId}", this::handleRevokeShareLink);
            javalinConfig.routes.get("/api/v1/public-shares/{token}/content", this::handleAccessShareContent);
            javalinConfig.routes.get("/api/v1/files", this::handleListFiles);
            javalinConfig.routes.post("/api/v1/files/folders", this::handleCreateFolder);
            javalinConfig.routes.put("/api/v1/files/upload", this::handleUploadFile);
            javalinConfig.routes.get("/api/v1/files/{itemId}/download", this::handleDownloadFile);
            javalinConfig.routes.get("/api/v1/files/{itemId}/versions", this::handleFileVersions);
            javalinConfig.routes.get("/api/v1/files/{itemId}/versions/{version}/download", this::handleDownloadFileVersion);
            javalinConfig.routes.get("/api/v1/files/{itemId}/preview", this::handlePreviewFile);
            javalinConfig.routes.get("/api/v1/trash", this::handleListTrash);
            javalinConfig.routes.post("/api/v1/trash/{itemId}/restore", this::handleRestoreTrashItem);
            javalinConfig.routes.delete("/api/v1/trash/{itemId}", this::handlePermanentlyDeleteTrashItem);
            javalinConfig.routes.get("/api/v1/sync/changes", this::handleListSyncChanges);
            javalinConfig.routes.get("/api/v1/sync/items/{itemId}", this::handleGetSyncedItem);
            javalinConfig.routes.delete("/api/v1/sync/items", this::handleDeleteSyncedItem);
            javalinConfig.routes.put("/api/v1/files/{itemId}", this::handleRenameFile);
            javalinConfig.routes.delete("/api/v1/files/{itemId}", this::handleDeleteFile);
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
                    case FILE_NOT_FOUND -> 404;
                    case QUOTA_EXCEEDED -> 413;
                    case NODE_OFFLINE, NODE_STORAGE_FULL -> 503;
                    default -> 400;
                };
                ctx.status(status).json(ApiResponse.error(errorCode, e.getMessage()));
            });
            javalinConfig.routes.exception(Exception.class, (e, ctx) -> {
                System.err.printf("[Web Server] Unhandled error while handling %s %s%n",
                        ctx.method(), ctx.path());
                e.printStackTrace(System.err);
                ctx.status(500).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR));
            });
        });

        this.app.start(config.getWebPort());
        trashPurger.scheduleWithFixedDelay(() -> {
            if (webFileService == null) return;
            try {
                webFileService.purgeExpiredTrash();
            } catch (RuntimeException e) {
                System.err.println("[Trash] Không thể dọn mục hết hạn: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.HOURS);
        System.out.println("[Web Server] Đang chạy tại cổng " + (config.isTlsEnabled() ? "HTTPS " : "HTTP ") + config.getWebPort());
    }

    private void handleListFiles(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        String parentId = blankToNull(ctx.queryParam("parentId"));
        if (!itemRepository.ownsDirectory(user.userId(), parentId)) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }
        boolean synced = "sync".equalsIgnoreCase(ctx.queryParam("source"));
        ctx.json(ApiResponse.ok(itemRepository.findItemsByOwner(user.userId(), parentId, synced)));
    }

    private void handleCreateFolder(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        CreateFolderRequest req = ctx.bodyAsClass(CreateFolderRequest.class);
        String name = validateItemName(req.name());
        if (name == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Tên thư mục không hợp lệ."));
            return;
        }
        String parentId = blankToNull(req.parentId());
        if (!itemRepository.ownsDirectory(user.userId(), parentId)) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }
        ctx.status(201).json(ApiResponse.ok(itemRepository.createDirectory(user.userId(), parentId, name)));
    }

    private void handleUploadFile(Context ctx) throws IOException {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        String name = validateItemName(ctx.queryParam("name"));
        if (name == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu hoặc sai tên tệp tin."));
            return;
        }
        FileMetadata uploaded = webFileService.upload(
                user.userId(),
                ctx.header("Authorization").substring(7).trim(),
                user,
                blankToNull(ctx.queryParam("parentId")),
                name,
                ctx.req().getInputStream());
        ctx.status(201).json(ApiResponse.ok(uploaded));
    }

    private void handleDownloadFile(Context ctx) throws IOException {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        String itemId = ctx.pathParam("itemId");
        FileMetadata metadata = webFileService.findOwnedFile(user.userId(), itemId);
        String encodedName = URLEncoder.encode(metadata.itemName(), StandardCharsets.UTF_8).replace("+", "%20");
        ctx.header("Content-Type", metadata.mimeType());
        ctx.header("Content-Disposition", "attachment; filename*=UTF-8''" + encodedName);
        ctx.header("Content-Length", String.valueOf(metadata.fileSize()));
        webFileService.download(
                user.userId(),
                ctx.header("Authorization").substring(7).trim(),
                itemId,
                ctx.outputStream());
    }

    private void handlePreviewFile(Context ctx) throws IOException {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        String itemId = ctx.pathParam("itemId");
        FileMetadata metadata = webFileService.findOwnedFile(user.userId(), itemId);
        String mimeType = metadata.mimeType() != null
                ? metadata.mimeType() : MimeTypeUtils.detectByFileName(metadata.itemName());
        if (!MimeTypeUtils.isPreviewable(mimeType) || isActiveContentType(mimeType)) {
            ctx.status(415).json(ApiResponse.error(ErrorCode.PREVIEW_UNSUPPORTED));
            return;
        }
        String encodedName = URLEncoder.encode(metadata.itemName(), StandardCharsets.UTF_8).replace("+", "%20");
        ctx.header("Content-Type", mimeType);
        ctx.header("Content-Disposition", "inline; filename*=UTF-8''" + encodedName);
        ctx.header("Content-Length", String.valueOf(metadata.fileSize()));
        ctx.header("X-Content-Type-Options", "nosniff");
        ctx.header("Cache-Control", "no-store");
        ctx.header("Content-Security-Policy", "sandbox; default-src 'none'; img-src data: blob:; media-src blob:; style-src 'unsafe-inline'");
        webFileService.download(
                user.userId(),
                ctx.header("Authorization").substring(7).trim(),
                itemId,
                ctx.outputStream());
    }

    private void handleFileVersions(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        ctx.json(ApiResponse.ok(
                webFileService.findOwnedFileVersions(user.userId(), ctx.pathParam("itemId"))));
    }

    private void handleDownloadFileVersion(Context ctx) throws IOException {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        int version;
        try {
            version = Integer.parseInt(ctx.pathParam("version"));
        } catch (NumberFormatException e) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Phiên bản tệp không hợp lệ."));
            return;
        }
        if (version <= 0) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Phiên bản tệp không hợp lệ."));
            return;
        }
        FileMetadata metadata = itemRepository.findFileVersionLocation(
                        user.userId(), ctx.pathParam("itemId"), version)
                .map(CloudItemRepository.StoredFileLocation::metadata)
                .orElseThrow(() -> new CloudException("FILE_NOT_FOUND", "Không tìm thấy phiên bản tệp."));
        String encodedName = URLEncoder.encode(metadata.itemName(), StandardCharsets.UTF_8).replace("+", "%20");
        ctx.header("Content-Type", "application/octet-stream");
        ctx.header("Content-Disposition", "attachment; filename*=UTF-8''" + encodedName);
        ctx.header("Content-Length", String.valueOf(metadata.fileSize()));
        ctx.header("X-Content-Type-Options", "nosniff");
        webFileService.download(
                user.userId(),
                ctx.header("Authorization").substring(7).trim(),
                metadata.itemId(),
                version,
                ctx.outputStream());
    }

    private void handleRenameFile(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        RenameItemRequest req = ctx.bodyAsClass(RenameItemRequest.class);
        String name = validateItemName(req.name());
        if (name == null) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Tên mới không hợp lệ."));
            return;
        }
        itemRepository.renameItem(user.userId(), ctx.pathParam("itemId"), name);
        ctx.json(ApiResponse.ok("Đã đổi tên."));
    }

    private void handleDeleteFile(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        itemRepository.softDeleteItem(user.userId(), ctx.pathParam("itemId"));
        ctx.json(ApiResponse.ok("Đã chuyển vào thùng rác."));
    }

    private void handleListTrash(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        ctx.json(ApiResponse.ok(itemRepository.findTrashItems(user.userId())));
    }

    private void handleListSyncChanges(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        long after;
        try {
            String afterValue = ctx.queryParam("after");
            after = afterValue == null || afterValue.isBlank() ? 0L : Long.parseLong(afterValue);
        } catch (NumberFormatException e) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Cursor đồng bộ không hợp lệ."));
            return;
        }
        if (after < 0) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Cursor đồng bộ không hợp lệ."));
            return;
        }
        var changes = itemRepository.findSyncChanges(user.userId(), after, 500);
        long nextCursor = changes.isEmpty() ? after : changes.get(changes.size() - 1).sequence();
        ctx.json(ApiResponse.ok(new SyncChangePage(nextCursor, changes)));
    }

    private void handleDeleteSyncedItem(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        String relativePath = ctx.queryParam("path");
        if (relativePath == null || relativePath.isBlank()) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu đường dẫn cần xóa."));
            return;
        }
        if (!itemRepository.softDeleteSyncedItemByPath(user.userId(), relativePath)) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }
        ctx.json(ApiResponse.ok("Đã chuyển mục đồng bộ vào thùng rác."));
    }

    private void handleGetSyncedItem(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        FileMetadata item = itemRepository.findSyncedItemByOwner(user.userId(), ctx.pathParam("itemId"))
                .orElseThrow(() -> new CloudException("FILE_NOT_FOUND", "Không tìm thấy mục đồng bộ."));
        ctx.json(ApiResponse.ok(item));
    }

    private void handleRestoreTrashItem(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        itemRepository.restoreTrashItem(user.userId(), ctx.pathParam("itemId"));
        ctx.json(ApiResponse.ok("Đã khôi phục mục."));
    }

    private void handlePermanentlyDeleteTrashItem(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!requireFileService(ctx)) return;
        webFileService.permanentlyDeleteTrashItem(user.userId(), ctx.pathParam("itemId"));
        ctx.json(ApiResponse.ok("Đã xóa vĩnh viễn mục."));
    }

    private boolean requireFileService(Context ctx) {
        if (webFileService == null) {
            ctx.status(503).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "Dịch vụ quản lý tệp chưa sẵn sàng."));
            return false;
        }
        return true;
    }

    private String validateItemName(String rawName) {
        if (rawName == null) return null;
        String name = rawName.trim();
        if (name.isEmpty() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\\")
                || name.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return name;
    }

    private boolean isActiveContentType(String mimeType) {
        return "text/html".equalsIgnoreCase(mimeType)
                || "application/xhtml+xml".equalsIgnoreCase(mimeType)
                || "image/svg+xml".equalsIgnoreCase(mimeType)
                || "text/css".equalsIgnoreCase(mimeType)
                || "text/javascript".equalsIgnoreCase(mimeType)
                || "application/javascript".equalsIgnoreCase(mimeType)
                || "application/xml".equalsIgnoreCase(mimeType)
                || "text/xml".equalsIgnoreCase(mimeType);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private void serveResource(Context ctx, String resourcePath, String contentType) throws IOException {
        try (InputStream input = EmbeddedWebServer.class.getResourceAsStream(resourcePath)) {
            if (input == null) {
                ctx.status(404);
                return;
            }
            ctx.contentType(contentType);
            ctx.result(input.readAllBytes());
        }
    }

    private void serveSharePage(Context ctx) throws IOException {
        ctx.header("Cache-Control", "no-store");
        ctx.header("Referrer-Policy", "no-referrer");
        ctx.header("X-Content-Type-Options", "nosniff");
        serveResource(ctx, "/public/share.html", "text/html; charset=utf-8");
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
        if (req.permission() == null || req.permission() == SharePermission.EDIT) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Quyền chia sẻ không hợp lệ."));
            return;
        }
        if (req.rawPassword() != null && !req.rawPassword().isBlank()
                && (req.rawPassword().length() < 8 || req.rawPassword().length() > 128)) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Mật khẩu chia sẻ phải dài từ 8 đến 128 ký tự."));
            return;
        }
        if (!itemRepository.findOwnerId(req.itemId()).filter(currentUser.userId()::equals).isPresent()) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }
        if (webFileService == null) {
            ctx.status(503).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "Dịch vụ chia sẻ tệp chưa sẵn sàng."));
            return;
        }
        webFileService.findShareableFile(req.itemId());
        long now = System.currentTimeMillis();
        long expiresAt = req.expiresAt() == null ? now + DEFAULT_SHARE_LIFETIME_MS : req.expiresAt();
        if (expiresAt <= now || expiresAt > now + MAX_SHARE_LIFETIME_MS) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST,
                    "Thời hạn chia sẻ phải nằm trong 1 năm kể từ hiện tại."));
            return;
        }

        ShareLinkRepository.ShareLinkEntity created = shareLinkRepository.createShareLink(
                currentUser.userId(),
                req.itemId(),
                req.rawPassword(),
                req.permission(),
                expiresAt
        );

        String extIp = (upnpService != null) ? upnpService.getExternalIpAddress() : null;
        String baseUrl = config.resolveShareBaseUrl(extIp, NetworkIpUtils.getLocalLanIp());
        String fullShareUrl = baseUrl + "/share/" + created.shareToken();

        ShareLinkResponse res = new ShareLinkResponse(
                created.linkId(),
                created.itemId(),
                webFileService.findShareableFile(created.itemId()).itemName(),
                created.shareToken(),
                fullShareUrl,
                created.permission(),
                created.isPasswordProtected(),
                created.expiresAt(),
                created.createdAt()
        );
        ctx.json(ApiResponse.ok(res));
    }

    private void handleListShareLinks(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        String extIp = (upnpService != null) ? upnpService.getExternalIpAddress() : null;
        String baseUrl = config.resolveShareBaseUrl(extIp, NetworkIpUtils.getLocalLanIp());
        ctx.json(ApiResponse.ok(shareLinkRepository.findByOwner(user.userId()).stream()
                .map(link -> new ShareLinkResponse(
                        link.linkId(),
                        link.itemId(),
                        itemRepository.findItemByOwner(user.userId(), link.itemId())
                                .map(FileMetadata::itemName)
                                .orElse("Tệp không còn khả dụng"),
                        link.shareToken(),
                        baseUrl + "/share/" + link.shareToken(),
                        link.permission(),
                        link.isPasswordProtected(),
                        link.expiresAt(),
                        link.createdAt()))
                .toList()));
    }

    private void handleRevokeShareLink(Context ctx) {
        UserProfileResponse user = requireAuthenticatedUser(ctx);
        if (user == null) return;
        if (!shareLinkRepository.deleteByOwner(user.userId(), ctx.pathParam("linkId"))) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.SHARE_LINK_NOT_FOUND));
            return;
        }
        ctx.json(ApiResponse.ok("Đã thu hồi liên kết chia sẻ."));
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
        streamShare(ctx, ctx.pathParam("token"));
    }

    private void handleAccessShareContent(Context ctx) {
        streamShare(ctx, ctx.pathParam("token"));
    }

    private void streamShare(Context ctx, String token) {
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
            String remoteIp = ctx.req().getRemoteAddr();
            long now = System.currentTimeMillis();
            if (shareLinkRepository.isPasswordBlocked(token, remoteIp, now)) {
                ctx.header("Retry-After", String.valueOf(Duration.ofMillis(PASSWORD_LOCK_MS).toSeconds()));
                ctx.status(429).json(ApiResponse.error(ErrorCode.ACCESS_DENIED, "Quá nhiều lần thử. Thử lại sau 15 phút."));
                return;
            }
            String inputPwd = ctx.header("X-Share-Password");
            if (inputPwd == null || inputPwd.isBlank()) {
                ctx.status(401).json(ApiResponse.error(ErrorCode.SHARE_PASSWORD_REQUIRED));
                return;
            }
            if (!shareLinkRepository.verifyPassword(link, inputPwd)) {
                long lockedUntil = shareLinkRepository.recordPasswordFailure(token, remoteIp, now);
                if (lockedUntil > now) {
                    ctx.header("Retry-After", String.valueOf(Duration.ofMillis(PASSWORD_LOCK_MS).toSeconds()));
                    ctx.status(429).json(ApiResponse.error(ErrorCode.ACCESS_DENIED, "Quá nhiều lần thử. Thử lại sau 15 phút."));
                    return;
                }
                ctx.status(403).json(ApiResponse.error(ErrorCode.SHARE_INVALID_PASSWORD));
                return;
            }
            shareLinkRepository.clearPasswordFailures(token, remoteIp);
        }

        if (webFileService == null) {
            ctx.status(503).json(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "Dịch vụ chia sẻ tệp chưa sẵn sàng."));
            return;
        }
        FileMetadata meta;
        try {
            meta = webFileService.findShareableFile(link.itemId());
        } catch (CloudException e) {
            ctx.status(404).json(ApiResponse.error(ErrorCode.FILE_NOT_FOUND));
            return;
        }

        try {
            String mimeType = meta.mimeType() != null ? meta.mimeType() : MimeTypeUtils.detectByFileName(meta.itemName());
            boolean preview = link.permission() == SharePermission.VIEW_ONLY
                    && MimeTypeUtils.isPreviewable(mimeType)
                    && !isActiveContentType(mimeType);
            if (link.permission() == SharePermission.VIEW_ONLY && !preview) {
                ctx.status(415).json(ApiResponse.error(ErrorCode.PREVIEW_UNSUPPORTED));
                return;
            }
            String disposition = preview ? "inline" : "attachment";
            String encodedName = URLEncoder.encode(meta.itemName(), StandardCharsets.UTF_8).replace("+", "%20");
            ctx.header("Content-Type", mimeType);
            ctx.header("Content-Disposition", disposition + "; filename*=UTF-8''" + encodedName);
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("Cache-Control", "no-store");
            ctx.header("Referrer-Policy", "no-referrer");
            ctx.header("X-Frame-Options", "SAMEORIGIN");
            ctx.header("X-Share-Preview", Boolean.toString(preview));
            ctx.header("Content-Length", String.valueOf(meta.fileSize()));
            webFileService.downloadShared(meta.itemId(), ctx.outputStream());
        } catch (IOException e) {
            throw new CloudException("FILE_READ_ERROR", "Không thể truyền tệp chia sẻ.", e);
        }
    }

    @Override
    public void close() {
        trashPurger.shutdownNow();
        if (app != null) {
            app.stop();
        }
    }

    private record TwoFactorCodeRequest(String code) {}
    private record FirewallRuleRequest(String ipAddress, String reason) {}
    private record CreateFolderRequest(String parentId, String name) {}
    private record RenameItemRequest(String name) {}
}
