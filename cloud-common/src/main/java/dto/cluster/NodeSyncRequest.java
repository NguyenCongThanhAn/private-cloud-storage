package dto.cluster;


import model.FileMetadata;
import model.SyncAction;

public record NodeSyncRequest(
        String sourceNodeId,
        String targetNodeId,
        SyncAction action,          // REPLICATE_PUSH, REPLICATE_PULL, MIGRATE_CLEANUP
        FileMetadata fileMetadata
) {}
