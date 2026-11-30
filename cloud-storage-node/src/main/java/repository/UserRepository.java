package repository;

import crypto.HashUtils;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.UserProfileResponse;
import exception.NetworkNodeException;
import model.AccountTier;
import model.UserRole;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class UserRepository {

    private final DatabaseManager dbManager;

    public UserRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public boolean verifyAdminCredentials(String username, String rawPassword) {
        String sql = "SELECT password_hash, password_salt, role FROM users WHERE username = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String dbHash = rs.getString("password_hash");
                    String salt = rs.getString("password_salt");
                    String role = rs.getString("role");

                    String inputHash = HashUtils.sha256(rawPassword + salt);
                    return UserRole.ADMIN.name().equals(role) && dbHash.equals(inputHash);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác thực tài khoản quản trị", e);
        }
        return false;
    }

    /**
     * Xác thực Client Agent và cấp Token gắn chặt với deviceId
     */
    public AuthResponse authenticateAgent(LoginRequest req, String remoteIp) {
        if (req.username() == null || req.password() == null || req.deviceId() == null || req.deviceId().isBlank()) {
            throw new NetworkNodeException("INVALID_REQUEST", "Thiếu thông tin đăng nhập hoặc định danh thiết bị (deviceId).");
        }

        String sql = "SELECT * FROM users WHERE username = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, req.username().trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NetworkNodeException("UNAUTHORIZED", "Tài khoản không tồn tại.");
                }

                String dbHash = rs.getString("password_hash");
                String salt = rs.getString("password_salt");
                String inputHash = HashUtils.sha256(req.password() + salt);

                if (!dbHash.equals(inputHash)) {
                    throw new NetworkNodeException("UNAUTHORIZED", "Sai mật khẩu đăng nhập.");
                }

                String userId = rs.getString("id");
                boolean twoFactorEnabled = rs.getInt("two_factor_enabled") == 1;

                UserProfileResponse profile = new UserProfileResponse(
                        userId,
                        rs.getString("username"),
                        rs.getString("email"),
                        UserRole.valueOf(rs.getString("role")),
                        AccountTier.valueOf(rs.getString("account_tier")),
                        rs.getLong("storage_quota"),
                        rs.getLong("used_storage"),
                        twoFactorEnabled
                );

                // Sinh token gắn với userId + deviceId
                String accessToken = HashUtils.sha256(userId + ":" + req.deviceId() + ":" + UUID.randomUUID());
                String refreshToken = HashUtils.sha256("REF:" + req.deviceId() + ":" + UUID.randomUUID());

                upsertDeviceSession(conn, req.deviceId(), userId, req.deviceName(), accessToken, refreshToken, remoteIp);

                return new AuthResponse(accessToken, refreshToken, false, profile);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi truy vấn xác thực Agent", e);
        }
    }

    private void upsertDeviceSession(Connection conn, String deviceId, String userId, String deviceName,
                                     String accessToken, String refreshToken, String remoteIp) throws SQLException {
        String upsertSql = """
                INSERT INTO user_devices (device_id, user_id, device_name, access_token, refresh_token, last_ip, last_active)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(device_id, user_id) DO UPDATE SET
                    device_name = excluded.device_name,
                    access_token = excluded.access_token,
                    refresh_token = excluded.refresh_token,
                    last_ip = excluded.last_ip,
                    last_active = excluded.last_active;
                """;
        try (PreparedStatement ps = conn.prepareStatement(upsertSql)) {
            ps.setString(1, deviceId);
            ps.setString(2, userId);
            ps.setString(3, deviceName != null ? deviceName : "Unknown-PC");
            ps.setString(4, accessToken);
            ps.setString(5, refreshToken);
            ps.setString(6, remoteIp);
            ps.setLong(7, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    // --- API QUẢN TRỊ USER CHO SWING UI (UserPermissionDialog) ---

    public List<UserProfileResponse> findAllUsers() {
        List<UserProfileResponse> list = new ArrayList<>();
        String sql = "SELECT * FROM users ORDER BY created_at ASC";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(new UserProfileResponse(
                        rs.getString("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        UserRole.valueOf(rs.getString("role")),
                        AccountTier.valueOf(rs.getString("account_tier")),
                        rs.getLong("storage_quota"),
                        rs.getLong("used_storage"),
                        rs.getInt("two_factor_enabled") == 1
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tải danh sách người dùng", e);
        }
        return list;
    }

    public UserProfileResponse createUser(String username, String email, String rawPassword,
                                          UserRole role, AccountTier tier, long customQuotaBytes) {
        String id = UUID.randomUUID().toString();
        String salt = HashUtils.generateSalt(16);
        String passHash = HashUtils.sha256(rawPassword + salt);
        long quota = (customQuotaBytes > 0) ? customQuotaBytes : tier.getDefaultQuotaBytes();

        String sql = """
                INSERT INTO users (id, username, email, password_hash, password_salt, role, account_tier, storage_quota, used_storage, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, username.trim());
            ps.setString(3, email.trim());
            ps.setString(4, passHash);
            ps.setString(5, salt);
            ps.setString(6, role.name());
            ps.setString(7, tier.name());
            ps.setLong(8, quota);
            ps.setLong(9, System.currentTimeMillis());
            ps.executeUpdate();

            return new UserProfileResponse(id, username.trim(), email.trim(), role, tier, quota, 0L, false);
        } catch (SQLException e) {
            throw new RuntimeException("Không thể tạo người dùng mới (có thể trùng username/email): " + e.getMessage(), e);
        }
    }

    public void updateUserQuotaAndRole(String userId, UserRole newRole, AccountTier newTier, long newQuotaBytes) {
        String sql = "UPDATE users SET role = ?, account_tier = ?, storage_quota = ? WHERE id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newRole.name());
            ps.setString(2, newTier.name());
            ps.setLong(3, newQuotaBytes);
            ps.setString(4, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi cập nhật phân quyền/dung lượng người dùng", e);
        }
    }

    public void resetUserPassword(String userId, String newRawPassword) {
        String salt = HashUtils.generateSalt(16);
        String passHash = HashUtils.sha256(newRawPassword + salt);
        String sql = "UPDATE users SET password_hash = ?, password_salt = ? WHERE id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, passHash);
            ps.setString(2, salt);
            ps.setString(3, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi đặt lại mật khẩu", e);
        }
    }

    public void deleteUser(String userId) {
        String sql = "DELETE FROM users WHERE id = ? AND username != 'admin'";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xóa người dùng", e);
        }
    }
}
