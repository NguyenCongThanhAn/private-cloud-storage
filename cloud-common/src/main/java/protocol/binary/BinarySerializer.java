package protocol.binary;

import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.node.NodeHeartbeatRequest;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import exception.StorageException;
import model.ChunkMetadata;
import model.FileMetadata;
import model.NodeInfo;
import model.SyncAction;
import protocol.DiscoveryPacket;
import protocol.ErrorCode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class BinarySerializer {

    private BinarySerializer() {
    }

    // =========================================================================
    // 1. DISCOVERY PACKET (UDP Broadcast tìm nhau trong mạng LAN)
    // =========================================================================
    public static byte[] encodeDiscovery(DiscoveryPacket packet) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {

            writeString(dos, packet.magicHeader());
            dos.writeByte(packet.type().ordinal());
            dos.writeByte(packet.senderType().ordinal());
            writeString(dos, packet.senderId());
            writeString(dos, packet.senderName());
            dos.writeInt(packet.servicePort());
            dos.writeByte(packet.role() != null ? packet.role().ordinal() : -1);
            dos.writeLong(packet.timestamp());

            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói DiscoveryPacket", e);
        }
    }

    public static DiscoveryPacket decodeDiscovery(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String magic = readString(dis);
            DiscoveryPacket.PacketType type = DiscoveryPacket.PacketType.values()[dis.readByte()];
            DiscoveryPacket.SenderType senderType = DiscoveryPacket.SenderType.values()[dis.readByte()];
            String senderId = readString(dis);
            String senderName = readString(dis);
            int servicePort = dis.readInt();
            byte roleOrd = dis.readByte();
            NodeInfo.NodeRole role = (roleOrd >= 0) ? NodeInfo.NodeRole.values()[roleOrd] : null;
            long timestamp = dis.readLong();

            return new DiscoveryPacket(magic, type, senderType, senderId, senderName, servicePort, role, timestamp);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói DiscoveryPacket", e);
        }
    }

    // =========================================================================
    // 2. HANDSHAKE REQUEST & RESPONSE (Bắt tay xác thực TCP)
    // =========================================================================
    public static byte[] encodeHandshakeReq(HandshakeRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {

            writeString(dos, req.protocolVersion());
            dos.writeByte(req.senderType().ordinal());
            writeString(dos, req.senderId());
            writeString(dos, req.senderName());
            writeString(dos, req.authToken());
            writeNodeInfo(dos, req.nodeInfo());

            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói HandshakeRequest", e);
        }
    }

    public static HandshakeRequest decodeHandshakeReq(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String version = readString(dis);
            DiscoveryPacket.SenderType senderType = DiscoveryPacket.SenderType.values()[dis.readByte()];
            String senderId = readString(dis);
            String senderName = readString(dis);
            String authToken = readString(dis);
            NodeInfo nodeInfo = readNodeInfo(dis);

            return new HandshakeRequest(version, senderType, senderId, senderName, authToken, nodeInfo);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói HandshakeRequest", e);
        }
    }

    public static byte[] encodeHandshakeRes(HandshakeResponse res) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {

            dos.writeBoolean(res.accepted());
            writeString(dos, res.serverProtocolVersion());
            writeNodeInfo(dos, res.targetNodeInfo());
            dos.writeInt(res.negotiatedChunkSize());
            dos.writeBoolean(res.encryptionRequired());
            writeString(dos, res.sessionToken());

            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói HandshakeResponse", e);
        }
    }

    public static HandshakeResponse decodeHandshakeRes(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            boolean accepted = dis.readBoolean();
            String serverVersion = readString(dis);
            NodeInfo targetNode = readNodeInfo(dis);
            int chunkSize = dis.readInt();
            boolean encryptionRequired = dis.readBoolean();
            String sessionToken = readString(dis);

            return new HandshakeResponse(accepted, serverVersion, targetNode, chunkSize, encryptionRequired, sessionToken);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói HandshakeResponse", e);
        }
    }

    // =========================================================================
    // 3. SYNC CHECK REQUEST & RESPONSE (Đồng bộ Metadata)
    // =========================================================================
    public static byte[] encodeSyncCheckReq(SyncCheckRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {

            writeString(dos, req.deviceId());
            dos.writeByte(req.action().ordinal());
            writeString(dos, req.oldRelativePath());
            writeString(dos, req.targetVersionId());
            writeFileMetadata(dos, req.fileMetadata());

            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói SyncCheckRequest", e);
        }
    }

    public static SyncCheckRequest decodeSyncCheckReq(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String deviceId = readString(dis);
            SyncAction action = SyncAction.values()[dis.readByte()];
            String oldRelPath = readString(dis);
            String targetVerId = readString(dis);
            FileMetadata metadata = readFileMetadata(dis);

            return new SyncCheckRequest(deviceId, action, oldRelPath, targetVerId, metadata);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói SyncCheckRequest", e);
        }
    }

    public static byte[] encodeSyncCheckRes(SyncCheckResponse res) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {

            dos.writeByte(res.requiredAction().ordinal());
            writeString(dos, res.itemId());
            dos.writeInt(res.targetVersion());
            writeNodeInfo(dos, res.targetNode());

            List<Integer> missing = res.missingChunkIndexes();
            dos.writeInt(missing.size());
            for (int index : missing) {
                dos.writeInt(index);
            }
            writeString(dos, res.uploadAuthorization());

            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói SyncCheckResponse", e);
        }
    }

    public static SyncCheckResponse decodeSyncCheckRes(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            SyncAction action = SyncAction.values()[dis.readByte()];
            String itemId = readString(dis);
            int targetVersion = dis.readInt();
            NodeInfo targetNode = readNodeInfo(dis);

            int missingCount = dis.readInt();
            List<Integer> missing = new ArrayList<>(missingCount);
            for (int i = 0; i < missingCount; i++) {
                missing.add(dis.readInt());
            }
            String uploadAuthorization = readString(dis);

            return new SyncCheckResponse(action, itemId, targetVersion, targetNode, missing, uploadAuthorization);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói SyncCheckResponse", e);
        }
    }

    public static byte[] encodeSyncCommitReq(SyncCommitRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeString(dos, req.deviceId());
            writeString(dos, req.itemId());
            dos.writeInt(req.versionNumber());
            writeString(dos, req.targetNodeId());
            writeString(dos, req.uploadAuthorization());
            writeFileMetadata(dos, req.fileMetadata());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói SyncCommitRequest", e);
        }
    }

    public static SyncCommitRequest decodeSyncCommitReq(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            return new SyncCommitRequest(
                    readString(dis),
                    readString(dis),
                    dis.readInt(),
                    readString(dis),
                    readString(dis),
                    readFileMetadata(dis));
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói SyncCommitRequest", e);
        }
    }

    // =========================================================================
    // 4. CHUNK UPLOAD & CHUNK ACK (Truyền tải dữ liệu nhị phân 4MB)
    // =========================================================================
    public record ChunkPacketPayload(
            String itemId,
            int versionNumber,
            ChunkMetadata metadata,
            byte[] chunkData,
            String storageAuthorization) {

        public ChunkPacketPayload(String itemId, int versionNumber, ChunkMetadata metadata, byte[] chunkData) {
            this(itemId, versionNumber, metadata, chunkData, null);
        }

    }

    public static byte[] encodeChunkUpload(ChunkPacketPayload payload) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(payload.chunkData().length + 128); DataOutputStream dos = new DataOutputStream(baos)) {

            writeString(dos, payload.itemId());
            dos.writeInt(payload.versionNumber());

            ChunkMetadata meta = payload.metadata();
            dos.writeInt(meta.chunkIndex());
            dos.writeLong(meta.offset());
            dos.writeInt(meta.chunkSize());
            writeString(dos, meta.chunkHash());
            writeString(dos, payload.storageAuthorization());
            byte[] bytes = payload.chunkData();
            dos.writeInt(bytes.length);
            dos.write(bytes);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói ChunkPacketPayload", e);
        }
    }

    public static ChunkPacketPayload decodeChunkUpload(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String itemId = readString(dis);
            int versionNumber = dis.readInt();
            int chunkIndex = dis.readInt();
            long offset = dis.readLong();
            int chunkSize = dis.readInt();
            String chunkHash = readString(dis);
            ChunkMetadata meta = new ChunkMetadata(chunkIndex, offset, chunkSize, chunkHash, false);
            String storageAuthorization = readString(dis);
            int dataLen = dis.readInt();
            byte[] chunkData = new byte[dataLen];
            dis.readFully(chunkData);
            return new ChunkPacketPayload(itemId, versionNumber, meta, chunkData, storageAuthorization);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói ChunkPacketPayload", e);
        }
    }

    public static byte[] encodeChunkAck(ChunkAckPayload ack) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeString(dos, ack.itemId());
            dos.writeInt(ack.chunkIndex());
            dos.writeBoolean(ack.success());
            dos.writeShort(ack.errorCode() != null ? ack.errorCode().ordinal() : -1);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói ChunkAckPayload", e);
        }
    }

    public static ChunkAckPayload decodeChunkAck(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String itemId = readString(dis);
            int chunkIndex = dis.readInt();
            boolean success = dis.readBoolean();
            short errOrd = dis.readShort();
            ErrorCode errorCode = (errOrd >= 0) ? ErrorCode.values()[errOrd] : null;
            return new ChunkAckPayload(itemId, chunkIndex, success, errorCode);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói ChunkAckPayload", e);
        }
    }
