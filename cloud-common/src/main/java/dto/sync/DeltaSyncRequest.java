package dto.sync;


public record DeltaSyncRequest(
        String deviceId,
        long lastSyncTimestamp
) {}
