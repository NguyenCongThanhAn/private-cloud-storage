package dto.sync;


import protocol.ErrorCode;

public record ChunkAckPayload(
        String itemId,
        int chunkIndex,
        boolean success,
        ErrorCode errorCode
) {
    public static ChunkAckPayload ok(String itemId, int chunkIndex) {
        return new ChunkAckPayload(itemId, chunkIndex, true, null);
    }

    public static ChunkAckPayload fail(String itemId, int chunkIndex, ErrorCode errorCode) {
        return new ChunkAckPayload(itemId, chunkIndex, false, errorCode);
    }
}
