package model;


import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChunkMetadata(
        int chunkIndex,
        long offset,
        int chunkSize,
        String chunkHash,
        boolean uploaded
) {
    // Tạo bản sao mới với trạng thái uploaded đã cập nhật (vì Record là immutable)
    public ChunkMetadata markAsUploaded() {
        return new ChunkMetadata(chunkIndex, offset, chunkSize, chunkHash, true);
    }
}
