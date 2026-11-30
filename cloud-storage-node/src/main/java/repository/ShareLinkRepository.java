package repository;


import crypto.HashUtils;
import model.SharePermission;
import protocol.CloudConstants;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

public class ShareLinkRepository {

    public record ShareLinkEntity(
            String linkId,
            String itemId,
            String shareToken,
            String passwordHash,
            SharePermission permission,
            Long expiresAt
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
        String passHash = (rawPassword != null && !rawPassword.isBlank()) ? HashUtils.sha256(rawPassword) : null;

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
            ps.setLong(8, System.currentTimeMillis());
            ps.executeUpdate();

            return new ShareLinkEntity(linkId, itemId, token, passHash, permission, expiresAt);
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
                            rs.getString("item_id"),
                            rs.getString("share_token"),
                            rs.getString("password_hash"),
                            SharePermission.valueOf(rs.getString("permission")),
                            expiresAt
                    ));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi tìm kiếm liên kết chia sẻ", e);
        }
        return Optional.empty();
    }
}
