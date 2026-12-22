package dto.sync;

import model.FileMetadata;

public record SyncCommitRequest(
        String deviceId,
        String itemId,
        int versionNumber,
        String targetNodeId,
        String uploadAuthorization,
        FileMetadata fileMetadata
) {
}
