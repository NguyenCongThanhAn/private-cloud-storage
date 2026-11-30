package model;


import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record FileVersionInfo(
        String versionId,
        String itemId,
        int versionNumber,
        long fileSize,
        String fileHash,
        String modifiedByDevice, // Tên hoặc ID thiết bị đã tạo ra phiên bản này
        long createdAt           // Thời điểm lưu phiên bản (Unix timestamp ms)
) {}
