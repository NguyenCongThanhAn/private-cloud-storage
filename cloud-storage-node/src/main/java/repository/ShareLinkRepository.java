package repository;

import crypto.SharePasswordHasher;
import crypto.HashUtils;
import model.SharePermission;
import protocol.CloudConstants;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class ShareLinkRepository {

    private static final int MAX_PASSWORD_ATTEMPTS = 5;
    private static final long PASSWORD_ATTEMPT_WINDOW_MS = 15 * 60 * 1000L;
    private static final long PASSWORD_LOCK_MS = 15 * 60 * 1000L;

    public record ShareLinkEntity(
            String linkId,
            String createdBy,
            String itemId,
            String shareToken,
            String passwordHash,
            SharePermission permission,
            Long expiresAt,
            long createdAt
    ) {
        public boolean isExpired() {
            return expiresAt != null && System.currentTimeMillis() > expiresAt;
        }
        public boolean isPasswordProtected() {
            return passwordHash != null && !passwordHash.isBlank();
        }
    }

    private final DatabaseManager dbManager;

    public ShareLinkRepository(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public ShareLinkEntity createShareLink(String userId, String itemId, String rawPassword, SharePermission permission, Long expiresAt) {
        String linkId = UUID.randomUUID().toString();
        String token = HashUtils.generateShareToken(CloudConstants.SHARE_TOKEN_LENGTH);
        String passHash = (rawPassword != null && !rawPassword.isBlank())
                ? SharePasswordHasher.hash(rawPassword) : null;
        long createdAt = System.currentTimeMillis();

        String sql = """
                INSERT INTO share_links (link_id, created_by, item_id, share_token, password_hash, permission, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, linkId);
            ps.setString(2, userId);
            ps.setString(3, itemId);
            ps.setString(4, token);
            ps.setString(5, passHash);
            ps.setString(6, permission.name());
            if (expiresAt != null) ps.setLong(7, expiresAt); else ps.setNull(7, java.sql.Types.INTEGER);
            ps.setLong(8, createdAt);
            ps.executeUpdate();

            return new ShareLinkEntity(linkId, userId, itemId, token, passHash, permission, expiresAt, createdAt);
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tạo liên kết chia sẻ", e);
        }
    }

    public Optional<ShareLinkEntity> findByToken(String shareToken) {
        String sql = "SELECT * FROM share_links WHERE share_token = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, shareToken);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    long exp = rs.getLong("expires_at");
                    Long expiresAt = rs.wasNull() ? null : exp;
                    return Optional.of(new ShareLinkEntity(
                            rs.getString("link_id"),
                            rs.getString("created_by"),
                            rs.getString("item_id"),
                            rs.getString("share_token"),
                            rs.getString("password_hash"),
                            SharePermission.valueOf(rs.getString("permission")),
                            expiresAt,
                            rs.getLong("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm kiếm liên kết chia sẻ", e);
        }
        return Optional.empty();
    }

    public List<ShareLinkEntity> findByOwner(String userId) {
        List<ShareLinkEntity> links = new ArrayList<>();
        String sql = "SELECT * FROM share_links WHERE created_by = ? ORDER BY created_at DESC";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long rawExpiry = rs.getLong("expires_at");
                    Long expiresAt = rs.wasNull() ? null : rawExpiry;
                    links.add(new ShareLinkEntity(
                            rs.getString("link_id"),
                            rs.getString("created_by"),
                            rs.getString("item_id"),
                            rs.getString("share_token"),
                            rs.getString("password_hash"),
                            SharePermission.valueOf(rs.getString("permission")),
                            expiresAt,
                            rs.getLong("created_at")));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tải danh sách liên kết chia sẻ", e);
        }
        return links;
    }

    public boolean deleteByOwner(String userId, String linkId) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM share_links WHERE link_id = ? AND created_by = ?")) {
            ps.setString(1, linkId);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi thu hồi liên kết chia sẻ", e);
        }
    }

    public boolean isPasswordBlocked(String token, String remoteIp, long now) {
        String sql = "SELECT locked_until FROM share_password_attempts WHERE share_token = ? AND remote_ip = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, token);
            ps.setString(2, remoteIp);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong("locked_until") > now;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi kiểm tra giới hạn thử mật khẩu chia sẻ", e);
        }
    }

    public long recordPasswordFailure(String token, String remoteIp, long now) {
        try (Connection conn = dbManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                long windowStartedAt = now;
                int attempts = 0;
                try (PreparedStatement select = conn.prepareStatement(
                        "SELECT window_started_at, failed_attempts FROM share_password_attempts "
                                + "WHERE share_token = ? AND remote_ip = ?")) {
                    select.setString(1, token);
                    select.setString(2, remoteIp);
                    try (ResultSet rs = select.executeQuery()) {
                        if (rs.next() && now - rs.getLong("window_started_at") < PASSWORD_ATTEMPT_WINDOW_MS) {
                            windowStartedAt = rs.getLong("window_started_at");
                            attempts = rs.getInt("failed_attempts");
                        }
                    }
                }
                attempts++;
                long lockedUntil = attempts >= MAX_PASSWORD_ATTEMPTS ? now + PASSWORD_LOCK_MS : 0L;
                try (PreparedStatement upsert = conn.prepareStatement("""
                        INSERT INTO share_password_attempts
                            (share_token, remote_ip, window_started_at, failed_attempts, locked_until)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT(share_token, remote_ip) DO UPDATE SET
                            window_started_at = excluded.window_started_at,
                            failed_attempts = excluded.failed_attempts,
                            locked_until = excluded.locked_until
                        """)) {
                    upsert.setString(1, token);
                    upsert.setString(2, remoteIp);
                    upsert.setLong(3, windowStartedAt);
                    upsert.setInt(4, attempts);
                    upsert.setLong(5, lockedUntil);
                    upsert.executeUpdate();
                }
                conn.commit();
                return lockedUntil;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi ghi nhận lần nhập sai mật khẩu chia sẻ", e);
        }
    }

    public void clearPasswordFailures(String token, String remoteIp) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM share_password_attempts WHERE share_token = ? AND remote_ip = ?")) {
            ps.setString(1, token);
            ps.setString(2, remoteIp);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi xóa bộ đếm thử mật khẩu chia sẻ", e);
        }
    }

    public void upgradePasswordHash(String linkId, String hash) {
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE share_links SET password_hash = ? WHERE link_id = ?")) {
            ps.setString(1, hash);
            ps.setString(2, linkId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi nâng cấp mã băm mật khẩu chia sẻ", e);
        }
    }

    public boolean verifyPassword(ShareLinkEntity link, String rawPassword) {
        if (!SharePasswordHasher.verify(rawPassword, link.passwordHash())) {
            return false;
        }
        if (!link.passwordHash().startsWith("pbkdf2-sha256$")) {
            upgradePasswordHash(link.linkId(), SharePasswordHasher.hash(rawPassword));
        }
        return true;
    }
}
