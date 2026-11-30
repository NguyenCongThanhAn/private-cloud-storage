package protocol;


public final class CloudConstants {

    private CloudConstants() {
    }

    // --- Cấu hình Mạng & Discovery ---
    public static final String PROTOCOL_VERSION = "1.0";
    public static final int DEFAULT_NODE_PORT = 8080;
    public static final int LAN_DISCOVERY_PORT = 8888;
    public static final String DISCOVERY_MAGIC_HEADER = "PRIVATE_CLOUD_DISCOVERY_V1";
    public static final long HEARTBEAT_INTERVAL_MS = 15_000L; // 15 giây gửi nhịp tim 1 lần
    public static final long NODE_OFFLINE_TIMEOUT_MS = 45_000L; // Quá 45 giây không phản hồi -> OFFLINE

    // --- Cấu hình File & Chunking ---
    public static final int DEFAULT_CHUNK_SIZE = 4 * 1024 * 1024; // 4MB mỗi mảnh
    public static final int SHARE_TOKEN_LENGTH = 10; // Độ dài mã token trên link chia sẻ (VD: /s/a8F9k2LmPq)

    // --- Custom HTTP Headers (Dùng khi truyền binary chunk hoặc xác thực) ---
    public static final String HEADER_AUTH_TOKEN = "X-Cloud-Token";
    public static final String HEADER_DEVICE_ID = "X-Device-Id";
    public static final String HEADER_NODE_ID = "X-Node-Id";
    public static final String HEADER_ITEM_ID = "X-Item-Id";
    public static final String HEADER_VERSION_NUMBER = "X-Version-Number";
    public static final String HEADER_CHUNK_INDEX = "X-Chunk-Index";
    public static final String HEADER_CHUNK_OFFSET = "X-Chunk-Offset";
    public static final String HEADER_CHUNK_HASH = "X-Chunk-Hash";

    // --- Tiền tố đường dẫn API chuẩn ---
    public static final String API_V1_PREFIX = "/api/v1";
    public static final String PUBLIC_SHARE_PREFIX = "/s";
}
