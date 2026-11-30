package web;

import config.NodeConfig;
import crypto.HashUtils;
import dto.ApiResponse;
import dto.share.CreateShareLinkRequest;
import dto.share.ShareLinkResponse;
import io.javalin.Javalin;
import io.javalin.http.Context;
import model.FileMetadata;
import model.SharePermission;
import network.upnp.PortForwardingService;
import protocol.ErrorCode;
import repository.CloudItemRepository;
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

public class EmbeddedWebServer implements AutoCloseable {

    private final NodeConfig config;
    private final CloudItemRepository itemRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final ChunkStorageService localStorageService;
    private final PortForwardingService upnpService;
    private UserRepository userRepository;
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

    public void start() {
        if (!config.isMaster()) {
            return;
        }

        this.app = Javalin.create(javalinConfig -> {
            javalinConfig.startup.showJavalinBanner = false;
            javalinConfig.bundledPlugins.enableCors(cors -> cors.addRule(it -> it.anyHost()));

            javalinConfig.routes.get("/", ctx -> ctx.result("Private Cloud Master Node is Online!"));
            javalinConfig.routes.post("/api/v1/shares", this::handleCreateShareLink);
            javalinConfig.routes.get("/s/{token}", this::handleAccessShareLink);
        });

        this.app.start(config.getWebPort());
        System.out.println("[Web Server] Đang chạy tại cổng HTTP " + config.getWebPort());
    }

    private void handleCreateShareLink(Context ctx) {
        CreateShareLinkRequest req = ctx.bodyAsClass(CreateShareLinkRequest.class);
        if (req.itemId() == null || req.itemId().isBlank()) {
            ctx.status(400).json(ApiResponse.error(ErrorCode.INVALID_REQUEST, "Thiếu itemId cần chia sẻ"));
            return;
        }

        String currentUserId = ctx.header("X-User-Id");
        if ((currentUserId == null || currentUserId.isBlank()) && userRepository != null) {
            var users = userRepository.findAllUsers();
            if (!users.isEmpty()) {
                currentUserId = users.get(0).userId();
            }
        }

        ShareLinkRepository.ShareLinkEntity created = shareLinkRepository.createShareLink(
                currentUserId,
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
}