// =========================================================================
// 5. NODE HEARTBEAT & ERROR PACKET
// =========================================================================

    public static byte[] encodeHeartbeat(NodeHeartbeatRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeNodeInfo(dos, req.nodeInfo());
            dos.writeInt(req.activeConnections());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói Heartbeat", e);
        }
    }

    public static NodeHeartbeatRequest decodeHeartbeat(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            NodeInfo nodeInfo = readNodeInfo(dis);
            int activeConnections = dis.readInt();
            return new NodeHeartbeatRequest(nodeInfo, activeConnections);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói Heartbeat", e);
        }
    }

    public static byte[] encodeError(ErrorCode errorCode, String detailMessage) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            dos.writeShort(errorCode.ordinal());
            writeString(dos, detailMessage != null ? detailMessage : errorCode.getDefaultMessage());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói ErrorPacket", e);
        }
    }

    // =========================================================================
    // 6. AGENT AUTH (Sử dụng dto.auth.LoginRequest & AuthResponse có sẵn)
    // =========================================================================
    public static byte[] encodeLoginReq(dto.auth.LoginRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeString(dos, req.username());
            writeString(dos, req.password());
            writeString(dos, req.deviceId());
            writeString(dos, req.deviceName());
            writeString(dos, req.twoFactorCode());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói LoginRequest", e);
        }
    }

    public static dto.auth.LoginRequest decodeLoginReq(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            return new dto.auth.LoginRequest(
                    readString(dis),
                    readString(dis),
                    readString(dis),
                    readString(dis),
                    readString(dis)
            );
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói LoginRequest", e);
        }
    }

    public static byte[] encodeAuthRes(dto.auth.AuthResponse res) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeString(dos, res.accessToken());
            writeString(dos, res.refreshToken());
            dos.writeBoolean(res.twoFactorRequired());

            dto.auth.UserProfileResponse p = res.profile();
            if (p == null) {
                dos.writeBoolean(false);
            } else {
                dos.writeBoolean(true);
                writeString(dos, p.userId());
                writeString(dos, p.username());
                writeString(dos, p.email());
                dos.writeByte(p.role().ordinal());
                dos.writeByte(p.tier().ordinal());
                dos.writeLong(p.storageQuota());
                dos.writeLong(p.usedStorage());
                dos.writeBoolean(p.twoFactorEnabled());
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói AuthResponse", e);
        }
    }

    public static dto.auth.AuthResponse decodeAuthRes(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            String accessToken = readString(dis);
            String refreshToken = readString(dis);
            boolean twoFactorRequired = dis.readBoolean();

            dto.auth.UserProfileResponse profile = null;
            if (dis.readBoolean()) {
                profile = new dto.auth.UserProfileResponse(
                        readString(dis),
                        readString(dis),
                        readString(dis),
                        model.UserRole.values()[dis.readByte()],
                        model.AccountTier.values()[dis.readByte()],
                        dis.readLong(),
                        dis.readLong(),
                        dis.readBoolean()
                );
            }
            return new dto.auth.AuthResponse(accessToken, refreshToken, twoFactorRequired, profile);
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói AuthResponse", e);
        }
    }
