package dto.sync;


import model.FileMetadata;
import model.SyncAction;

public record SyncCheckRequest(
        String deviceId,
        SyncAction action,
        String oldRelativePath,   // Dùng khi action == RENAME_OR_MOVE
        String targetVersionId,   // Dùng khi action == RESTORE_VERSION
        FileMetadata fileMetadata
) {}
