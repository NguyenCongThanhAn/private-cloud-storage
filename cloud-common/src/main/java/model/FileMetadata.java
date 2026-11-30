package model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import util.PathUtils;

import java.util.Collections;
import java.util.List;
import util.MimeTypeUtils;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record FileMetadata(
        String itemId,
        String parentId,
        String relativePath,
        String itemName,
        String mimeType,         // Định dạng file (VD: "image/png", "application/pdf") để hỗ trợ Web Preview
        boolean directory,
        int versionNumber,
        long fileSize,
        String fileHash,
        long lastModified,
        boolean deleted,
        List<ChunkMetadata> chunks
) {
    // Compact Constructor: Tự động chuẩn hóa đường dẫn và đảm bảo dữ liệu hợp lệ
    public FileMetadata {
        if (relativePath != null) {
            relativePath = PathUtils.normalizeRelativePath(relativePath);
        }
        if (versionNumber <= 0) {
            versionNumber = 1;
        }
        if (directory) {
            mimeType = "inode/directory";
        } else if (mimeType == null || mimeType.isBlank()) {
            mimeType = "application/octet-stream";
        }
        chunks = (chunks == null) ? Collections.emptyList() : List.copyOf(chunks);
    }

    /**
     * Hàm tạo nhanh metadata dành cho thư mục
     */
    public static FileMetadata forDirectory(String itemId, String parentId, String relativePath, String itemName, long lastModified) {
        return new FileMetadata(
                itemId,
                parentId,
                relativePath,
                itemName,
                "inode/directory",
                true,
                1,
                0L,
                null,
                lastModified,
                false,
                Collections.emptyList()
        );
    }

    @JsonIgnore
    public boolean isChunked() {
        return !chunks.isEmpty();
    }

    @JsonIgnore
    public int getTotalChunks() {
        return chunks.size();
    }

    /**
     * Kiểm tra nhanh xem tệp tin này có thể xem trước trực tiếp trên trình duyệt web hay không
     */
    @JsonIgnore
    public boolean isPreviewable() {
        return MimeTypeUtils.isPreviewable(mimeType);
    }
}
