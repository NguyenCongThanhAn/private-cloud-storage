package protocol.binary;

import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.node.NodeHeartbeatRequest;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import protocol.DiscoveryPacket;
import protocol.ErrorCode;

import java.io.IOException;
import java.io.OutputStream;

public final class PacketSender {

    private static final byte[] EMPTY_PAYLOAD = new byte[0];
    private PacketSender() {
    }

    private static void sendSafe(OutputStream out, PacketType type, byte flags, byte[] payload) throws IOException {
        synchronized (out) {
            BinaryPacketCodec.writeFrame(out, type, flags, payload);
        }
    }

    // =========================================================================
    // 0x0X: DISCOVERY & KEEP-ALIVE
    // =========================================================================
    public static void sendDiscoverReq(OutputStream out, DiscoveryPacket packet) throws IOException {
        sendSafe(out, PacketType.DISCOVER_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeDiscovery(packet));
    }

    public static void sendDiscoverRes(OutputStream out, DiscoveryPacket packet) throws IOException {
        sendSafe(out, PacketType.DISCOVER_RES, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeDiscovery(packet));
    }

    public static void sendPing(OutputStream out) throws IOException {
        sendSafe(out, PacketType.PING, BinaryPacketCodec.FLAG_NONE, EMPTY_PAYLOAD);
    }

    public static void sendPong(OutputStream out) throws IOException {
        sendSafe(out, PacketType.PONG, BinaryPacketCodec.FLAG_NONE, EMPTY_PAYLOAD);
    }

    // =========================================================================
    // 0x1X: HANDSHAKE & XÁC THỰC (NODE & AGENT)
    // =========================================================================
    public static void sendHandshakeReq(OutputStream out, HandshakeRequest req) throws IOException {
        sendSafe(out, PacketType.HANDSHAKE_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeHandshakeReq(req));
    }

    public static void sendHandshakeRes(OutputStream out, HandshakeResponse res) throws IOException {
        sendSafe(out, PacketType.HANDSHAKE_RES, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeHandshakeRes(res));
    }

    public static void sendNodeAuthReq(OutputStream out, BinarySerializer.NodeAuthRequest req) throws IOException {
        sendSafe(out, PacketType.NODE_AUTH_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeNodeAuthReq(req));
    }

    public static void sendNodeAuthRes(OutputStream out, BinarySerializer.NodeAuthResponse res) throws IOException {
        sendSafe(out, PacketType.NODE_AUTH_RES, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeNodeAuthRes(res));
    }

    public static void sendAgentAuthReq(OutputStream out, LoginRequest req) throws IOException {
        sendSafe(out, PacketType.AGENT_AUTH_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeLoginReq(req));
    }

    public static void sendAgentAuthRes(OutputStream out, AuthResponse res) throws IOException {
        sendSafe(out, PacketType.AGENT_AUTH_RES, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeAuthRes(res));
    }

    // =========================================================================
    // 0x2X: ĐỒNG BỘ METADATA (AGENT <-> NODE)
    // =========================================================================
    public static void sendSyncCheckReq(OutputStream out, SyncCheckRequest req) throws IOException {
        sendSafe(out, PacketType.SYNC_CHECK_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeSyncCheckReq(req));
    }

    public static void sendSyncCheckRes(OutputStream out, SyncCheckResponse res) throws IOException {
        sendSafe(out, PacketType.SYNC_CHECK_RES, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeSyncCheckRes(res));
    }

    public static void sendSyncCommitReq(OutputStream out, SyncCommitRequest req) throws IOException {
        sendSafe(out, PacketType.SYNC_COMMIT_REQ, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeSyncCommitReq(req));
    }

    // (Sẵn sàng bổ sung sendDeltaSyncReq / sendDeltaSyncRes 0x22 - 0x23 khi có encode trong BinarySerializer)

    // =========================================================================
    // 0x3X: QUẢN LÝ CỤM & ĐỒNG BỘ GIỮA CÁC NODE
    // =========================================================================
    public static void sendHeartbeat(OutputStream out, NodeHeartbeatRequest req) throws IOException {
        sendSafe(out, PacketType.HEARTBEAT, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeHeartbeat(req));
    }

    // (Sẵn sàng bổ sung sendNodeGossip 0x31 và sendNodeSyncReq/Res 0x32 - 0x33 khi có encode trong BinarySerializer)

    // =========================================================================
    // 0x4X: TRUYỀN TẢI DỮ LIỆU NHỊ PHÂN (CHUNK TRANSFER)
    // =========================================================================
    public static void sendChunkUpload(OutputStream out, BinarySerializer.ChunkPacketPayload chunk, byte flags) throws IOException {
        sendSafe(out, PacketType.CHUNK_UPLOAD, flags, BinarySerializer.encodeChunkUpload(chunk));
    }

    public static void sendChunkAck(OutputStream out, ChunkAckPayload ack) throws IOException {
        sendSafe(out, PacketType.CHUNK_ACK, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeChunkAck(ack));
    }

    // =========================================================================
    // 0xFF: BÁO LỖI HỆ THỐNG
    // =========================================================================
    public static void sendError(OutputStream out, ErrorCode errorCode, String detailMessage) throws IOException {
        sendSafe(out, PacketType.ERROR, BinaryPacketCodec.FLAG_NONE, BinarySerializer.encodeError(errorCode, detailMessage));
    }
}
