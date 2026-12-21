package repository;

import model.FileMetadata;
import model.NodeInfo;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class CloudItemRepository {

    public record StoredFileLocation(
            FileMetadata metadata,
            NodeInfo storageNode,
            String physicalPath
    ) {}

    private final DatabaseManager dbManager;

    public CloudItemRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public List<FileMetadata> findItemsByOwner(String ownerId, String parentId) {
        String sql = (parentId == null)
                ? "SELECT c.*, v.file_size, v.file_hash FROM cloud_items c LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number WHERE c.owner_id = ? AND c.parent_id IS NULL AND c.is_deleted = 0 ORDER BY c.is_directory DESC, c.item_name ASC"
                : "SELECT c.*, v.file_size, v.file_hash FROM cloud_items c LEFT JOIN file_versions v ON c.id = v.item_id AND c.current_version = v.version_number WHERE c.owner_id = ? AND c.parent_id = ? AND c.is_deleted = 0 ORDER BY c.is_directory DESC, c.item_name ASC";

        List<FileMetadata> list = new ArrayList<>();
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerId);
            if (parentId != null) {
                ps.setString(2, parentId);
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

    public void recordSyncedFileVersion(String ownerId, FileMetadata meta, String targetNodeId, String deviceId) {
        String upsertItemSql = """
                INSERT INTO cloud_items (id, owner_id, parent_id, relative_path, item_name, mime_type, is_directory, current_version, is_deleted, last_update)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
                ON CONFLICT(id) DO UPDATE SET
                    relative_path = excluded.relative_path,
                    item_name = excluded.item_name,
                    mime_type = excluded.mime_type,
                    current_version = excluded.current_version,
                    is_deleted = 0,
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
                 PreparedStatement psQuota = conn.prepareStatement(updateQuotaSql)) {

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
