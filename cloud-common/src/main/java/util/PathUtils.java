package util;

import exception.StorageException;

import java.nio.file.Path;

public final class PathUtils {

    private PathUtils() {
    }

    public static String normalizeRelativePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "/";
        }
        String normalized = rawPath.trim().replace("\\", "/").replaceAll("/+", "/");
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        if (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public static String toRelativePath(Path rootDir, Path targetFile) throws StorageException {
        Path normalizedRoot = rootDir.toAbsolutePath().normalize();
        Path normalizedTarget = targetFile.toAbsolutePath().normalize();

        if (!normalizedTarget.startsWith(normalizedRoot)) {
            throw new StorageException("INVALID_PATH", "File nằm ngoài thư mục gốc đồng bộ: " + targetFile);
        }
        String rel = normalizedRoot.relativize(normalizedTarget).toString();
        return normalizeRelativePath(rel);
    }

    public static Path resolveSafePath(Path rootDir, String relativePath) throws StorageException {
        Path normalizedRoot = rootDir.toAbsolutePath().normalize();
        String cleanRel = normalizeRelativePath(relativePath).substring(1);
        Path resolved = normalizedRoot.resolve(cleanRel).normalize();

        if (!resolved.startsWith(normalizedRoot)) {
            throw new StorageException("PATH_TRAVERSAL", "Phát hiện đường dẫn không hợp lệ (Path Traversal): " + relativePath);
        }
        return resolved;
    }

    public static String extractItemName(String relativePath) {
        String normalized = normalizeRelativePath(relativePath);
        if ("/".equals(normalized)) {
            return "";
        }
        int lastSlash = normalized.lastIndexOf('/');
        return normalized.substring(lastSlash + 1);
    }
}
