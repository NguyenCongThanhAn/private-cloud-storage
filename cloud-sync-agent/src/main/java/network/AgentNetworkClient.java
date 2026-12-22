package network;

import config.AgentConfig;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AgentNetworkClient {

    public record HostPort(String host, int port) {

    }

    public record DiscoveredMaster(String host, int port, long pingMs) {

    }

    private final AgentConfig config;
    private volatile HostPort resolvedMaster;

    public AgentNetworkClient(AgentConfig config) {
        this.config = config;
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
            System.out.println("[Sync] Bỏ qua sự kiện xóa cục bộ (chưa đồng bộ thao tác xóa lên Cloud): " + localFilePath);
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
        SyncCheckResponse syncPlan = requestSyncPlanFromMaster(master, metadata, action, oldRelativePath);
        if (syncPlan.requiredAction() == SyncAction.NO_ACTION) {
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
