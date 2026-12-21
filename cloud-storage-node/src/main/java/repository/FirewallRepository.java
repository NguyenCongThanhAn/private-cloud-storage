package repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class FirewallRepository {

    public record FirewallRule(String ruleId, String ipAddress, String reason, long createdAt) {}

    private final DatabaseManager dbManager;

    public FirewallRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public boolean isBlocked(String ipAddress) {
        String sql = "SELECT 1 FROM firewall_rules WHERE ip_address = ? AND rule_type = 'BLOCK' LIMIT 1";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ipAddress);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi kiểm tra firewall rule", e);
        }
    }

    public void blockIp(String ipAddress, String reason) {
        String sql = """
                INSERT INTO firewall_rules (rule_id, ip_address, rule_type, reason, created_at)
                VALUES (?, ?, 'BLOCK', ?, ?)
                ON CONFLICT(ip_address) DO UPDATE SET
                    rule_type = 'BLOCK',
                    reason = excluded.reason;
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, ipAddress);
            ps.setString(3, reason);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi lưu firewall rule", e);
        }
    }

    public void unblockIp(String ipAddress) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM firewall_rules WHERE ip_address = ? AND rule_type = 'BLOCK'")) {
            ps.setString(1, ipAddress);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xóa firewall rule", e);
        }
    }

    public List<FirewallRule> findBlockedIps() {
        List<FirewallRule> rules = new ArrayList<>();
        String sql = "SELECT rule_id, ip_address, reason, created_at FROM firewall_rules WHERE rule_type = 'BLOCK' ORDER BY created_at DESC";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rules.add(new FirewallRule(
                        rs.getString("rule_id"),
                        rs.getString("ip_address"),
                        rs.getString("reason"),
                        rs.getLong("created_at")
                ));
            }
            return rules;
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tải firewall rules", e);
        }
    }
}
