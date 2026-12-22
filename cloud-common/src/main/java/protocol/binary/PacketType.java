package protocol.binary;

import exception.StorageException;

public enum PacketType {
    // --- 0x0X: Discovery & Keep-Alive (UDP / TCP) ---
    DISCOVER_REQ((byte) 0x01),
    DISCOVER_RES((byte) 0x02),
    PING((byte) 0x05),
    PONG((byte) 0x06),
    // --- 0x1X: Handshake & Xác thực ---
    HANDSHAKE_REQ((byte) 0x10),
    HANDSHAKE_RES((byte) 0x11),
    // Thêm vào nhóm 0x1X: Handshake & Xác thực trong PacketType.java
    NODE_AUTH_REQ((byte) 0x12), // Slave gửi username/password lên Master để xin gia nhập cụm
    NODE_AUTH_RES((byte) 0x13), // Master trả về kết quả + clusterSecret nếu đăng nhập thành công
    AGENT_AUTH_REQ((byte) 0x14), // Agent gửi username/password + deviceId lên Master để đăng nhập
    AGENT_AUTH_RES((byte) 0x15), // Master trả về kết quả + authToken lưu vào agent.properties
    // --- 0x2X: Đồng bộ Metadata (Agent <-> Node) ---
    SYNC_CHECK_REQ((byte) 0x20),
    SYNC_CHECK_RES((byte) 0x21),
    DELTA_SYNC_REQ((byte) 0x22),
    DELTA_SYNC_RES((byte) 0x23),
    SYNC_COMMIT_REQ((byte) 0x24),
    SYNC_COMMIT_RES((byte) 0x25),
    // --- 0x3X: Quản lý Cụm & Đồng bộ giữa các Node ---
    HEARTBEAT((byte) 0x30),
    NODE_GOSSIP((byte) 0x31),
    NODE_SYNC_REQ((byte) 0x32),
    NODE_SYNC_RES((byte) 0x33),
    // --- 0x4X: Truyền tải Dữ liệu Nhị phân (Chunk Transfer 2 chiều) ---
    CHUNK_UPLOAD((byte) 0x40),
    CHUNK_DOWNLOAD_REQ((byte) 0x41),
    CHUNK_ACK((byte) 0x42),
    CHUNK_DOWNLOAD_RES((byte) 0x43),
    CHUNK_UPLOAD_ABORT((byte) 0x44),
    ITEM_STORAGE_DELETE((byte) 0x45),
    // --- 0xFF: Báo lỗi ---
    ERROR((byte) 0xFF);

    private final byte code;

    PacketType(byte code) {
        this.code = code;
    }

    public byte getCode() {
        return code;
    }

    public static PacketType fromCode(byte code) {
        for (PacketType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new StorageException("UNKNOWN_PACKET_TYPE", "Mã gói tin không xác định: " + code);
    }
}
