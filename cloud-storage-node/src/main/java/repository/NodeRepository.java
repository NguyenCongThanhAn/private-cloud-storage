package repository;


import model.NodeInfo;
import protocol.CloudConstants;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class NodeRepository {

    private final DatabaseManager dbManager;

    public NodeRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    /**
     * Thêm mới hoặc cập nhật thông tin Node khi nhận Handshake / Heartbeat
     */
    public void upsertNode(NodeInfo node) {
        String sql = """
                INSERT INTO storage_nodes (node_id, node_name, lan_ip, public_endpoint, port, total_capacity, free_space, status, role, last_heartbeat)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(node_id) DO UPDATE SET
                    node_name = excluded.node_name,
                    lan_ip = excluded.lan_ip,
                    public_endpoint = excluded.public_endpoint,
                    port = excluded.port,
                    total_capacity = excluded.total_capacity,
                    free_space = excluded.free_space,
                    status = excluded.status,
                    role = excluded.role,
                    last_heartbeat = excluded.last_heartbeat;
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, node.nodeId());
            ps.setString(2, node.nodeName());
            ps.setString(3, node.lanIpAddress());
            ps.setString(4, node.publicEndpoint());
            ps.setInt(5, node.port());
            ps.setLong(6, node.totalCapacity());
            ps.setLong(7, node.freeSpace());
            ps.setString(8, node.status().name());
            ps.setString(9, node.role().name());
            ps.setLong(10, node.lastHeartbeat());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi cập nhật thông tin Storage Node", e);
        }
    }

    /**
     * Chọn Node đang ONLINE và có nhiều dung lượng trống nhất để lưu trữ file mới
     */
    public Optional<NodeInfo> findBestAvailableNode(long requiredBytes) {
        long activeThreshold = System.currentTimeMillis() - CloudConstants.NODE_OFFLINE_TIMEOUT_MS;
        String sql = """
                SELECT * FROM storage_nodes
                WHERE status = 'ONLINE' AND last_heartbeat >= ? AND free_space >= ?
                ORDER BY free_space DESC
                LIMIT 1
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, activeThreshold);
            ps.setLong(2, requiredBytes);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm kiếm Storage Node khả dụng", e);
        }
        return Optional.empty();
    }

    public Optional<NodeInfo> findNodeById(String nodeId) {
        String sql = "SELECT * FROM storage_nodes WHERE node_id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, nodeId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm Storage Node theo ID", e);
        }
    }

    public List<NodeInfo> findAllNodes() {
        List<NodeInfo> list = new ArrayList<>();
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM storage_nodes ORDER BY role, node_name");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapRow(rs));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi lấy danh sách Storage Node", e);
        }
        return list;
    }

    public List<NodeInfo> findStaleOnlineNodes(long heartbeatCutoff) {
        List<NodeInfo> list = new ArrayList<>();
        String sql = "SELECT * FROM storage_nodes WHERE status = 'ONLINE' AND last_heartbeat < ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, heartbeatCutoff);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapRow(rs));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm Storage Node mất heartbeat", e);
        }
        return list;
    }

    private NodeInfo mapRow(ResultSet rs) throws SQLException {
        long lastHb = rs.getLong("last_heartbeat");
        NodeInfo.NodeStatus dbStatus = NodeInfo.NodeStatus.valueOf(rs.getString("status"));
        // Tự động đánh dấu OFFLINE nếu quá 45 giây không nhận được Heartbeat
        if (dbStatus == NodeInfo.NodeStatus.ONLINE
                && (System.currentTimeMillis() - lastHb) > CloudConstants.NODE_OFFLINE_TIMEOUT_MS) {
            dbStatus = NodeInfo.NodeStatus.OFFLINE;
        }

        return new NodeInfo(
                rs.getString("node_id"),
                rs.getString("node_name"),
                rs.getString("lan_ip"),
                rs.getString("public_endpoint"),
                rs.getInt("port"),
                rs.getLong("total_capacity"),
                rs.getLong("free_space"),
                dbStatus,
                NodeInfo.NodeRole.valueOf(rs.getString("role")),
                lastHb
        );
    }
}
