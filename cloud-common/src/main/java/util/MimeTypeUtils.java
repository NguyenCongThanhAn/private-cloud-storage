package util;


import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class MimeTypeUtils {

    private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

    private static final Map<String, String> EXTENSION_MIME_MAP = Map.ofEntries(
            // Hình ảnh
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("svg", "image/svg+xml"),
            // Video & Âm thanh
            Map.entry("mp4", "video/mp4"),
            Map.entry("webm", "video/webm"),
            Map.entry("mkv", "video/x-matroska"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("wav", "audio/wav"),
            // Tài liệu & Văn bản
            Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("csv", "text/csv"),
            Map.entry("json", "application/json"),
            Map.entry("xml", "application/xml"),
            Map.entry("html", "text/html"),
            Map.entry("css", "text/css"),
            Map.entry("js", "text/javascript"),
            Map.entry("java", "text/x-java-source")
    );

    private MimeTypeUtils() {
    }

    /**
     * Xác định MIME type từ đường dẫn tệp tin thực tế trên ổ đĩa
     */
    public static String detectMimeType(Path filePath) {
        if (filePath == null) {
            return DEFAULT_MIME_TYPE;
        }
        if (Files.isDirectory(filePath)) {
            return "inode/directory";
        }

        String byExtension = detectByFileName(filePath.getFileName().toString());
        if (!DEFAULT_MIME_TYPE.equals(byExtension)) {
            return byExtension;
        }

        try {
            String probed = Files.probeContentType(filePath);
            return (probed != null && !probed.isBlank()) ? probed : DEFAULT_MIME_TYPE;
        } catch (IOException e) {
            return DEFAULT_MIME_TYPE;
        }
    }

    /**
     * Xác định MIME type chỉ dựa vào tên file (dùng khi chưa có file vật lý)
     */
    public static String detectByFileName(String fileName) {
        if (fileName == null || !fileName.contains(".")) {
            return DEFAULT_MIME_TYPE;
        }
        String ext = fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase();
        return EXTENSION_MIME_MAP.getOrDefault(ext, DEFAULT_MIME_TYPE);
    }

    /**
     * Kiểm tra MIME type có hỗ trợ xem trước trực tiếp trên trình duyệt web hay không
     */
    public static boolean isPreviewable(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return false;
        }
        return mimeType.startsWith("image/")
                || mimeType.startsWith("video/")
                || mimeType.startsWith("audio/")
                || mimeType.startsWith("text/")
                || mimeType.equals("application/pdf")
                || mimeType.equals("application/json");
    }
}
