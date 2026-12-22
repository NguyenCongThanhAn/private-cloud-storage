package service;

import util.PathUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

public final class AgentSyncState {

    public record Entry(String relativePath, String itemId, String fileHash, int versionNumber, boolean directory) {}

    private final Path stateFile;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public AgentSyncState(Path appDir) {
        this.stateFile = appDir.resolve("sync-manifest.properties");
        load();
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    public synchronized boolean contains(String relativePath) {
        return entries.containsKey(key(relativePath));
    }

    public synchronized void record(String relativePath, String itemId, String hash, boolean directory) {
        record(relativePath, itemId, hash, 1, directory);
    }

    public synchronized void record(
            String relativePath,
            String itemId,
            String hash,
            int versionNumber,
            boolean directory
    ) {
        String normalized = PathUtils.normalizeRelativePath(relativePath);
        entries.put(key(normalized), new Entry(normalized, itemId, hash, versionNumber, directory));
        save();
    }

    public synchronized Entry find(String relativePath) {
        return entries.get(key(relativePath));
    }

    public synchronized Entry findByItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) return null;
        return entries.values().stream()
                .filter(entry -> itemId.equals(entry.itemId()))
                .findFirst()
                .orElse(null);
    }

    public synchronized void movePathPrefix(String oldPath, String newPath) {
        String oldNormalized = PathUtils.normalizeRelativePath(oldPath);
        String newNormalized = PathUtils.normalizeRelativePath(newPath);
        String oldPrefix = oldNormalized + "/";
        List<Entry> moved = entries.values().stream()
                .filter(entry -> entry.relativePath().equalsIgnoreCase(oldNormalized)
                        || entry.relativePath().toLowerCase(Locale.ROOT)
                        .startsWith(oldPrefix.toLowerCase(Locale.ROOT)))
                .toList();
        entries.entrySet().removeIf(entry -> entry.getValue().relativePath().equalsIgnoreCase(oldNormalized)
                || entry.getValue().relativePath().toLowerCase(Locale.ROOT)
                .startsWith(oldPrefix.toLowerCase(Locale.ROOT)));
        for (Entry entry : moved) {
            String suffix = entry.relativePath().substring(oldNormalized.length());
            String nextPath = newNormalized + suffix;
            entries.put(key(nextPath), new Entry(nextPath, entry.itemId(), entry.fileHash(),
                    entry.versionNumber(), entry.directory()));
        }
        save();
    }

    public synchronized void removePathAndDescendants(String relativePath) {
        String normalized = PathUtils.normalizeRelativePath(relativePath);
        String prefix = normalized.endsWith("/") ? normalized : normalized + "/";
        entries.entrySet().removeIf(entry -> entry.getValue().relativePath().equalsIgnoreCase(normalized)
                || entry.getValue().relativePath().toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT)));
        save();
    }

    private void load() {
        if (!Files.exists(stateFile)) return;
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(stateFile)) {
            properties.load(input);
            for (String propertyName : properties.stringPropertyNames()) {
                String decodedPath = new String(
                        Base64.getUrlDecoder().decode(propertyName), java.nio.charset.StandardCharsets.UTF_8);
                String[] fields = properties.getProperty(propertyName).split("\\|", -1);
                if (fields.length == 3 || fields.length == 4) {
                    entries.put(key(decodedPath), new Entry(
                            decodedPath,
                            fields[0].isBlank() ? null : fields[0],
                            fields[1].isBlank() ? null : fields[1],
                            fields.length == 4 ? Integer.parseInt(fields[2]) : 1,
                            Boolean.parseBoolean(fields[fields.length - 1])));
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new RuntimeException("Không thể đọc manifest đồng bộ của Agent", e);
        }
    }

    private void save() {
        Properties properties = new Properties();
        for (Entry entry : entries.values()) {
            String propertyName = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    entry.relativePath().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            properties.setProperty(propertyName, String.join("|",
                    entry.itemId() == null ? "" : entry.itemId(),
                    entry.fileHash() == null ? "" : entry.fileHash(),
                    Integer.toString(entry.versionNumber()),
                    Boolean.toString(entry.directory())));
        }
        try {
            Files.createDirectories(stateFile.getParent());
            try (OutputStream output = Files.newOutputStream(stateFile)) {
                properties.store(output, "Private Cloud Agent sync manifest");
            }
        } catch (IOException e) {
            throw new RuntimeException("Không thể lưu manifest đồng bộ của Agent", e);
        }
    }

    private String key(String relativePath) {
        return PathUtils.normalizeRelativePath(relativePath).toLowerCase(Locale.ROOT);
    }
}
