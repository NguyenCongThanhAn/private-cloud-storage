package model;


public enum SyncAction {
    // Sự kiện từ Agent
    CREATE,
    UPDATE,
    DELETE,
    RENAME_OR_MOVE,
    RESTORE_VERSION,   // Khôi phục tệp tin về một phiên bản cũ trong lịch sử

    // Chỉ thị từ Storage Node
    UPLOAD_REQUIRED,
    DOWNLOAD_REQUIRED,
    NO_ACTION,
    CONFLICT,

    // Đồng bộ giữa các Storage Node
    REPLICATE_PUSH,
    REPLICATE_PULL,
    MIGRATE_CLEANUP
}
