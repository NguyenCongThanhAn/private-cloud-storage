package repository;

import crypto.HashUtils;
import crypto.TotpUtils;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.UserProfileResponse;
import dto.auth.TwoFactorSetupResponse;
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

    public record AdminUserProfile(UserProfileResponse profile, boolean enabled) {}

    private final DatabaseManager dbManager;

    public UserRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public boolean verifyAdminCredentials(String username, String rawPassword) {
        String sql = "SELECT password_hash, password_salt, role, is_enabled FROM users WHERE username = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String dbHash = rs.getString("password_hash");
                    String salt = rs.getString("password_salt");
                    String role = rs.getString("role");

                    String inputHash = HashUtils.sha256(rawPassword + salt);
                    return UserRole.ADMIN.name().equals(role)
                            && rs.getInt("is_enabled") == 1
                            && dbHash.equals(inputHash);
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
                if (rs.getInt("is_enabled") != 1) {
                    throw new NetworkNodeException("UNAUTHORIZED", "Tài khoản đã bị vô hiệu hóa.");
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

                if (twoFactorEnabled) {
                    if (req.twoFactorCode() == null || req.twoFactorCode().isBlank()) {
                        return new AuthResponse(null, null, true, profile);
                    }
                    if (!TotpUtils.verifyCode(rs.getString("two_factor_secret"), req.twoFactorCode(), System.currentTimeMillis())) {
                        throw new NetworkNodeException("INVALID_2FA_CODE", "Mã xác thực 2 bước không chính xác.");
                    }
                }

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

    public UserProfileResponse findByAccessToken(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return null;
        }
        String sql = """
                SELECT u.* FROM users u
                JOIN user_devices d ON d.user_id = u.id
                WHERE d.access_token = ? AND u.is_enabled = 1
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, accessToken);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                UserProfileResponse profile = mapUserProfile(rs);
                try (PreparedStatement touch = conn.prepareStatement(
                        "UPDATE user_devices SET last_active = ? WHERE access_token = ?")) {
                    touch.setLong(1, System.currentTimeMillis());
                    touch.setString(2, accessToken);
                    touch.executeUpdate();
                }
                return profile;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh token truy cập", e);
        }
    }

    public boolean isUserEnabled(String userId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT is_enabled FROM users WHERE id = ?")) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt("is_enabled") == 1;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi kiểm tra trạng thái người dùng", e);
        }
    }

    public boolean ownsItem(String userId, String itemId) {
        String sql = "SELECT 1 FROM cloud_items WHERE id = ? AND owner_id = ? AND is_deleted = 0";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, itemId);
            ps.setString(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xác minh quyền sở hữu tệp", e);
        }
    }

    public boolean itemExists(String itemId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM cloud_items WHERE id = ? AND is_deleted = 0")) {
            ps.setString(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi kiểm tra tệp", e);
        }
    }

    public TwoFactorSetupResponse startTwoFactorSetup(String userId) {
        String secret = TotpUtils.generateSecret();
        String sql = "UPDATE users SET two_factor_secret = ? WHERE id = ? AND two_factor_enabled = 0";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, secret);
            ps.setString(2, userId);
            if (ps.executeUpdate() == 0) {
                throw new NetworkNodeException("ACCESS_DENIED", "Không tìm thấy tài khoản hoặc 2FA đã được bật.");
            }
            String username = findUsername(conn, userId);
            String label = java.net.URLEncoder.encode("Private Cloud:" + username, java.nio.charset.StandardCharsets.UTF_8);
            String issuer = java.net.URLEncoder.encode("Private Cloud", java.nio.charset.StandardCharsets.UTF_8);
            return new TwoFactorSetupResponse(secret,
                    "otpauth://totp/" + label + "?secret=" + secret + "&issuer=" + issuer + "&digits=6&period=30");
        } catch (SQLException e) {
            throw new RuntimeException("Không thể khởi tạo cấu hình 2FA", e);
        }
    }

    public void confirmTwoFactorSetup(String userId, String code) {
        String secret = getTwoFactorSecret(userId);
        if (secret == null || !TotpUtils.verifyCode(secret, code, System.currentTimeMillis())) {
            throw new NetworkNodeException("INVALID_2FA_CODE", "Mã OTP không hợp lệ; 2FA chưa được bật.");
        }
        updateTwoFactorEnabled(userId, true);
    }

    public void disableTwoFactor(String userId, String code) {
        String secret = getTwoFactorSecret(userId);
        if (secret == null || !TotpUtils.verifyCode(secret, code, System.currentTimeMillis())) {
            throw new NetworkNodeException("INVALID_2FA_CODE", "Mã OTP không hợp lệ; 2FA chưa được tắt.");
        }
        updateTwoFactorEnabled(userId, false);
    }

    private String getTwoFactorSecret(String userId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT two_factor_secret FROM users WHERE id = ?")) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Không thể đọc cấu hình 2FA", e);
        }
    }

    private void updateTwoFactorEnabled(String userId, boolean enabled) {
        String sql = enabled
                ? "UPDATE users SET two_factor_enabled = 1 WHERE id = ?"
                : "UPDATE users SET two_factor_enabled = 0, two_factor_secret = NULL WHERE id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Không thể cập nhật cấu hình 2FA", e);
        }
    }

    private String findUsername(Connection conn, String userId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT username FROM users WHERE id = ?")) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new NetworkNodeException("USER_NOT_FOUND", "Không tìm thấy tài khoản.");
                }
                return rs.getString(1);
            }
        }
    }

    private UserProfileResponse mapUserProfile(ResultSet rs) throws SQLException {
        return new UserProfileResponse(
                rs.getString("id"),
                rs.getString("username"),
                rs.getString("email"),
                UserRole.valueOf(rs.getString("role")),
                AccountTier.valueOf(rs.getString("account_tier")),
                rs.getLong("storage_quota"),
                rs.getLong("used_storage"),
                rs.getInt("two_factor_enabled") == 1
        );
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

    public List<AdminUserProfile> findAllUsersForAdmin() {
        List<AdminUserProfile> list = new ArrayList<>();
        String sql = "SELECT * FROM users ORDER BY created_at ASC";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UserProfileResponse profile = new UserProfileResponse(
                        rs.getString("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        UserRole.valueOf(rs.getString("role")),
                        AccountTier.valueOf(rs.getString("account_tier")),
                        rs.getLong("storage_quota"),
                        rs.getLong("used_storage"),
                        rs.getInt("two_factor_enabled") == 1
                );
                list.add(new AdminUserProfile(profile, rs.getInt("is_enabled") == 1));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tải danh sách người dùng quản trị", e);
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

    public void setUserEnabled(String userId, boolean enabled) {
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String role;
                try (PreparedStatement find = conn.prepareStatement(
                        "SELECT role FROM users WHERE id = ?")) {
                    find.setString(1, userId);
                    try (ResultSet rs = find.executeQuery()) {
                        if (!rs.next()) {
                            throw new NetworkNodeException("USER_NOT_FOUND", "Không tìm thấy tài khoản.");
                        }
                        role = rs.getString("role");
                    }
                }
                if (!enabled && UserRole.ADMIN.name().equals(role)) {
                    try (PreparedStatement count = conn.prepareStatement(
                            "SELECT COUNT(*) FROM users WHERE role = 'ADMIN' AND is_enabled = 1");
                         ResultSet rs = count.executeQuery()) {
                        if (rs.next() && rs.getInt(1) <= 1) {
                            throw new NetworkNodeException(
                                    "INVALID_REQUEST", "Không thể vô hiệu hóa quản trị viên cuối cùng đang hoạt động.");
                        }
                    }
                }
                try (PreparedStatement update = conn.prepareStatement(
                        "UPDATE users SET is_enabled = ? WHERE id = ?")) {
                    update.setInt(1, enabled ? 1 : 0);
                    update.setString(2, userId);
                    if (update.executeUpdate() != 1) {
                        throw new NetworkNodeException("USER_NOT_FOUND", "Không tìm thấy tài khoản.");
                    }
                }
                if (!enabled) {
                    try (PreparedStatement revoke = conn.prepareStatement(
                            "DELETE FROM user_devices WHERE user_id = ?")) {
                        revoke.setString(1, userId);
                    }
                }
                conn.commit();
            } catch (RuntimeException | SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi cập nhật trạng thái người dùng", e);
        }
    }
}
