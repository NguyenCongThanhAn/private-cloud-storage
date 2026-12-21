package protocol;


public enum ErrorCode {
    // Lỗi hệ thống & Chung
    INTERNAL_ERROR("Lỗi xử lý nội bộ trên máy chủ"),
    INVALID_REQUEST("Dữ liệu yêu cầu không hợp lệ"),

    // Lỗi Xác thực & Bảo mật
    UNAUTHORIZED("Chưa đăng nhập hoặc token không hợp lệ"),
    ACCESS_DENIED("Không có quyền truy cập tài nguyên này"),
    IP_BLOCKED("Địa chỉ IP bị chặn bởi quy tắc tường lửa"),
    INVALID_2FA_CODE("Mã xác thực 2 bước không chính xác"),

    // Lỗi Lưu trữ & File (StorageException)
    FILE_NOT_FOUND("Không tìm thấy tệp tin hoặc thư mục"),
    PREVIEW_UNSUPPORTED("Liên kết chỉ xem không hỗ trợ xem trước loại tệp này."),
    INVALID_PATH("Đường dẫn tệp tin không hợp lệ"),
    PATH_TRAVERSAL("Phát hiện truy cập đường dẫn trái phép"),
    FILE_READ_ERROR("Lỗi khi đọc tệp tin từ ổ đĩa"),
    CHUNK_READ_ERROR("Lỗi khi đọc mảnh dữ liệu (chunk)"),
    CHUNK_WRITE_ERROR("Lỗi khi ghi mảnh dữ liệu xuống ổ đĩa"),
    CORRUPTED_CHUNK("Mảnh dữ liệu bị hỏng hoặc sai mã kiểm tra SHA-256"),
    QUOTA_EXCEEDED("Dung lượng lưu trữ của tài khoản đã đầy"),

    // Lỗi Mã hóa (CryptoException)
    ALGORITHM_NOT_SUPPORTED("Thuật toán mã hóa không được hỗ trợ"),
    KEY_GENERATION_FAILED("Không thể khởi tạo khóa mã hóa"),
    ENCRYPTION_FAILED("Lỗi trong quá trình mã hóa dữ liệu"),
    DECRYPTION_FAILED("Giải mã thất bại do sai khóa hoặc dữ liệu bị thay đổi"),

    // Lỗi Đồng bộ & Mạng Node (SyncConflictException & NetworkNodeException)
    SYNC_CONFLICT("Xung đột phiên bản tệp tin giữa các thiết bị"),
    NODE_OFFLINE("Máy trạm lưu trữ (Storage Node) hiện không trực tuyến"),
    NODE_STORAGE_FULL("Ổ cứng trên Storage Node đã hết dung lượng trống"),

    // Lỗi Chia sẻ Link
    SHARE_LINK_NOT_FOUND("Liên kết chia sẻ không tồn tại"),
    SHARE_LINK_EXPIRED("Liên kết chia sẻ đã hết hạn sử dụng"),
    SHARE_PASSWORD_REQUIRED("Liên kết này yêu cầu mật khẩu để truy cập"),
    SHARE_INVALID_PASSWORD("Mật khẩu mở khóa liên kết không chính xác");

    private final String defaultMessage;

    ErrorCode(String defaultMessage) {
        this.defaultMessage = defaultMessage;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
