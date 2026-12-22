package repository;

import model.FileMetadata;
import model.NodeInfo;
import dto.sync.SyncChange;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import exception.NetworkNodeException;
import util.PathUtils;

public class CloudItemRepository {

    public record StoredFileLocation(
            FileMetadata metadata,
            NodeInfo storageNode,
            String physicalPath
    ) {}

    public record FileVersionInfo(
            int versionNumber,
            long fileSize,
            String fileHash,
            String modifiedByDevice,
            long createdAt,
            boolean current
    ) {}

    public record TrashItem(FileMetadata metadata, long deletedAt) {}

    public record TrashStorageTarget(String itemId, NodeInfo storageNode) {}

    public record ExpiredTrashItem(String ownerId, String itemId) {}

    private final DatabaseManager dbManager;

    public CloudItemRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public List<FileMetadata> findItemsByOwner(String ownerId, String parentId) {
        return findItemsByOwner(ownerId, parentId, false);
    }

    public List<FileMetadata> findItemsByOwner(String ownerId, String parentId, boolean synced) {
        String sql = (parentId == null)
                ? "SELECT c.*, v.file_size, v.file_hash FROM cloud_items c LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number WHERE c.owner_id = ? AND c.parent_id IS NULL AND c.is_deleted = 0 AND c.is_synced = ? ORDER BY c.is_directory DESC, c.item_name ASC"
                : "SELECT c.*, v.file_size, v.file_hash FROM cloud_items c LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number WHERE c.owner_id = ? AND c.parent_id = ? AND c.is_deleted = 0 AND c.is_synced = ? ORDER BY c.is_directory DESC, c.item_name ASC";

        List<FileMetadata> list = new ArrayList<>();
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            if (parentId != null) {
                ps.setString(2, parentId);
                ps.setInt(3, synced ? 1 : 0);
            } else {
                ps.setInt(2, synced ? 1 : 0);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new FileMetadata(
                            rs.getString("id"),
                            rs.getString("parent_id"),
                            rs.getString("relative_path"),
                            rs.getString("item_name"),
                            rs.getString("mime_type"),
                            rs.getInt("is_directory") == 1,
                            rs.getInt("current_version"),
                            rs.getLong("file_size"),
                            rs.getString("file_hash"),
                            rs.getLong("last_update"),
                            false,
                            Collections.emptyList()
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn danh sách tệp tin", e);
        }
        return list;
    }

    public Optional<StoredFileLocation> findFileLocation(String itemId) {
        String sql = """
                SELECT c.*, v.file_size, v.file_hash, v.physical_path,
                       n.node_id, n.node_name, n.lan_ip, n.public_endpoint, n.port,
                       n.total_capacity, n.free_space, n.status, n.role, n.last_heartbeat
                FROM cloud_items c
                JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                JOIN storage_nodes n ON v.node_id = n.node_id
                WHERE c.id = ? AND c.is_deleted = 0
                LIMIT 1
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    FileMetadata meta = new FileMetadata(
                            rs.getString("id"),
                            rs.getString("parent_id"),
                            rs.getString("relative_path"),
                            rs.getString("item_name"),
                            rs.getString("mime_type"),
                            rs.getInt("is_directory") == 1,
                            rs.getInt("current_version"),
                            rs.getLong("file_size"),
                            rs.getString("file_hash"),
                            rs.getLong("last_update"),
                            false,
                            Collections.emptyList()
                    );
                    NodeInfo node = new NodeInfo(
                            rs.getString("node_id"),
                            rs.getString("node_name"),
                            rs.getString("lan_ip"),
                            rs.getString("public_endpoint"),
                            rs.getInt("port"),
                            rs.getLong("total_capacity"),
                            rs.getLong("free_space"),
                            NodeInfo.NodeStatus.valueOf(rs.getString("status")),
                            NodeInfo.NodeRole.valueOf(rs.getString("role")),
                            rs.getLong("last_heartbeat")
                    );
                    return Optional.of(new StoredFileLocation(meta, node, rs.getString("physical_path")));
                }

            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm vị trí lưu trữ tệp tin", e);
        }
        return Optional.empty();
    }

    public List<FileVersionInfo> findFileVersions(String ownerId, String itemId) {
        List<FileVersionInfo> versions = new ArrayList<>();
        String sql = """
                SELECT v.version_number, v.file_size, v.file_hash, v.modified_by_device,
                       v.created_at, c.current_version
                FROM cloud_items c
                JOIN file_versions v ON c.id = v.item_id
                WHERE c.id = ? AND c.owner_id = ? AND c.is_deleted = 0 AND c.is_directory = 0
                ORDER BY v.version_number DESC
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int version = rs.getInt("version_number");
                    versions.add(new FileVersionInfo(
                            version,
                            rs.getLong("file_size"),
                            rs.getString("file_hash"),
                            rs.getString("modified_by_device"),
                            rs.getLong("created_at"),
                            version == rs.getInt("current_version")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn lịch sử phiên bản tệp", e);
        }
        return versions;
    }

    public List<TrashItem> findTrashItems(String ownerId) {
        List<TrashItem> items = new ArrayList<>();
        String sql = """
                SELECT c.*, v.file_size, v.file_hash
                FROM cloud_items c
                LEFT JOIN file_versions v
                  ON c.id = v.item_id AND c.current_version = v.version_number
                WHERE c.owner_id = ? AND c.is_deleted = 1
                  AND (c.parent_id IS NULL OR NOT EXISTS (
                      SELECT 1 FROM cloud_items p
                      WHERE p.id = c.parent_id AND p.owner_id = c.owner_id AND p.is_deleted = 1
                  ))
                ORDER BY c.deleted_at DESC, c.item_name ASC
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    FileMetadata metadata = new FileMetadata(
                            rs.getString("id"),
                            rs.getString("parent_id"),
                            rs.getString("relative_path"),
                            rs.getString("item_name"),
                            rs.getString("mime_type"),
                            rs.getInt("is_directory") == 1,
                            rs.getInt("current_version"),
                            rs.getLong("file_size"),
                            rs.getString("file_hash"),
                            rs.getLong("last_update"),
                            true,
                            Collections.emptyList());
                    items.add(new TrashItem(metadata, rs.getLong("deleted_at")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn thùng rác", e);
        }
        return items;
    }

    public List<SyncChange> findSyncChanges(String ownerId, long afterSequence, int limit) {
        List<SyncChange> changes = new ArrayList<>();
        String sql = """
                SELECT s.change_id, s.action, s.item_id, s.relative_path, s.item_name,
                       s.mime_type, s.is_directory, s.version_number, s.file_size, s.file_hash,
                       s.last_update
                FROM sync_changes s
                JOIN cloud_items c ON c.id = s.item_id AND c.owner_id = s.owner_id
                WHERE s.owner_id = ? AND c.is_synced = 1 AND s.change_id > ?
                  AND s.change_id = (
                      SELECT MAX(latest.change_id) FROM sync_changes latest
                      WHERE latest.owner_id = s.owner_id AND latest.item_id = s.item_id
                  )
                ORDER BY s.change_id ASC
                LIMIT ?
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            ps.setLong(2, afterSequence);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String action = rs.getString("action");
                    boolean deleted = "TRASH".equals(action) || "PURGE".equals(action);
                    FileMetadata metadata = new FileMetadata(
                            rs.getString("item_id"),
                            null,
                            rs.getString("relative_path"),
                            rs.getString("item_name"),
                            rs.getString("mime_type"),
                            rs.getInt("is_directory") == 1,
                            rs.getInt("version_number"),
                            rs.getLong("file_size"),
                            rs.getString("file_hash"),
                            rs.getLong("last_update"),
                            deleted,
                            Collections.emptyList());
                    changes.add(new SyncChange(rs.getLong("change_id"), action, metadata));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn thay đổi đồng bộ", e);
        }
        return changes;
    }

    public Optional<StoredFileLocation> findFileVersionLocation(
            String ownerId,
            String itemId,
            int versionNumber
    ) {
        String sql = """
                SELECT c.id, c.parent_id, c.relative_path, c.item_name, c.mime_type, v.created_at,
                       v.version_number, v.file_size, v.file_hash, v.physical_path,
                       n.node_id, n.node_name, n.lan_ip, n.public_endpoint, n.port,
                       n.total_capacity, n.free_space, n.status, n.role, n.last_heartbeat
                FROM cloud_items c
                JOIN file_versions v ON c.id = v.item_id
                JOIN storage_nodes n ON v.node_id = n.node_id
                WHERE c.id = ? AND c.owner_id = ? AND c.is_deleted = 0 AND c.is_directory = 0
                  AND v.version_number = ?
                LIMIT 1
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            ps.setInt(3, versionNumber);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                FileMetadata metadata = new FileMetadata(
                        rs.getString("id"),
                        rs.getString("parent_id"),
                        rs.getString("relative_path"),
                        rs.getString("item_name"),
                        rs.getString("mime_type"),
                        false,
                        rs.getInt("version_number"),
                        rs.getLong("file_size"),
                        rs.getString("file_hash"),
                        rs.getLong("created_at"),
                        false,
                        Collections.emptyList());
                NodeInfo node = new NodeInfo(
                        rs.getString("node_id"),
                        rs.getString("node_name"),
                        rs.getString("lan_ip"),
                        rs.getString("public_endpoint"),
                        rs.getInt("port"),
                        rs.getLong("total_capacity"),
                        rs.getLong("free_space"),
                        NodeInfo.NodeStatus.valueOf(rs.getString("status")),
                        NodeInfo.NodeRole.valueOf(rs.getString("role")),
                        rs.getLong("last_heartbeat"));
                return Optional.of(new StoredFileLocation(
                        metadata, node, rs.getString("physical_path")));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm vị trí lưu phiên bản tệp", e);
        }
    }

    public Optional<String> findOwnerId(String itemId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT owner_id FROM cloud_items WHERE id = ? AND is_deleted = 0")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString("owner_id")) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh chủ sở hữu tệp", e);
        }
    }

    public Optional<FileMetadata> findItemByOwner(String ownerId, String itemId) {
        String sql = """
                SELECT c.*, v.file_size, v.file_hash
                FROM cloud_items c
                LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                WHERE c.id = ? AND c.owner_id = ? AND c.is_deleted = 0
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new FileMetadata(
                        rs.getString("id"),
                        rs.getString("parent_id"),
                        rs.getString("relative_path"),
                        rs.getString("item_name"),
                        rs.getString("mime_type"),
                        rs.getInt("is_directory") == 1,
                        rs.getInt("current_version"),
                        rs.getLong("file_size"),
                        rs.getString("file_hash"),
                        rs.getLong("last_update"),
                        false,
                        Collections.emptyList()
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn thông tin tệp tin", e);
        }
    }

    public Optional<FileMetadata> findSyncedItemByOwner(String ownerId, String itemId) {
        String sql = """
                SELECT c.*, v.file_size, v.file_hash
                FROM cloud_items c
                LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                WHERE c.id = ? AND c.owner_id = ? AND c.is_synced = 1 AND c.is_deleted = 0
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new FileMetadata(
                        rs.getString("id"),
                        rs.getString("parent_id"),
                        rs.getString("relative_path"),
                        rs.getString("item_name"),
                        rs.getString("mime_type"),
                        rs.getInt("is_directory") == 1,
                        rs.getInt("current_version"),
                        rs.getLong("file_size"),
                        rs.getString("file_hash"),
                        rs.getLong("last_update"),
                        false,
                        Collections.emptyList()));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn mục đồng bộ", e);
        }
    }

    public Optional<FileMetadata> findItemByOwnerAndRelativePath(String ownerId, String relativePath) {
        String sql = """
                SELECT c.*, v.file_size, v.file_hash
                FROM cloud_items c
                LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                WHERE c.owner_id = ? AND c.relative_path = ? AND c.is_deleted = 0
                LIMIT 1
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            ps.setString(2, PathUtils.normalizeRelativePath(relativePath));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new FileMetadata(
                        rs.getString("id"),
                        rs.getString("parent_id"),
                        rs.getString("relative_path"),
                        rs.getString("item_name"),
                        rs.getString("mime_type"),
                        rs.getInt("is_directory") == 1,
                        rs.getInt("current_version"),
                        rs.getLong("file_size"),
                        rs.getString("file_hash"),
                        rs.getLong("last_update"),
                        false,
                        Collections.emptyList()
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm tệp theo đường dẫn đồng bộ", e);
        }
    }

    public Optional<FileMetadata> findUniqueSyncedItemByDeviceAndHash(
            String ownerId,
            String deviceId,
            String fileHash
    ) {
        String relativePath = null;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT c.relative_path
                     FROM cloud_items c
                     JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                     WHERE c.owner_id = ? AND c.is_synced = 1 AND c.is_directory = 0 AND c.is_deleted = 0
                       AND v.modified_by_device = ? AND v.file_hash = ?
                     LIMIT 2
                     """)) {
            ps.setString(1, ownerId);
            ps.setString(2, deviceId);
            ps.setString(3, fileHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                relativePath = rs.getString("relative_path");
                if (rs.next()) return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm tệp đồng bộ theo thiết bị và nội dung", e);
        }
        return findItemByOwnerAndRelativePath(ownerId, relativePath);
    }

    public synchronized String ensureSyncedDirectory(String ownerId, String relativePath) {
        String normalized = PathUtils.normalizeRelativePath(relativePath);
        if ("/".equals(normalized)) {
            return null;
        }
        String[] segments = normalized.substring(1).split("/");
        String parentId = null;
        StringBuilder currentPath = new StringBuilder();
        for (String segment : segments) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                throw new NetworkNodeException("INVALID_PATH", "Đường dẫn đồng bộ không hợp lệ.");
            }
            currentPath.append('/').append(segment);
            String path = currentPath.toString();
            Optional<FileMetadata> existing = findItemByOwnerAndRelativePath(ownerId, path);
            if (existing.isPresent()) {
                if (!existing.get().directory()) {
                    throw new NetworkNodeException("INVALID_PATH", "Một thành phần trong đường dẫn đồng bộ không phải thư mục.");
                }
                parentId = existing.get().itemId();
                markDirectoryAsSynced(ownerId, parentId);
            } else {
                parentId = createDirectory(ownerId, parentId, segment).itemId();
                markDirectoryAsSynced(ownerId, parentId);
            }
        }
        return parentId;
    }

    public synchronized FileMetadata moveSyncedFile(
            String ownerId,
            String deviceId,
            String oldRelativePath,
            FileMetadata newMetadata
    ) {
        String oldPath = PathUtils.normalizeRelativePath(oldRelativePath);
        String newPath = PathUtils.normalizeRelativePath(newMetadata.relativePath());
        FileMetadata source = findItemByOwnerAndRelativePath(ownerId, oldPath)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp đồng bộ ở vị trí cũ."));
        if (source.directory() || !isCurrentVersionFromDevice(source.itemId(), deviceId)) {
            throw new NetworkNodeException("ACCESS_DENIED", "Tệp cũ không thuộc phiên đồng bộ của thiết bị này.");
        }
        if (source.fileHash() == null || !source.fileHash().equalsIgnoreCase(newMetadata.fileHash())) {
            throw new NetworkNodeException("INVALID_REQUEST", "Nội dung tệp đã thay đổi; không thể xác nhận đây là thao tác di chuyển.");
        }
        if (oldPath.equals(newPath)) {
            return source;
        }

        String parentPath = newPath.substring(0, newPath.lastIndexOf('/'));
        String newParentId = ensureSyncedDirectory(ownerId, parentPath);
        FileMetadata destination = findItemByOwnerAndRelativePath(ownerId, newPath).orElse(null);
        boolean duplicateAtDestination = destination != null
                && !destination.itemId().equals(source.itemId())
                && !destination.directory()
                && destination.fileHash() != null
                && destination.fileHash().equalsIgnoreCase(newMetadata.fileHash())
                && isCurrentVersionFromDevice(destination.itemId(), deviceId);
        if (destination != null && !destination.itemId().equals(source.itemId()) && !duplicateAtDestination) {
            throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục khác tại vị trí đích.");
        }
        if (duplicateAtDestination) {
            softDeleteItem(ownerId, source.itemId());
            return destination;
        }

        long now = System.currentTimeMillis();
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE cloud_items
                    SET parent_id = ?, relative_path = ?, item_name = ?, mime_type = ?, is_synced = 1, last_update = ?
                    WHERE id = ? AND owner_id = ? AND is_deleted = 0 AND is_directory = 0
                    """)) {
                ps.setString(1, blankToNull(newParentId));
                ps.setString(2, newPath);
                ps.setString(3, newMetadata.itemName());
                ps.setString(4, newMetadata.mimeType());
                ps.setLong(5, now);
                ps.setString(6, source.itemId());
                ps.setString(7, ownerId);
                if (ps.executeUpdate() != 1) {
                    throw new NetworkNodeException("FILE_NOT_FOUND", "Tệp đồng bộ đã thay đổi trong lúc di chuyển.");
                }
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi di chuyển tệp đồng bộ", e);
        }
        return findItemByOwner(ownerId, source.itemId())
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp sau khi di chuyển."));
    }

    public synchronized FileMetadata moveSyncedDirectory(
            String ownerId,
            String oldRelativePath,
            FileMetadata newMetadata
    ) {
        String oldPath = PathUtils.normalizeRelativePath(oldRelativePath);
        String newPath = PathUtils.normalizeRelativePath(newMetadata.relativePath());
        FileMetadata source = findItemByOwnerAndRelativePath(ownerId, oldPath)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy thư mục đồng bộ ở vị trí cũ."));
        if (!source.directory() || !isSyncedDirectory(ownerId, source.itemId())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Thư mục cũ không thuộc danh sách đồng bộ.");
        }
        if (oldPath.equals(newPath)) {
            return source;
        }
        if (newPath.startsWith(oldPath + "/")) {
            throw new NetworkNodeException("INVALID_PATH", "Không thể di chuyển thư mục vào chính thư mục con của nó.");
        }

        int separator = newPath.lastIndexOf('/');
        String parentPath = separator <= 0 ? "/" : newPath.substring(0, separator);
        String newParentId = ensureSyncedDirectory(ownerId, parentPath);
        FileMetadata destination = findItemByOwnerAndRelativePath(ownerId, newPath).orElse(null);
        if (destination != null && !destination.itemId().equals(source.itemId())) {
            throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục khác tại vị trí đích.");
        }
        if (siblingNameExists(ownerId, newParentId, newMetadata.itemName())) {
            throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục cùng tên trong thư mục đích.");
        }

        long now = System.currentTimeMillis();
        String oldPrefix = oldPath + "/";
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE cloud_items
                    SET relative_path = ? || substr(relative_path, ?), last_update = ?
                    WHERE owner_id = ? AND is_deleted = 0 AND substr(relative_path, 1, ?) = ?
                    """);
                 PreparedStatement root = conn.prepareStatement("""
                    UPDATE cloud_items
                    SET parent_id = ?, item_name = ?, relative_path = ?, is_synced = 1, last_update = ?
                    WHERE id = ? AND owner_id = ? AND is_directory = 1 AND is_deleted = 0
                    """)) {
                ps.setString(1, newPath);
                ps.setInt(2, oldPath.length() + 1);
                ps.setLong(3, now);
                ps.setString(4, ownerId);
                ps.setInt(5, oldPrefix.length());
                ps.setString(6, oldPrefix);
                ps.executeUpdate();

                root.setString(1, blankToNull(newParentId));
                root.setString(2, newMetadata.itemName());
                root.setString(3, newPath);
                root.setLong(4, now);
                root.setString(5, source.itemId());
                root.setString(6, ownerId);
                if (root.executeUpdate() != 1) {
                    throw new NetworkNodeException("FILE_NOT_FOUND", "Thư mục đồng bộ đã thay đổi trong lúc di chuyển.");
                }
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi di chuyển thư mục đồng bộ", e);
        }
        return findItemByOwner(ownerId, source.itemId())
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy thư mục sau khi di chuyển."));
    }

    private boolean isSyncedDirectory(String ownerId, String itemId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT 1 FROM cloud_items
                     WHERE id = ? AND owner_id = ? AND is_directory = 1 AND is_synced = 1 AND is_deleted = 0
                     """)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh thư mục đồng bộ", e);
        }
    }

    private boolean isCurrentVersionFromDevice(String itemId, String deviceId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT 1
                     FROM cloud_items c
                     JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                     WHERE c.id = ? AND c.is_synced = 1 AND v.modified_by_device = ?
                     """)) {
            ps.setString(1, itemId);
            ps.setString(2, deviceId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh thiết bị đồng bộ", e);
        }
    }

    private void markDirectoryAsSynced(String ownerId, String itemId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE cloud_items SET is_synced = 1 WHERE id = ? AND owner_id = ? AND is_directory = 1")) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi đánh dấu thư mục đồng bộ", e);
        }
    }

    public boolean ownsDirectory(String ownerId, String itemId) {
        if (itemId == null || itemId.isBlank()) return true;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM cloud_items WHERE id = ? AND owner_id = ? AND is_directory = 1 AND is_deleted = 0")) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh thư mục cha", e);
        }
    }

    public FileMetadata createDirectory(String ownerId, String parentId, String name) {
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String parentPath = "/";
                if (parentId != null && !parentId.isBlank()) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT relative_path FROM cloud_items WHERE id = ? AND owner_id = ? AND is_directory = 1 AND is_deleted = 0")) {
                        ps.setString(1, parentId);
                        ps.setString(2, ownerId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy thư mục cha.");
                            parentPath = rs.getString("relative_path");
                        }
                    }
                }
                ensureSiblingNameAvailable(conn, ownerId, parentId, name, null);
                String path = ("/".equals(parentPath) ? "" : parentPath) + "/" + name;
                String itemId = UUID.randomUUID().toString();
                long now = System.currentTimeMillis();
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO cloud_items
                        (id, owner_id, parent_id, relative_path, item_name, mime_type, is_directory, current_version, is_deleted, last_update)
                        VALUES (?, ?, ?, ?, ?, 'inode/directory', 1, 1, 0, ?)
                        """)) {
                    ps.setString(1, itemId);
                    ps.setString(2, ownerId);
                    ps.setString(3, blankToNull(parentId));
                    ps.setString(4, path);
                    ps.setString(5, name);
                    ps.setLong(6, now);
                    ps.executeUpdate();
                }
                conn.commit();
                return FileMetadata.forDirectory(itemId, blankToNull(parentId), path, name, now);
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tạo thư mục", e);
        }
    }

    public void renameItem(String ownerId, String itemId, String newName) {
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String oldPath;
                String parentId;
                boolean directory;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT relative_path, parent_id, is_directory FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 0")) {
                    ps.setString(1, itemId);
                    ps.setString(2, ownerId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin.");
                        oldPath = rs.getString("relative_path");
                        parentId = rs.getString("parent_id");
                        directory = rs.getInt("is_directory") == 1;
                    }
                }
                ensureSiblingNameAvailable(conn, ownerId, parentId, newName, itemId);
                String parentPath = "/";
                if (parentId != null) {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT relative_path FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 0")) {
                        ps.setString(1, parentId);
                        ps.setString(2, ownerId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) parentPath = rs.getString("relative_path");
                        }
                    }
                }
                String newPath = ("/".equals(parentPath) ? "" : parentPath) + "/" + newName;
                long now = System.currentTimeMillis();
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE cloud_items SET item_name = ?, relative_path = ?, last_update = ? WHERE id = ? AND owner_id = ?")) {
                    ps.setString(1, newName);
                    ps.setString(2, newPath);
                    ps.setLong(3, now);
                    ps.setString(4, itemId);
                    ps.setString(5, ownerId);
                    ps.executeUpdate();
                }
                if (directory) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE cloud_items SET relative_path = ? || substr(relative_path, ?), last_update = ?
                            WHERE owner_id = ? AND is_deleted = 0 AND substr(relative_path, 1, ?) = ?
                            """)) {
                        String oldPrefix = oldPath + "/";
                        ps.setString(1, newPath);
                        ps.setInt(2, oldPath.length() + 1);
                        ps.setLong(3, now);
                        ps.setString(4, ownerId);
                        ps.setInt(5, oldPrefix.length());
                        ps.setString(6, oldPrefix);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi đổi tên tệp tin", e);
        }
    }

    public void softDeleteItem(String ownerId, String itemId) {
        String treeQuery = """
                WITH RECURSIVE item_tree(id) AS (
                    SELECT id FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 0
                    UNION ALL
                    SELECT child.id FROM cloud_items child
                    JOIN item_tree parent ON child.parent_id = parent.id
                    WHERE child.owner_id = ? AND child.is_deleted = 0
                )
                """;
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        treeQuery + "UPDATE cloud_items SET is_deleted = 1, deleted_at = ?, last_update = ? WHERE id IN (SELECT id FROM item_tree)")) {
                    ps.setString(1, itemId);
                    ps.setString(2, ownerId);
                    ps.setString(3, ownerId);
                    ps.setLong(4, System.currentTimeMillis());
                    ps.setLong(5, System.currentTimeMillis());
                    updated = ps.executeUpdate();
                }
                if (updated == 0) throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin.");
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE users SET used_storage = (
                            SELECT COALESCE(SUM(v.file_size), 0)
                            FROM cloud_items c
                            JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                            WHERE c.owner_id = ? AND c.is_deleted = 0
                        ) WHERE id = ?
                        """)) {
                    ps.setString(1, ownerId);
                    ps.setString(2, ownerId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xóa mềm tệp tin", e);
        }
    }

    public boolean softDeleteSyncedItemByPath(String ownerId, String relativePath) {
        String itemId = null;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT id FROM cloud_items
                     WHERE owner_id = ? AND relative_path = ? AND is_synced = 1 AND is_deleted = 0
                     LIMIT 1
                     """)) {
            ps.setString(1, ownerId);
            ps.setString(2, PathUtils.normalizeRelativePath(relativePath));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) itemId = rs.getString("id");
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm mục đồng bộ cần xóa", e);
        }
        if (itemId == null) return false;
        softDeleteItem(ownerId, itemId);
        return true;
    }

    public void restoreTrashItem(String ownerId, String itemId) {
        FileMetadata root = findTrashItem(ownerId, itemId)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy mục trong thùng rác."));
        if (root.parentId() != null && findItemByOwner(ownerId, root.parentId()).isEmpty()) {
            throw new NetworkNodeException("INVALID_PATH", "Thư mục cha chưa được khôi phục.");
        }
        if (siblingNameExists(ownerId, root.parentId(), root.itemName())) {
            throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục cùng tên tại vị trí khôi phục.");
        }
        String treeQuery = """
                WITH RECURSIVE item_tree(id) AS (
                    SELECT id FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 1
                    UNION ALL
                    SELECT child.id FROM cloud_items child
                    JOIN item_tree parent ON child.parent_id = parent.id
                    WHERE child.owner_id = ? AND child.is_deleted = 1
                )
                """;
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                ensureTrashRestoreFitsQuota(conn, ownerId, itemId);
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        treeQuery + "UPDATE cloud_items SET is_deleted = 0, deleted_at = NULL, last_update = ? WHERE id IN (SELECT id FROM item_tree)")) {
                    ps.setString(1, itemId);
                    ps.setString(2, ownerId);
                    ps.setString(3, ownerId);
                    ps.setLong(4, System.currentTimeMillis());
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy mục trong thùng rác.");
                }
                updateUsedStorage(conn, ownerId);
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi khôi phục mục từ thùng rác", e);
        }
    }

    public List<ExpiredTrashItem> findExpiredTrashItems(long deletedBefore) {
        List<ExpiredTrashItem> items = new ArrayList<>();
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT c.owner_id, c.id FROM cloud_items c
                     WHERE c.is_deleted = 1
                       AND c.deleted_at <= ?
                       AND (c.parent_id IS NULL OR NOT EXISTS (
                           SELECT 1 FROM cloud_items p
                           WHERE p.id = c.parent_id AND p.is_deleted = 1
                       ))
                     """)) {
            ps.setLong(1, deletedBefore);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(new ExpiredTrashItem(rs.getString("owner_id"), rs.getString("id")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn mục hết hạn trong thùng rác", e);
        }
        return items;
    }

    public List<TrashStorageTarget> findTrashStorageTargets(String ownerId, String itemId) {
        List<TrashStorageTarget> targets = new ArrayList<>();
        String sql = """
                WITH RECURSIVE item_tree(id) AS (
                    SELECT id FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 1
                    UNION ALL
                    SELECT child.id FROM cloud_items child
                    JOIN item_tree parent ON child.parent_id = parent.id
                    WHERE child.owner_id = ? AND child.is_deleted = 1
                )
                SELECT DISTINCT c.id AS item_id,
                       n.node_id, n.node_name, n.lan_ip, n.public_endpoint, n.port,
                       n.total_capacity, n.free_space, n.status, n.role, n.last_heartbeat
                FROM item_tree tree
                JOIN cloud_items c ON c.id = tree.id
                JOIN file_versions v ON v.item_id = c.id
                JOIN storage_nodes n ON n.node_id = v.node_id
                WHERE c.is_directory = 0
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            ps.setString(3, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    NodeInfo node = new NodeInfo(
                            rs.getString("node_id"),
                            rs.getString("node_name"),
                            rs.getString("lan_ip"),
                            rs.getString("public_endpoint"),
                            rs.getInt("port"),
                            rs.getLong("total_capacity"),
                            rs.getLong("free_space"),
                            NodeInfo.NodeStatus.valueOf(rs.getString("status")),
                            NodeInfo.NodeRole.valueOf(rs.getString("role")),
                            rs.getLong("last_heartbeat"));
                    targets.add(new TrashStorageTarget(rs.getString("item_id"), node));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn vị trí dữ liệu trong thùng rác", e);
        }
        return targets;
    }

    public void permanentlyDeleteTrashItem(String ownerId, String itemId) {
        String treeQuery = """
                WITH RECURSIVE item_tree(id) AS (
                    SELECT id FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 1
                    UNION ALL
                    SELECT child.id FROM cloud_items child
                    JOIN item_tree parent ON child.parent_id = parent.id
                    WHERE child.owner_id = ? AND child.is_deleted = 1
                )
                """;
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        treeQuery + "UPDATE cloud_items SET is_deleted = 2, deleted_at = ?, last_update = ? WHERE id IN (SELECT id FROM item_tree)")) {
                    ps.setString(1, itemId);
                    ps.setString(2, ownerId);
                    ps.setString(3, ownerId);
                    ps.setLong(4, System.currentTimeMillis());
                    ps.setLong(5, System.currentTimeMillis());
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy mục trong thùng rác.");
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        DELETE FROM file_versions
                        WHERE item_id IN (
                            SELECT id FROM cloud_items WHERE owner_id = ? AND is_deleted = 2
                        )
                        """)) {
                    ps.setString(1, ownerId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        DELETE FROM share_links
                        WHERE item_id IN (
                            SELECT id FROM cloud_items WHERE owner_id = ? AND is_deleted = 2
                        )
                        """)) {
                    ps.setString(1, ownerId);
                    ps.executeUpdate();
                }
                updateUsedStorage(conn, ownerId);
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xóa vĩnh viễn mục khỏi thùng rác", e);
        }
    }

    private Optional<FileMetadata> findTrashItem(String ownerId, String itemId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT c.*, v.file_size, v.file_hash
                     FROM cloud_items c
                     LEFT JOIN file_versions v
                       ON c.id = v.item_id AND c.current_version = v.version_number
                     WHERE c.id = ? AND c.owner_id = ? AND c.is_deleted = 1
                     """)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new FileMetadata(
                        rs.getString("id"),
                        rs.getString("parent_id"),
                        rs.getString("relative_path"),
                        rs.getString("item_name"),
                        rs.getString("mime_type"),
                        rs.getInt("is_directory") == 1,
                        rs.getInt("current_version"),
                        rs.getLong("file_size"),
                        rs.getString("file_hash"),
                        rs.getLong("last_update"),
                        true,
                        Collections.emptyList()));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm mục trong thùng rác", e);
        }
    }

    private void updateUsedStorage(Connection conn, String ownerId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE users SET used_storage = (
                    SELECT COALESCE(SUM(v.file_size), 0)
                    FROM cloud_items c
                    JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                    WHERE c.owner_id = ? AND c.is_deleted = 0
                ) WHERE id = ?
                """)) {
            ps.setString(1, ownerId);
            ps.setString(2, ownerId);
            ps.executeUpdate();
        }
    }

    private void ensureTrashRestoreFitsQuota(Connection conn, String ownerId, String itemId) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = conn.prepareStatement("""
                WITH RECURSIVE item_tree(id) AS (
                    SELECT id FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 1
                    UNION ALL
                    SELECT child.id FROM cloud_items child
                    JOIN item_tree parent ON child.parent_id = parent.id
                    WHERE child.owner_id = ? AND child.is_deleted = 1
                )
                SELECT u.storage_quota, u.used_storage,
                       COALESCE((SELECT SUM(r.bytes) FROM storage_reservations r
                                 WHERE r.user_id = u.id AND r.expires_at > ?), 0) AS reserved_bytes,
                       COALESCE((SELECT SUM(v.file_size)
                                 FROM item_tree tree
                                 JOIN cloud_items c ON c.id = tree.id
                                 JOIN file_versions v
                                   ON v.item_id = c.id AND v.version_number = c.current_version), 0)
                           AS restore_bytes
                FROM users u WHERE u.id = ?
                """)) {
            ps.setString(1, itemId);
            ps.setString(2, ownerId);
            ps.setString(3, ownerId);
            ps.setLong(4, now);
            ps.setString(5, ownerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NetworkNodeException("USER_NOT_FOUND", "Không tìm thấy tài khoản.");
                }
                long quota = rs.getLong("storage_quota");
                long used = rs.getLong("used_storage");
                long reserved = rs.getLong("reserved_bytes");
                long restoring = rs.getLong("restore_bytes");
                if (used > quota || reserved > quota - used || restoring > quota - used - reserved) {
                    throw new NetworkNodeException("QUOTA_EXCEEDED",
                            "Không đủ dung lượng để khôi phục mục từ thùng rác.");
                }
            }
        }
    }

    public boolean siblingNameExists(String ownerId, String parentId, String name) {
        try (Connection conn = dbManager.getConnection()) {
            return siblingNameExists(conn, ownerId, parentId, name, null);
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi kiểm tra tên tệp tin", e);
        }
    }

    public String reserveStorage(String ownerId, long bytes) {
        if (bytes < 0) {
            throw new NetworkNodeException("INVALID_REQUEST", "Kích thước tệp không hợp lệ.");
        }
        String reservationId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     INSERT INTO storage_reservations (reservation_id, user_id, bytes, expires_at)
                     SELECT ?, u.id, ?, ?
                     FROM users u
                     WHERE u.id = ?
                       AND u.used_storage
                           + COALESCE((SELECT SUM(r.bytes) FROM storage_reservations r
                                       WHERE r.user_id = u.id AND r.expires_at > ?), 0)
                           + ? <= u.storage_quota
                     """)) {
            ps.setString(1, reservationId);
            ps.setLong(2, bytes);
            ps.setLong(3, now + 24 * 60 * 60 * 1000L);
            ps.setString(4, ownerId);
            ps.setLong(5, now);
            ps.setLong(6, bytes);
            if (ps.executeUpdate() == 0) {
                throw new NetworkNodeException("QUOTA_EXCEEDED", "Tệp vượt quá dung lượng còn lại của tài khoản.");
            }
            return reservationId;
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi giữ trước dung lượng tải lên", e);
        }
    }

    public void releaseStorageReservation(String reservationId) {
        if (reservationId == null) return;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM storage_reservations WHERE reservation_id = ?")) {
            ps.setString(1, reservationId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi giải phóng dung lượng tải lên đã giữ trước", e);
        }
    }

    private void ensureSiblingNameAvailable(
            Connection conn,
            String ownerId,
            String parentId,
            String name,
            String exceptItemId
    ) throws SQLException {
        if (siblingNameExists(conn, ownerId, parentId, name, exceptItemId)) {
            throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục cùng tên trong thư mục.");
        }
    }

    private boolean siblingNameExists(
            Connection conn,
            String ownerId,
            String parentId,
            String name,
            String exceptItemId
    ) throws SQLException {
        String sql = (parentId == null || parentId.isBlank())
                ? "SELECT 1 FROM cloud_items WHERE owner_id = ? AND parent_id IS NULL AND item_name = ? AND is_deleted = 0 AND (? IS NULL OR id <> ?) LIMIT 1"
                : "SELECT 1 FROM cloud_items WHERE owner_id = ? AND parent_id = ? AND item_name = ? AND is_deleted = 0 AND (? IS NULL OR id <> ?) LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            int nameIndex;
            if (parentId == null || parentId.isBlank()) {
                nameIndex = 2;
            } else {
                ps.setString(2, parentId);
                nameIndex = 3;
            }
            ps.setString(nameIndex, name);
            ps.setString(nameIndex + 1, exceptItemId);
            ps.setString(nameIndex + 2, exceptItemId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public void recordSyncedFileVersion(String ownerId, FileMetadata meta, String targetNodeId, String deviceId) {
        String upsertItemSql = """
                INSERT INTO cloud_items (id, owner_id, parent_id, relative_path, item_name, mime_type, is_directory, current_version, is_deleted, last_update, is_synced)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    relative_path = excluded.relative_path,
                    item_name = excluded.item_name,
                    mime_type = excluded.mime_type,
                    current_version = excluded.current_version,
                    is_deleted = 0,
                    is_synced = excluded.is_synced,
                    last_update = excluded.last_update;
                """;

        String insertVersionSql = """
                INSERT INTO file_versions (version_id, item_id, version_number, node_id, physical_path, file_size, file_hash, modified_by_device, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;

        String updateQuotaSql = """
                UPDATE users SET used_storage = (
                    SELECT COALESCE(SUM(v.file_size), 0)
                    FROM cloud_items c
                    JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number
                    WHERE c.owner_id = ? AND c.is_deleted = 0
                ) WHERE id = ?
                """;

        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement psItem = conn.prepareStatement(upsertItemSql);
                 PreparedStatement psVer = conn.prepareStatement(insertVersionSql);
                 PreparedStatement psQuota = conn.prepareStatement(updateQuotaSql);
                 PreparedStatement psSyncChange = conn.prepareStatement(
                         "UPDATE cloud_items SET last_update = ? WHERE id = ?")) {

                long now = System.currentTimeMillis();
                String physicalPath = "/" + meta.itemId() + "/v" + meta.versionNumber() + ".dat";

                psItem.setString(1, meta.itemId());
                psItem.setString(2, ownerId);
                psItem.setString(3, meta.parentId());
                psItem.setString(4, meta.relativePath());
                psItem.setString(5, meta.itemName());
                psItem.setString(6, meta.mimeType());
                psItem.setInt(7, meta.directory() ? 1 : 0);
                psItem.setInt(8, meta.versionNumber());
                psItem.setLong(9, now);
                psItem.setInt(10, "web".equals(deviceId) ? 0 : 1);
                psItem.executeUpdate();

                if (!meta.directory()) {
                    psVer.setString(1, UUID.randomUUID().toString());
                    psVer.setString(2, meta.itemId());
                    psVer.setInt(3, meta.versionNumber());
                    psVer.setString(4, targetNodeId);
                    psVer.setString(5, physicalPath);
                    psVer.setLong(6, meta.fileSize());
                    psVer.setString(7, meta.fileHash() != null ? meta.fileHash() : "");
                    psVer.setString(8, deviceId);
                    psVer.setLong(9, now);
                    psVer.executeUpdate();
                    psSyncChange.setLong(1, now);
                    psSyncChange.setString(2, meta.itemId());
                    psSyncChange.executeUpdate();
                }

                psQuota.setString(1, ownerId);
                psQuota.setString(2, ownerId);
                psQuota.executeUpdate();

                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi lưu metadata phiên bản tệp tin", e);
        }
    }
}