// =========================================================================
// CÁC HÀM HELPER ĐỌC/GHI CẤU TRÚC LỒNG NHAU (NodeInfo, FileMetadata, String)
// =========================================================================

    private static void writeNodeInfo(DataOutputStream dos, NodeInfo node) throws IOException {
        if (node == null) {
            dos.writeBoolean(false);
            return;
        }
        dos.writeBoolean(true);
        writeString(dos, node.nodeId());
        writeString(dos, node.nodeName());
        writeString(dos, node.lanIpAddress());
        writeString(dos, node.publicEndpoint());
        dos.writeInt(node.port());
        dos.writeLong(node.totalCapacity());
        dos.writeLong(node.freeSpace());
        dos.writeByte(node.status().ordinal());
        dos.writeByte(node.role().ordinal());
        dos.writeLong(node.lastHeartbeat());
    }

    private static NodeInfo readNodeInfo(DataInputStream dis) throws IOException {
        if (!dis.readBoolean()) {
            return null;
        }
        String nodeId = readString(dis);
        String nodeName = readString(dis);
        String lanIp = readString(dis);
        String pubEndpoint = readString(dis);
        int port = dis.readInt();
        long totalCap = dis.readLong();
        long freeSpace = dis.readLong();
        NodeInfo.NodeStatus status = NodeInfo.NodeStatus.values()[dis.readByte()];
        NodeInfo.NodeRole role = NodeInfo.NodeRole.values()[dis.readByte()];
        long lastHeartbeat = dis.readLong();
        return new NodeInfo(nodeId, nodeName, lanIp, pubEndpoint, port, totalCap, freeSpace, status, role, lastHeartbeat);
    }

    private static void writeFileMetadata(DataOutputStream dos, FileMetadata meta) throws IOException {
        if (meta == null) {
            dos.writeBoolean(false);
            return;
        }
        dos.writeBoolean(true);
        writeString(dos, meta.itemId());
        writeString(dos, meta.parentId());
        writeString(dos, meta.relativePath());
        writeString(dos, meta.itemName());
        writeString(dos, meta.mimeType());
        dos.writeBoolean(meta.directory());
        dos.writeInt(meta.versionNumber());
        dos.writeLong(meta.fileSize());
        writeString(dos, meta.fileHash());
        dos.writeLong(meta.lastModified());
        dos.writeBoolean(meta.deleted());
        List<ChunkMetadata> chunks = meta.chunks();
        dos.writeInt(chunks.size());
        for (ChunkMetadata chunk : chunks) {
            dos.writeInt(chunk.chunkIndex());
            dos.writeLong(chunk.offset());
            dos.writeInt(chunk.chunkSize());
            writeString(dos, chunk.chunkHash());
            dos.writeBoolean(chunk.uploaded());
        }
    }

    private static FileMetadata readFileMetadata(DataInputStream dis) throws IOException {
        if (!dis.readBoolean()) {
            return null;
        }
        String itemId = readString(dis);
        String parentId = readString(dis);
        String relPath = readString(dis);
        String itemName = readString(dis);
        String mimeType = readString(dis);
        boolean isDir = dis.readBoolean();
        int version = dis.readInt();
        long fileSize = dis.readLong();
        String fileHash = readString(dis);
        long lastMod = dis.readLong();
        boolean isDeleted = dis.readBoolean();
        int chunkCount = dis.readInt();
        List chunks = new ArrayList<>(chunkCount);
        for (int i = 0; i < chunkCount; i++) {
            chunks.add(new ChunkMetadata(
                    dis.readInt(),
                    dis.readLong(),
                    dis.readInt(),
                    readString(dis),
                    dis.readBoolean()
            ));
        }
        return new FileMetadata(itemId, parentId, relPath, itemName, mimeType, isDir, version, fileSize, fileHash, lastMod, isDeleted, chunks);
    }

    private static void writeString(DataOutputStream dos, String value) throws IOException {
        if (value == null) {
            dos.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        dos.writeInt(bytes.length);
        dos.write(bytes);
    }

    private static String readString(DataInputStream dis) throws IOException {
        int length = dis.readInt();
        if (length < 0) {
            return null;
        }
        byte[] bytes = new byte[length];
        dis.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    // Thêm vào BinarySerializer.java
    public record NodeAuthRequest(String username, String password, NodeInfo slaveNodeInfo) {

    }

    public record NodeAuthResponse(boolean success, String message, String clusterSecret, NodeInfo masterInfo) {

    }

    public static byte[] encodeNodeAuthReq(NodeAuthRequest req) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            writeString(dos, req.username());
            writeString(dos, req.password());
            writeNodeInfo(dos, req.slaveNodeInfo());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói NodeAuthRequest", e);
        }
    }

    public static NodeAuthRequest decodeNodeAuthReq(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            return new NodeAuthRequest(readString(dis), readString(dis), readNodeInfo(dis));
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói NodeAuthRequest", e);
        }
    }

    public static byte[] encodeNodeAuthRes(NodeAuthResponse res) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); DataOutputStream dos = new DataOutputStream(baos)) {
            dos.writeBoolean(res.success());
            writeString(dos, res.message());
            writeString(dos, res.clusterSecret());
            writeNodeInfo(dos, res.masterInfo());
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException("ENCODE_ERROR", "Lỗi đóng gói NodeAuthResponse", e);
        }
    }

    public static NodeAuthResponse decodeNodeAuthRes(byte[] data) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            return new NodeAuthResponse(dis.readBoolean(), readString(dis), readString(dis), readNodeInfo(dis));
        } catch (IOException e) {
            throw new StorageException("DECODE_ERROR", "Lỗi giải gói NodeAuthResponse", e);
        }
    }

}
