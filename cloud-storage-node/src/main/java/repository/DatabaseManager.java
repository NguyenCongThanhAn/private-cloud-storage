package repository;

import crypto.HashUtils;
import model.AccountTier;
import model.UserRole;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

public class DatabaseManager implements AutoCloseable {

    private final String jdbcUrl;

    public DatabaseManager(Path dbFilePath) {
        this.jdbcUrl = "jdbc:sqlite:" + dbFilePath.toAbsolutePath();
        initializeSchema();
    }

    public Connection getConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA foreign_keys = ON;");
            stmt.execute("PRAGMA journal_mode = WAL;");
            stmt.execute("PRAGMA synchronous = NORMAL;");
        }
        return conn;
    }

    private void initializeSchema() {
        String[] ddlStatements = {
                """
                CREATE TABLE IF NOT EXISTS users (
                    id TEXT PRIMARY KEY,
                    username TEXT UNIQUE NOT NULL,
                    email TEXT UNIQUE NOT NULL,
                    password_hash TEXT NOT NULL,
                    password_salt TEXT NOT NULL,
                    two_factor_secret TEXT,
                    two_factor_enabled INTEGER DEFAULT 0,
                    role TEXT NOT NULL,
                    account_tier TEXT NOT NULL,
                    storage_quota INTEGER NOT NULL,
                    used_storage INTEGER DEFAULT 0,
                    created_at INTEGER NOT NULL
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS user_devices (
                    device_id TEXT NOT NULL,
                    user_id TEXT NOT NULL,
                    device_name TEXT,
                    access_token TEXT UNIQUE NOT NULL,
                    refresh_token TEXT UNIQUE NOT NULL,
                    last_ip TEXT,
                    last_active INTEGER NOT NULL,
                    PRIMARY KEY (device_id, user_id),
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS storage_nodes (
                    node_id TEXT PRIMARY KEY,
                    node_name TEXT NOT NULL,
                    lan_ip TEXT,
                    public_endpoint TEXT,
                    port INTEGER NOT NULL,
                    total_capacity INTEGER NOT NULL,
                    free_space INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    role TEXT NOT NULL,
                    last_heartbeat INTEGER NOT NULL
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS cloud_items (
                    id TEXT PRIMARY KEY,
                    owner_id TEXT NOT NULL,
                    parent_id TEXT,
                    relative_path TEXT NOT NULL,
                    item_name TEXT NOT NULL,
                    mime_type TEXT,
                    is_directory INTEGER NOT NULL,
                    current_version INTEGER DEFAULT 1,
                    is_deleted INTEGER DEFAULT 0,
                    last_update INTEGER NOT NULL,
                    is_synced INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE,
                    FOREIGN KEY (parent_id) REFERENCES cloud_items(id) ON DELETE CASCADE
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS file_versions (
                    version_id TEXT PRIMARY KEY,
                    item_id TEXT NOT NULL,
                    version_number INTEGER NOT NULL,
                    node_id TEXT NOT NULL,
                    physical_path TEXT NOT NULL,
                    file_size INTEGER NOT NULL,
                    file_hash TEXT NOT NULL,
                    modified_by_device TEXT,
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (item_id) REFERENCES cloud_items(id) ON DELETE CASCADE,
                    FOREIGN KEY (node_id) REFERENCES storage_nodes(node_id) ON DELETE RESTRICT
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS sync_changes (
                    change_id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner_id TEXT NOT NULL,
                    item_id TEXT NOT NULL,
                    action TEXT NOT NULL,
                    relative_path TEXT NOT NULL,
                    item_name TEXT NOT NULL,
                    mime_type TEXT,
                    is_directory INTEGER NOT NULL,
                    version_number INTEGER NOT NULL,
                    file_size INTEGER NOT NULL,
                    file_hash TEXT,
                    last_update INTEGER NOT NULL
                );
                """,
                """
                CREATE INDEX IF NOT EXISTS idx_sync_changes_owner_id
                ON sync_changes(owner_id, change_id);
                """,
                """
                CREATE TRIGGER IF NOT EXISTS cloud_items_sync_insert
                AFTER INSERT ON cloud_items
                BEGIN
                    INSERT INTO sync_changes (
                        owner_id, item_id, action, relative_path, item_name, mime_type,
                        is_directory, version_number, file_size, file_hash, last_update
                    )
                    SELECT NEW.owner_id, NEW.id, 'UPSERT', NEW.relative_path, NEW.item_name,
                           NEW.mime_type, NEW.is_directory, NEW.current_version,
                           COALESCE(v.file_size, 0), v.file_hash, NEW.last_update
                    FROM (SELECT 1) dummy
                    LEFT JOIN file_versions v
                      ON v.item_id = NEW.id AND v.version_number = NEW.current_version;
                END;
                """,
                """
                CREATE TRIGGER IF NOT EXISTS cloud_items_sync_update
                AFTER UPDATE ON cloud_items
                BEGIN
                    INSERT INTO sync_changes (
                        owner_id, item_id, action, relative_path, item_name, mime_type,
                        is_directory, version_number, file_size, file_hash, last_update
                    )
                    SELECT NEW.owner_id, NEW.id,
                           CASE
                             WHEN NEW.is_deleted = 2 THEN 'PURGE'
                             WHEN OLD.is_deleted = 1 AND NEW.is_deleted = 0 THEN 'RESTORE'
                             WHEN OLD.is_deleted = 0 AND NEW.is_deleted = 1 THEN 'TRASH'
                             ELSE 'UPSERT'
                           END,
                           NEW.relative_path, NEW.item_name, NEW.mime_type, NEW.is_directory,
                           NEW.current_version, COALESCE(v.file_size, 0), v.file_hash, NEW.last_update
                    FROM (SELECT 1) dummy
                    LEFT JOIN file_versions v
                      ON v.item_id = NEW.id AND v.version_number = NEW.current_version;
                END;
                """,
                """
                CREATE TABLE IF NOT EXISTS share_links (
                    link_id TEXT PRIMARY KEY,
                    created_by TEXT NOT NULL,
                    item_id TEXT NOT NULL,
                    share_token TEXT UNIQUE NOT NULL,
                    password_hash TEXT,
                    permission TEXT NOT NULL,
                    expires_at INTEGER,
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (created_by) REFERENCES users(id) ON DELETE CASCADE,
                    FOREIGN KEY (item_id) REFERENCES cloud_items(id) ON DELETE CASCADE
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS share_password_attempts (
                    share_token TEXT NOT NULL,
                    remote_ip TEXT NOT NULL,
                    window_started_at INTEGER NOT NULL,
                    failed_attempts INTEGER NOT NULL,
                    locked_until INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (share_token, remote_ip),
                    FOREIGN KEY (share_token) REFERENCES share_links(share_token) ON DELETE CASCADE
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS audit_logs (
                    log_id TEXT PRIMARY KEY,
                    user_id TEXT,
                    username_snapshot TEXT,
                    ip_address TEXT,
                    action TEXT NOT NULL,
                    detail TEXT,
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS firewall_rules (
                    rule_id TEXT PRIMARY KEY,
                    ip_address TEXT UNIQUE NOT NULL,
                    rule_type TEXT NOT NULL,
                    reason TEXT,
                    created_at INTEGER NOT NULL
                );
                """,
                """
                CREATE TABLE IF NOT EXISTS storage_reservations (
                    reservation_id TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    bytes INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL,
                    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
                );
                """,
                "CREATE INDEX IF NOT EXISTS idx_items_owner_path ON cloud_items(owner_id, relative_path);",
                "CREATE INDEX IF NOT EXISTS idx_share_token ON share_links(share_token);"
        };

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            for (String sql : ddlStatements) {
                stmt.execute(sql);
            }
            ensureUserEnabledColumn(conn);
            ensureSyncedItemsColumn(conn);
            ensureTrashColumns(conn);
            seedSyncChanges(conn);
            seedDefaultAdmin(conn);
            rotateLegacyDefaultAdminPassword(conn);
            System.out.println("[Database] Đã khởi tạo SQLite Schema thành công.");
        } catch (SQLException e) {
            throw new RuntimeException("Lỗi khởi tạo SQLite Database", e);
        }
    }

    private void seedSyncChanges(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM sync_changes")) {
            if (rs.next() && rs.getLong(1) > 0) return;
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("""
                    INSERT INTO sync_changes (
                        owner_id, item_id, action, relative_path, item_name, mime_type,
                        is_directory, version_number, file_size, file_hash, last_update
                    )
                    SELECT c.owner_id, c.id,
                           CASE WHEN c.is_deleted = 1 THEN 'TRASH'
                                WHEN c.is_deleted = 2 THEN 'PURGE'
                                ELSE 'UPSERT' END,
                           c.relative_path, c.item_name, c.mime_type, c.is_directory,
                           c.current_version, COALESCE(v.file_size, 0), v.file_hash, c.last_update
                    FROM cloud_items c
                    LEFT JOIN file_versions v
                      ON v.item_id = c.id AND v.version_number = c.current_version
                    """);
        }
    }

    private void ensureTrashColumns(Connection conn) throws SQLException {
        boolean hasDeletedAt = false;
        try (Statement stmt = conn.createStatement();
             ResultSet columns = stmt.executeQuery("PRAGMA table_info(cloud_items)")) {
            while (columns.next()) {
                if ("deleted_at".equals(columns.getString("name"))) {
                    hasDeletedAt = true;
                    break;
                }
            }
        }
        if (!hasDeletedAt) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE cloud_items ADD COLUMN deleted_at INTEGER");
            }
        }
    }

    private void ensureUserEnabledColumn(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet columns = stmt.executeQuery("PRAGMA table_info(users)")) {
            while (columns.next()) {
                if ("is_enabled".equals(columns.getString("name"))) {
                    return;
                }
            }
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE users ADD COLUMN is_enabled INTEGER NOT NULL DEFAULT 1");
        }
    }

    private void ensureSyncedItemsColumn(Connection conn) throws SQLException {
        boolean hasSyncedColumn = false;
        try (Statement stmt = conn.createStatement();
             ResultSet columns = stmt.executeQuery("PRAGMA table_info(cloud_items)")) {
            while (columns.next()) {
                if ("is_synced".equals(columns.getString("name"))) {
                    hasSyncedColumn = true;
                    break;
                }
            }
        }
        if (!hasSyncedColumn) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE cloud_items ADD COLUMN is_synced INTEGER NOT NULL DEFAULT 0");
            }
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("""
                    UPDATE cloud_items
                    SET is_synced = 1
                    WHERE id IN (
                        SELECT c.id
                        FROM cloud_items c
                        JOIN file_versions v ON c.id = v.item_id
                        WHERE c.is_directory = 0
                          AND v.modified_by_device IS NOT NULL
                          AND v.modified_by_device <> 'web'
                    )
                    """);
            stmt.executeUpdate("""
                    UPDATE cloud_items AS parent
                    SET is_synced = 1
                    WHERE parent.is_directory = 1
                      AND EXISTS (
                          SELECT 1
                          FROM cloud_items child
                          WHERE child.owner_id = parent.owner_id
                            AND child.is_synced = 1
                            AND substr(child.relative_path, 1, length(parent.relative_path) + 1) = parent.relative_path || '/'
                      )
                    """);
        }
    }

    private void seedDefaultAdmin(Connection conn) throws SQLException {
        try (Statement check = conn.createStatement();
             ResultSet rs = check.executeQuery("SELECT COUNT(*) FROM users")) {
            if (rs.next() && rs.getInt(1) == 0) {
                String initialPassword = HashUtils.generateShareToken(24);
                String salt = HashUtils.generateSalt(16);
                String passHash = HashUtils.sha256(initialPassword + salt);

                String insertSql = """
                        INSERT INTO users (id, username, email, password_hash, password_salt, role, account_tier, storage_quota, used_storage, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """;
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    ps.setString(1, UUID.randomUUID().toString());
                    ps.setString(2, "admin");
                    ps.setString(3, "admin@privatecloud.local");
                    ps.setString(4, passHash);
                    ps.setString(5, salt);
                    ps.setString(6, UserRole.ADMIN.name());
                    ps.setString(7, AccountTier.PREMIUM.name());
                    ps.setLong(8, AccountTier.PREMIUM.getDefaultQuotaBytes());
                    ps.setLong(9, 0L);
                    ps.setLong(10, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                System.out.println("[Database] Tài khoản quản trị ban đầu: admin / " + initialPassword
                        + " (lưu mật khẩu an toàn; mật khẩu này chỉ được hiển thị một lần)");
            }
        }
    }

    private void rotateLegacyDefaultAdminPassword(Connection conn) throws SQLException {
        String selectSql = "SELECT id, password_hash, password_salt FROM users WHERE username = 'admin'";
        String userId;
        String passwordHash;
        String salt;
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(selectSql)) {
            if (!rs.next()) {
                return;
            }
            userId = rs.getString("id");
            salt = rs.getString("password_salt");
            passwordHash = rs.getString("password_hash");
        }
        if (!HashUtils.sha256("admin123" + salt).equals(passwordHash)) {
            return;
        }
        String newPassword = HashUtils.generateShareToken(24);
        String newSalt = HashUtils.generateSalt(16);
        try (PreparedStatement update = conn.prepareStatement(
                "UPDATE users SET password_hash = ?, password_salt = ? WHERE id = ?")) {
            update.setString(1, HashUtils.sha256(newPassword + newSalt));
            update.setString(2, newSalt);
            update.setString(3, userId);
            update.executeUpdate();
        }
        System.out.println("[Security] Đã thay mật khẩu admin mặc định cũ bằng mật khẩu ngẫu nhiên: admin / "
                + newPassword + " (lưu mật khẩu an toàn; mật khẩu này chỉ được hiển thị một lần)");
    }

    @Override
    public void close() {
    }
}
