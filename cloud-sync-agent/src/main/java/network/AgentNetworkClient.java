package network;

import config.AgentConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.sync.SyncChange;
import dto.sync.SyncChangePage;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import exception.NetworkNodeException;
import exception.StorageException;
import model.ChunkMetadata;
import model.FileMetadata;
import model.NodeInfo;
import model.SyncAction;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import util.FileChunker;
import util.PathUtils;
import util.TlsContextFactory;

import javax.swing.JOptionPane;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public class AgentNetworkClient {

    public record HostPort(String host, int port) {

    }

    public record DiscoveredMaster(String host, int port, long pingMs) {

    }

    private final AgentConfig config;
    private volatile HostPort resolvedMaster;
    private final ObjectMapper httpMapper = new ObjectMapper();
    private final service.AgentSyncState syncState;
    private volatile Consumer<Path> cloudChangeListener = path -> {};

    public AgentNetworkClient(AgentConfig config) {
        this.config = config;
        this.syncState = new service.AgentSyncState(config.getAppDir());
    }

    public void setCloudChangeListener(Consumer<Path> listener) {
        this.cloudChangeListener = listener == null ? path -> {} : listener;
    }

    /**
     * 1. Tìm địa chỉ Master Node (Ưu tiên dò tự động trong mạng LAN -> Dự phòng
     * dùng cấu hình Internet)
     */
    public HostPort resolveMasterEndpoint() {
        if (resolvedMaster != null) {
            return resolvedMaster;
        }

        HostPort lanMaster = discoverMasterInLan(2000);
        if (lanMaster != null) {
            System.out.println("[Agent Network] Đã tìm thấy Master Node trong mạng LAN: " + lanMaster.host() + ":" + lanMaster.port());
            this.resolvedMaster = lanMaster;
            return lanMaster;
        }

        String configured = config.getMasterEndpoint();
        if (configured != null && !configured.isBlank()) {
            HostPort remoteMaster = parseEndpoint(configured, CloudConstants.DEFAULT_TCP_PORT);
            System.out.println("[Agent Network] Sử dụng địa chỉ Master từ xa: " + remoteMaster.host() + ":" + remoteMaster.port());
            this.resolvedMaster = remoteMaster;
            return remoteMaster;
        }

        throw new NetworkNodeException("NODE_OFFLINE", "Không tìm thấy Master Node trong mạng LAN và chưa cấu hình địa chỉ từ xa.");
    }

    /**
     * Legacy: Bắn gói tin UDP Broadcast để tìm Master Node đầu tiên phản hồi
     * trong mạng LAN
     */
    private HostPort discoverMasterInLan(int timeoutMs) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(timeoutMs);

            DiscoveryPacket req = DiscoveryPacket.createAgentRequest(config.getDeviceId(), config.getDeviceName());
            byte[] data = BinarySerializer.encodeDiscovery(req);

            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                for (InterfaceAddress addr : iface.getInterfaceAddresses()) {
                    InetAddress broadcast = addr.getBroadcast();
                    if (broadcast != null) {
                        socket.send(new DatagramPacket(data, data.length, broadcast, config.getUdpDiscoveryPort()));
                    }
                }
            }

            byte[] buf = new byte[1024];
            DatagramPacket responseDatagram = new DatagramPacket(buf, buf.length);
            socket.receive(responseDatagram);

            byte[] actual = new byte[responseDatagram.getLength()];
            System.arraycopy(responseDatagram.getData(), 0, actual, 0, responseDatagram.getLength());
            DiscoveryPacket resPacket = BinarySerializer.decodeDiscovery(actual);

            if (resPacket.isValid() && resPacket.role() == NodeInfo.NodeRole.MASTER) {
                return new HostPort(responseDatagram.getAddress().getHostAddress(), resPacket.servicePort());
            }
        } catch (SocketTimeoutException ignored) {
        } catch (Exception e) {
            System.err.println("[Agent Network] Lỗi UDP Discovery: " + e.getMessage());
        }
        return null;
    }

    /**
     * Quét danh sách TẤT CẢ Master Node đang hoạt động trong mạng LAN (Dùng cho
     * ServerDiscoveryDialog)
     */
    public List<DiscoveredMaster> discoverAllMastersInLan(int timeoutMs) {
        List<DiscoveredMaster> masters = new ArrayList<>();
        Set<String> seenEndpoints = new HashSet<>();

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);

            DiscoveryPacket req = DiscoveryPacket.createAgentRequest(config.getDeviceId(), config.getDeviceName());
            byte[] data = BinarySerializer.encodeDiscovery(req);
            long startTime = System.currentTimeMillis();

            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                for (InterfaceAddress addr : iface.getInterfaceAddresses()) {
                    InetAddress broadcast = addr.getBroadcast();
                    if (broadcast != null) {
                        socket.send(new DatagramPacket(data, data.length, broadcast, config.getUdpDiscoveryPort()));
                    }
                }
            }

            while (true) {
                int remainingMs = (int) (timeoutMs - (System.currentTimeMillis() - startTime));
                if (remainingMs <= 0) {
                    break;
                }
                socket.setSoTimeout(remainingMs);

                byte[] buf = new byte[1024];
                DatagramPacket responseDatagram = new DatagramPacket(buf, buf.length);
                socket.receive(responseDatagram);

                byte[] actual = new byte[responseDatagram.getLength()];
                System.arraycopy(responseDatagram.getData(), 0, actual, 0, responseDatagram.getLength());
                DiscoveryPacket resPacket = BinarySerializer.decodeDiscovery(actual);

                if (resPacket.isValid() && resPacket.role() == NodeInfo.NodeRole.MASTER) {
                    String host = responseDatagram.getAddress().getHostAddress();
                    int port = resPacket.servicePort();
                    String key = host + ":" + port;

                    if (seenEndpoints.add(key)) {
                        long ping = System.currentTimeMillis() - startTime;
                        masters.add(new DiscoveredMaster(host, port, ping));
                    }
                }
            }
        } catch (SocketTimeoutException ignored) {
        } catch (Exception e) {
            System.err.println("[Agent Network] Lỗi UDP Discovery (Multi): " + e.getMessage());
        }
        return masters;
    }

    public void setResolvedMaster(HostPort newMaster) {
        this.resolvedMaster = newMaster;
    }

    /**
     * 2. Xác thực tài khoản & thiết bị qua PacketSender.sendAgentAuthReq() để
     * lấy Token
     */
    public AuthResponse login(String username, String password, String deviceId, String deviceName, String twoFactorCode) {
        HostPort master = resolveMasterEndpoint();

        try (Socket socket = config.createTcpClientSocket(master.host(), master.port()); OutputStream out = socket.getOutputStream(); InputStream in = socket.getInputStream()) {

            socket.setSoTimeout(10_000);
            socket.setTcpNoDelay(true);

            LoginRequest req = new LoginRequest(username, password, deviceId, deviceName, twoFactorCode);
            PacketSender.sendAgentAuthReq(out, req);

            BinaryPacketCodec.BinaryFrame resFrame = BinaryPacketCodec.readFrame(in);
            if (resFrame.type() == PacketType.ERROR) {
                throw new NetworkNodeException("UNAUTHORIZED", "Sai tên đăng nhập, mật khẩu hoặc mã OTP.");
            }
            if (resFrame.type() != PacketType.AGENT_AUTH_RES) {
                throw new NetworkNodeException("AUTH_PROTOCOL_ERROR", "Phản hồi đăng nhập không hợp lệ từ Master Node.");
            }

            return BinarySerializer.decodeAuthRes(resFrame.payload());
        } catch (IOException e) {
            this.resolvedMaster = null;
            throw new NetworkNodeException("NODE_OFFLINE", "Không thể kết nối tới Master Node: " + e.getMessage(), e);
        }
    }

    public String loginAndGetToken(String username, String password, String deviceId, String deviceName) {
        AuthResponse res = login(username, password, deviceId, deviceName, null);

        if (res.twoFactorRequired()) {
            String otpCode = JOptionPane.showInputDialog(
                    null,
                    "Tài khoản đã bật bảo mật 2 lớp.\nVui lòng nhập mã OTP 6 số:",
                    "Xác thực 2 bước (2FA)",
                    JOptionPane.QUESTION_MESSAGE
            );
            if (otpCode == null || otpCode.isBlank()) {
                throw new NetworkNodeException("2FA_CANCELLED", "Bạn đã hủy nhập mã xác thực 2 bước.");
            }
            res = login(username, password, deviceId, deviceName, otpCode.trim());
        }

        if (res.accessToken() == null || res.accessToken().isBlank()) {
            throw new NetworkNodeException("UNAUTHORIZED", "Không nhận được Token xác thực từ Master Node.");
        }
        return res.accessToken();
    }

    /**
     * 3. Quy trình đồng bộ trọn vẹn 1 tệp tin từ máy Agent lên Cloud
     */
    public void syncFileToCloud(Path localFilePath, SyncAction action) {
        syncFileToCloud(localFilePath, action, null);
    }

    public void syncFileToCloud(Path localFilePath, SyncAction action, String oldRelativePath) {
        if (action == SyncAction.DELETE) {
            deleteSyncedItemByPath(localFilePath);
            return;
        }
        if (!Files.exists(localFilePath)) {
            System.out.println("[Sync] Bỏ qua tệp đã bị di chuyển hoặc xóa trước khi đồng bộ: " + localFilePath);
            return;
        }

        HostPort master = resolveMasterEndpoint();
        FileMetadata metadata;
        try {
            metadata = FileChunker.analyzeFile(config.getSyncDirectory(), localFilePath, CloudConstants.DEFAULT_CHUNK_SIZE);
        } catch (StorageException e) {
            if (!Files.exists(localFilePath)) {
                System.out.println("[Sync] Bỏ qua tệp đã bị di chuyển hoặc xóa trong khi phân tích: " + localFilePath);
                return;
            }
            throw e;
        }
        String trackedPath = action == SyncAction.RENAME_OR_MOVE && oldRelativePath != null
                ? oldRelativePath : metadata.relativePath();
        service.AgentSyncState.Entry tracked = syncState.find(trackedPath);
        if (tracked != null && !metadata.directory()) {
            metadata = new FileMetadata(
                    tracked.itemId(), metadata.parentId(), metadata.relativePath(), metadata.itemName(),
                    metadata.mimeType(), false, tracked.versionNumber(), metadata.fileSize(),
                    metadata.fileHash(), metadata.lastModified(), false, metadata.chunks());
        }
        SyncCheckResponse syncPlan = requestSyncPlanFromMaster(master, metadata, action, oldRelativePath);
        if (syncPlan.requiredAction() == SyncAction.CONFLICT) {
            try {
                createConflictCopy(localFilePath, cloudChangeListener);
            } catch (IOException e) {
                throw new NetworkNodeException("SYNC_CONFLICT_FAILED", "Không thể tạo bản sao xung đột.", e);
            }
            FileMetadata cloudItem = fetchSyncedItem(syncPlan.itemId());
            applyCloudChange(new SyncChange(0, "UPSERT", cloudItem), cloudChangeListener);
            pullCloudChanges(config.getSyncCursor(), cloudChangeListener);
            return;
        }
        if (syncPlan.requiredAction() == SyncAction.NO_ACTION) {
            if (action == SyncAction.RENAME_OR_MOVE && oldRelativePath != null) {
                syncState.movePathPrefix(oldRelativePath, metadata.relativePath());
            }
            syncState.record(metadata.relativePath(), syncPlan.itemId(), metadata.fileHash(),
                    syncPlan.targetVersion(), metadata.directory());
            System.out.println(action == SyncAction.RENAME_OR_MOVE
                    ? "[Sync] Đã cập nhật vị trí tệp trên Cloud: " + metadata.relativePath()
                    : "[Sync] Tệp tin đã đồng bộ sẵn (trùng Hash): " + metadata.relativePath());
            return;
        }
        if (syncPlan.requiredAction() == SyncAction.UPLOAD_REQUIRED && !metadata.directory()) {
            uploadChunksToTargetNode(localFilePath, metadata, syncPlan);
            FileMetadata committedMetadata = new FileMetadata(
                    syncPlan.itemId(),
                    metadata.parentId(),
                    metadata.relativePath(),
                    metadata.itemName(),
                    metadata.mimeType(),
                    false,
                    syncPlan.targetVersion(),
                    metadata.fileSize(),
                    metadata.fileHash(),
                    metadata.lastModified(),
                    false,
                    metadata.chunks()
            );
            commitSyncMetadata(master, new SyncCommitRequest(
                    config.getDeviceId(),
                    syncPlan.itemId(),
                    syncPlan.targetVersion(),
                    syncPlan.targetNode().nodeId(),
                    syncPlan.uploadAuthorization(),
                    committedMetadata
            ));
            syncState.record(committedMetadata.relativePath(), committedMetadata.itemId(),
                    committedMetadata.fileHash(), committedMetadata.versionNumber(), committedMetadata.directory());
        }
    }

    public Set<String> pullCloudChanges(long cursor, Consumer<Path> beforeLocalChange) {
        Set<String> cloudPaths = new HashSet<>();
        long nextCursor = cursor;
        while (true) {
            SyncChangePage page = fetchSyncChanges(nextCursor);
            if (page.changes().isEmpty()) break;
            long pageStartCursor = nextCursor;
            for (SyncChange change : page.changes()) {
                String relativePath = change.metadata().relativePath();
                cloudPaths.add(pathKey(relativePath));
                applyCloudChange(change, beforeLocalChange);
                if (change.sequence() > nextCursor) {
                    nextCursor = change.sequence();
                    config.saveSyncCursor(nextCursor);
                }
            }
            if (page.nextCursor() <= pageStartCursor) {
                throw new NetworkNodeException(
                        "SYNC_CURSOR_ERROR", "Cursor đồng bộ Cloud không tiến về phía trước.");
            }
        }
        return cloudPaths;
    }

    public void reconcileLocalFiles() {
        Path root = config.getSyncDirectory();
        Map<String, Path> localPaths = new java.util.LinkedHashMap<>();
        try (var walk = Files.walk(root)) {
            for (Path path : walk.filter(candidate -> !candidate.equals(root))
                    .filter(candidate -> !Files.isSymbolicLink(candidate))
                    .filter(candidate -> !isIgnoredPath(root.relativize(candidate)))
                    .toList()) {
                String relativePath = PathUtils.toRelativePath(root, path);
                localPaths.put(pathKey(relativePath), path);
            }
        } catch (IOException e) {
            throw new NetworkNodeException("LOCAL_SCAN_FAILED", "Không thể quét thư mục đồng bộ cục bộ.", e);
        }

        for (service.AgentSyncState.Entry entry : syncState.entries()) {
            String key = pathKey(entry.relativePath());
            Path localPath = localPaths.get(key);
            if (localPath == null) {
                deleteSyncedItemByPath(PathUtils.resolveSafePath(root, entry.relativePath()));
                continue;
            }
            boolean directory = Files.isDirectory(localPath, LinkOption.NOFOLLOW_LINKS);
            if (directory != entry.directory()) {
                throw new NetworkNodeException("SYNC_TYPE_CONFLICT",
                        "Kiểu mục cục bộ khác với Cloud tại " + entry.relativePath());
            }
            if (!directory && entry.fileHash() != null
                    && !entry.fileHash().equalsIgnoreCase(hashLocalFile(localPath))) {
                syncFileToCloud(localPath, SyncAction.UPDATE);
            }
        }

        List<Path> untracked = localPaths.entrySet().stream()
                .map(Map.Entry::getValue)
                .sorted(java.util.Comparator.comparingInt(Path::getNameCount))
                .toList();
        for (Path path : untracked) {
            String relativePath = PathUtils.toRelativePath(root, path);
            if (!syncState.contains(relativePath)) {
                syncFileToCloud(path, SyncAction.CREATE);
            }
        }
    }

    private SyncChangePage fetchSyncChanges(long cursor) {
        HttpRequest request = HttpRequest.newBuilder(webUri("/api/v1/sync/changes?after=" + cursor))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + config.getAuthToken())
                .GET()
                .build();
        try {
            HttpResponse<String> response = newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = httpMapper.readTree(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || !body.path("success").asBoolean()) {
                throw new NetworkNodeException("SYNC_PULL_FAILED",
                        body.path("message").asText("Không thể lấy thay đổi đồng bộ từ Cloud."));
            }
            return httpMapper.treeToValue(body.path("data"), SyncChangePage.class);
        } catch (IOException e) {
            throw new NetworkNodeException("SYNC_PULL_FAILED", "Không thể đọc thay đổi đồng bộ từ Cloud.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NetworkNodeException("SYNC_PULL_FAILED", "Đồng bộ Cloud bị gián đoạn.", e);
        }
    }

    private FileMetadata fetchSyncedItem(String itemId) {
        String encodedId = URLEncoder.encode(itemId, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest request = HttpRequest.newBuilder(webUri("/api/v1/sync/items/" + encodedId))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + config.getAuthToken())
                .GET()
                .build();
        try {
            HttpResponse<String> response = newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = httpMapper.readTree(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || !body.path("success").asBoolean()) {
                throw new NetworkNodeException("SYNC_PULL_FAILED",
                        body.path("message").asText("Không thể đọc mục Cloud bị xung đột."));
            }
            return httpMapper.treeToValue(body.path("data"), FileMetadata.class);
        } catch (IOException e) {
            throw new NetworkNodeException("SYNC_PULL_FAILED", "Không thể đọc mục Cloud bị xung đột.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NetworkNodeException("SYNC_PULL_FAILED", "Đọc mục Cloud bị gián đoạn.", e);
        }
    }

    private void applyCloudChange(SyncChange change, Consumer<Path> beforeLocalChange) {
        FileMetadata metadata = change.metadata();
        Path target = PathUtils.resolveSafePath(config.getSyncDirectory(), metadata.relativePath());
        Path localTrash = config.getAppDir().resolve("sync-trash").resolve(metadata.itemId());
        try {
            if (("UPSERT".equals(change.action()) || "RESTORE".equals(change.action()))
                    && metadata.itemId() != null) {
                service.AgentSyncState.Entry previous = syncState.findByItemId(metadata.itemId());
                if (previous != null && !previous.relativePath().equalsIgnoreCase(metadata.relativePath())) {
                    Path oldPath = PathUtils.resolveSafePath(config.getSyncDirectory(), previous.relativePath());
                    if (Files.exists(oldPath)) {
                        beforeLocalChange.accept(oldPath);
                        beforeLocalChange.accept(target);
                        Files.createDirectories(target.getParent());
                        if (Files.exists(target)) {
                            createConflictCopy(oldPath, beforeLocalChange);
                        } else {
                            movePath(oldPath, target);
                        }
                    }
                    syncState.movePathPrefix(previous.relativePath(), metadata.relativePath());
                }
            }
            switch (change.action()) {
                case "TRASH" -> {
                    beforeLocalChange.accept(target);
                    if (Files.exists(target)) {
                        Files.createDirectories(localTrash.getParent());
                        movePath(target, localTrash);
                    }
                    syncState.removePathAndDescendants(metadata.relativePath());
                }
                case "PURGE" -> {
                    beforeLocalChange.accept(target);
                    deleteTree(target);
                    deleteTree(localTrash);
                    syncState.removePathAndDescendants(metadata.relativePath());
                }
                case "UPSERT", "RESTORE" -> {
                    beforeLocalChange.accept(target);
                    if (metadata.directory()) {
                        if (Files.exists(localTrash) && !Files.exists(target)) {
                            Path parent = target.getParent();
                            if (parent == null) throw new IOException("Đường dẫn đồng bộ không có thư mục cha.");
                            Files.createDirectories(parent);
                            movePath(localTrash, target);
                        } else {
                            Files.createDirectories(target);
                        }
                        syncState.record(metadata.relativePath(), metadata.itemId(), null,
                                metadata.versionNumber(), true);
                        return;
                    }
                    Path parent = target.getParent();
                    if (parent == null) throw new IOException("Đường dẫn đồng bộ không có thư mục cha.");
                    Files.createDirectories(parent);
                    if (Files.exists(localTrash)) {
                        if (Files.exists(target)) createConflictCopy(target, beforeLocalChange);
                        movePath(localTrash, target);
                        if (metadata.fileHash() != null
                                && hashLocalFile(target).equalsIgnoreCase(metadata.fileHash())) {
                            syncState.record(metadata.relativePath(), metadata.itemId(),
                                    metadata.fileHash(), metadata.versionNumber(), false);
                            return;
                        }
                    }
                    if (Files.exists(target) && metadata.fileHash() != null
                            && hashLocalFile(target).equalsIgnoreCase(metadata.fileHash())) {
                        syncState.record(metadata.relativePath(), metadata.itemId(),
                                metadata.fileHash(), metadata.versionNumber(), false);
                        return;
                    }
                    if (Files.exists(target)) createConflictCopy(target, beforeLocalChange);
                    downloadCloudFile(metadata.itemId(), target);
                    syncState.record(metadata.relativePath(), metadata.itemId(),
                            metadata.fileHash(), metadata.versionNumber(), false);
                }
                default -> throw new NetworkNodeException("SYNC_ACTION_INVALID",
                        "Không nhận dạng được thay đổi đồng bộ: " + change.action());
            }
        } catch (IOException e) {
            throw new NetworkNodeException("SYNC_APPLY_FAILED",
                    "Không thể áp dụng thay đổi Cloud cho " + metadata.relativePath()
                            + ": " + e.getMessage(), e);
        }
    }

    private void createConflictCopy(Path source, Consumer<Path> beforeLocalChange) throws IOException {
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String device = config.getDeviceName().replaceAll("[^A-Za-z0-9._-]", "_");
        String fileName = source.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String conflictName = dot > 0
                ? fileName.substring(0, dot) + " (conflict " + device + " " + timestamp + ")" + fileName.substring(dot)
                : fileName + " (conflict " + device + " " + timestamp + ")";
        Path conflictPath = source.resolveSibling(conflictName);
        int suffix = 1;
        while (Files.exists(conflictPath)) {
            conflictPath = source.resolveSibling(conflictName + " (" + suffix++ + ")");
        }
        beforeLocalChange.accept(conflictPath);
        movePath(source, conflictPath);
        syncFileToCloud(conflictPath, SyncAction.CREATE);
    }

    private String hashLocalFile(Path path) {
        FileMetadata local = FileChunker.analyzeFile(
                config.getSyncDirectory(), path, CloudConstants.DEFAULT_CHUNK_SIZE);
        return local.fileHash();
    }

    private void downloadCloudFile(String itemId, Path target) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(webUri(
                        "/api/v1/files/" + URLEncoder.encode(itemId, StandardCharsets.UTF_8).replace("+", "%20") + "/download"))
                .timeout(Duration.ofMinutes(10))
                .header("Authorization", "Bearer " + config.getAuthToken())
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Tải tệp từ Cloud bị gián đoạn.", e);
        }
        try (InputStream input = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String message = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                throw new IOException("Không thể tải tệp từ Cloud: " + message);
            }
            Path parent = target.getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".cloud-sync-", ".tmp");
            try {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
                movePath(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private void deleteSyncedItemByPath(Path path) {
        String relativePath = PathUtils.toRelativePath(config.getSyncDirectory(), path);
        String encodedPath = URLEncoder.encode(relativePath, StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest request = HttpRequest.newBuilder(webUri("/api/v1/sync/items?path=" + encodedPath))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + config.getAuthToken())
                .DELETE()
                .build();
        try {
            HttpResponse<String> response = newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                syncState.removePathAndDescendants(relativePath);
                return;
            }
            JsonNode body = httpMapper.readTree(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || !body.path("success").asBoolean()) {
                throw new NetworkNodeException("SYNC_DELETE_FAILED",
                        body.path("message").asText("Không thể chuyển mục đã xóa vào thùng rác Cloud."));
            }
            syncState.removePathAndDescendants(relativePath);
        } catch (IOException e) {
            throw new NetworkNodeException("SYNC_DELETE_FAILED", "Không thể gửi thao tác xóa lên Cloud.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NetworkNodeException("SYNC_DELETE_FAILED", "Gửi thao tác xóa lên Cloud bị gián đoạn.", e);
        }
    }

    private URI webUri(String path) {
        HostPort master = resolveMasterEndpoint();
        String scheme = config.isTlsEnabled() ? "https" : "http";
        try {
            URI base = new URI(scheme, null, master.host(), CloudConstants.DEFAULT_NODE_PORT, null, null, null);
            return URI.create(base.toString() + path);
        } catch (java.net.URISyntaxException e) {
            throw new NetworkNodeException("INVALID_ENDPOINT", "Địa chỉ Web của Master không hợp lệ.", e);
        }
    }

    private boolean isIgnoredPath(Path relativePath) {
        for (Path segment : relativePath) {
            String name = segment.toString();
            if (Set.of(".git", ".idea", ".vscode", "node_modules", ".DS_Store",
                    "Thumbs.db", "desktop.ini").contains(name)
                    || name.startsWith("~$")
                    || name.endsWith(".tmp")
                    || name.endsWith(".crdownload")
                    || name.endsWith(".part")) {
                return true;
            }
        }
        return false;
    }

    private HttpClient newHttpClient() {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
        if (config.isTlsEnabled()) {
            builder.sslContext(TlsContextFactory.createClientContext(
                    config.getTlsTrustStorePath(), config.getTlsTrustStorePassword()));
        }
        return builder.build();
    }

    private String pathKey(String relativePath) {
        return PathUtils.normalizeRelativePath(relativePath).toLowerCase(Locale.ROOT);
    }

    private void movePath(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void deleteTree(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var walk = Files.walk(path)) {
            for (Path entry : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(entry);
            }
        }
    }

    private void commitSyncMetadata(HostPort master, SyncCommitRequest request) {
        try (Socket socket = config.createTcpClientSocket(master.host(), master.port());
             OutputStream out = socket.getOutputStream();
             InputStream in = socket.getInputStream()) {
            socket.setSoTimeout(15_000);
            socket.setTcpNoDelay(true);
            performHandshake(out, in);
            PacketSender.sendSyncCommitReq(out, request);
            BinaryPacketCodec.BinaryFrame response = BinaryPacketCodec.readFrame(in);
            if (response.type() == PacketType.ERROR) {
                throw new NetworkNodeException("SYNC_COMMIT_FAILED", "Master từ chối lưu metadata đồng bộ.");
            }
            if (response.type() != PacketType.SYNC_COMMIT_RES) {
                throw new NetworkNodeException("SYNC_COMMIT_FAILED", "Phản hồi hoàn tất đồng bộ không hợp lệ.");
            }
        } catch (IOException e) {
            this.resolvedMaster = null;
            throw new NetworkNodeException("NODE_OFFLINE", "Không thể lưu metadata trên Master: " + e.getMessage(), e);
        }
    }

    private SyncCheckResponse requestSyncPlanFromMaster(
            HostPort master,
            FileMetadata metadata,
            SyncAction action,
            String oldRelativePath
    ) {
        try (Socket socket = config.createTcpClientSocket(master.host(), master.port()); OutputStream out = socket.getOutputStream(); InputStream in = socket.getInputStream()) {
            socket.setSoTimeout(15_000);
            socket.setTcpNoDelay(true);
            performHandshake(out, in);
            SyncCheckRequest syncReq = new SyncCheckRequest(config.getDeviceId(), action, oldRelativePath, null, metadata);
            PacketSender.sendSyncCheckReq(out, syncReq);
            BinaryPacketCodec.BinaryFrame resFrame = BinaryPacketCodec.readFrame(in);
            if (resFrame.type() == PacketType.ERROR) {
                throw new NetworkNodeException("SYNC_REJECTED", "Master từ chối yêu cầu đồng bộ tệp tin.");
            }
            return BinarySerializer.decodeSyncCheckRes(resFrame.payload());
        } catch (IOException e) {
            this.resolvedMaster = null;
            throw new NetworkNodeException("NODE_OFFLINE", "Mất kết nối tới Master Node: " + e.getMessage(), e);
        }
    }

    private void uploadChunksToTargetNode(Path localFilePath, FileMetadata metadata, SyncCheckResponse syncPlan) {
        NodeInfo targetNode = syncPlan.targetNode();
        HostPort storageEndpoint = selectReachableNodeEndpoint(targetNode);
        Set missingSet = new HashSet<>(syncPlan.missingChunkIndexes());
        System.out.printf("[Sync] Bắt đầu đẩy '%s' (%d chunks) tới Node '%s' (%s:%d)...%n",
                metadata.itemName(), metadata.getTotalChunks(), targetNode.nodeName(),
                storageEndpoint.host(), storageEndpoint.port());
        try (Socket socket = config.createTcpClientSocket(storageEndpoint.host(), storageEndpoint.port()); OutputStream out = socket.getOutputStream(); InputStream in = socket.getInputStream()) {
            socket.setSoTimeout(30_000);
            performHandshake(out, in);
            List<ChunkMetadata> allChunks = metadata.chunks();
            for (int i = 0; i < allChunks.size(); i++) {
                ChunkMetadata chunk = allChunks.get(i);
                if (!missingSet.isEmpty() && !missingSet.contains(chunk.chunkIndex())) {
                    continue;
                }
                byte[] chunkBytes = FileChunker.readChunkData(localFilePath, chunk);
                BinarySerializer.ChunkPacketPayload packetPayload = new BinarySerializer.ChunkPacketPayload(
                        syncPlan.itemId(),
                        syncPlan.targetVersion(),
                        chunk,
                        chunkBytes,
                        syncPlan.uploadAuthorization()
                );
                byte flags = (i == allChunks.size() - 1) ? BinaryPacketCodec.FLAG_LAST_CHUNK : BinaryPacketCodec.FLAG_NONE;
// Sử dụng PacketSender.sendChunkUpload an toàn đa luồng
                PacketSender.sendChunkUpload(out, packetPayload, flags);
                BinaryPacketCodec.BinaryFrame ackFrame = BinaryPacketCodec.readFrame(in);
                if (ackFrame.type() != PacketType.CHUNK_ACK) {
                    throw new StorageException("UPLOAD_FAILED", "Không nhận được CHUNK_ACK cho mảnh #" + chunk.chunkIndex());
                }
                ChunkAckPayload ack = BinarySerializer.decodeChunkAck(ackFrame.payload());
                if (!ack.success()) {
                    throw new StorageException("CORRUPTED_CHUNK", "Storage Node báo lỗi mảnh #" + chunk.chunkIndex() + ": " + ack.errorCode());
                }
            }
            System.out.println("[Sync] Hoàn tất tải lên: " + metadata.relativePath());
        } catch (IOException e) {
            throw new NetworkNodeException("UPLOAD_NETWORK_ERROR", "Lỗi truyền tải dữ liệu tới Storage Node: " + e.getMessage(), e);
        }
    }

    private void performHandshake(OutputStream out, InputStream in) throws IOException {
        HandshakeRequest hsReq = new HandshakeRequest(
                CloudConstants.PROTOCOL_VERSION,
                DiscoveryPacket.SenderType.AGENT,
                config.getDeviceId(),
                config.getDeviceName(),
                config.getAuthToken(),
                null
        );
        PacketSender.sendHandshakeReq(out, hsReq);
        BinaryPacketCodec.BinaryFrame hsResFrame = BinaryPacketCodec.readFrame(in);
        if (hsResFrame.type() != PacketType.HANDSHAKE_RES) {
            throw new NetworkNodeException("HANDSHAKE_FAILED", "Bắt tay xác thực với Node thất bại.");
        }
        HandshakeResponse hsRes = BinarySerializer.decodeHandshakeRes(hsResFrame.payload());
        if (!hsRes.accepted()) {
            throw new NetworkNodeException("UNAUTHORIZED", "Node từ chối phiên kết nối của Agent.");
        }
    }

    private HostPort selectReachableNodeEndpoint(NodeInfo node) {
        if (resolvedMaster != null && isPrivateLanIp(resolvedMaster.host()) && node.lanIpAddress() != null) {
            return new HostPort(node.lanIpAddress(), node.port());
        }
        if (node.publicEndpoint() != null && !node.publicEndpoint().isBlank()) {
            return parseEndpoint(node.publicEndpoint(), node.port());
        }
        return new HostPort(node.lanIpAddress(), node.port());
    }

    private boolean isPrivateLanIp(String ip) {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.");
    }

    private HostPort parseEndpoint(String endpoint, int defaultPort) {
        String clean = endpoint.trim().replaceFirst("^https?://", "").replaceFirst("^tcp://", "");
        if (clean.contains(":")) {
            String[] parts = clean.split(":");
            return new HostPort(parts[0].trim(), Integer.parseInt(parts[1].trim()));
        }
        return new HostPort(clean, defaultPort);
    }
}
