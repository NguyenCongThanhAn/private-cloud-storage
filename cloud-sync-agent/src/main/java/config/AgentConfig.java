package config;

import protocol.CloudConstants;
import util.TlsContextFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import java.util.UUID;

public final class AgentConfig {

    private static final String CONFIG_FILE = "agent.properties";

    private final Path appDir;
    private final String deviceId;
    private final String deviceName;
    private Path syncDirectory;
    private String masterEndpoint;
    private String authToken;
    private long syncCursor;
    private boolean encryptionEnabled;
    private boolean setupCompleted;
    private boolean tlsEnabled;
    private Path tlsTrustStorePath;
    private String tlsTrustStorePassword;

    private AgentConfig(Properties props, Path appDir) {
        this.appDir = appDir;
        this.deviceId = props.getProperty("agent.device.id");
        this.deviceName = props.getProperty("agent.device.name");

        String defaultSync = Paths.get(System.getProperty("user.home"), "PrivateCloudSync").toString();
        this.syncDirectory = Paths.get(props.getProperty("agent.sync.dir", defaultSync)).toAbsolutePath().normalize();
        this.masterEndpoint = props.getProperty("agent.master.endpoint", "").trim();
        this.authToken = props.getProperty("agent.auth.token", "").trim();
        this.syncCursor = Long.parseLong(props.getProperty("agent.sync.cursor", "0"));
        this.encryptionEnabled = Boolean.parseBoolean(props.getProperty("agent.encryption.enabled", "false"));
        this.setupCompleted = Boolean.parseBoolean(props.getProperty("agent.setup.completed", "false"));
        this.tlsEnabled = Boolean.parseBoolean(props.getProperty("tls.enabled", "false"));
        String trustStorePath = props.getProperty("tls.truststore.path", "").trim();
        this.tlsTrustStorePath = trustStorePath.isEmpty() ? null : Paths.get(trustStorePath).toAbsolutePath().normalize();
        this.tlsTrustStorePassword = props.getProperty("tls.truststore.password", "");
    }

    /**
     * Nạp file cấu hình nếu đã tồn tại, hoặc khởi tạo các giá trị gợi ý mặc
     * định (chưa tạo thư mục sync)
     */
    public static AgentConfig loadOrCreate(String appDirPath) {
        Path appDir = Paths.get(appDirPath).toAbsolutePath().normalize();
        Path configFile = appDir.resolve(CONFIG_FILE);

        try {
            Files.createDirectories(appDir);
            Properties props = new Properties();

            if (Files.exists(configFile)) {
                try (InputStream is = Files.newInputStream(configFile)) {
                    props.load(is);
                }
            } else {
                // Tận dụng HardwareIdUtil của module common để tạo mã định danh phần cứng cố định
                props.setProperty("agent.device.id", util.HardwareIdUtil.getHardwareId());
                props.setProperty("agent.device.name", InetAddress.getLocalHost().getHostName());
                props.setProperty("agent.sync.dir", Paths.get(System.getProperty("user.home"), "PrivateCloudSync").toString());
                props.setProperty("agent.master.endpoint", "");
                props.setProperty("agent.auth.token", "");
                props.setProperty("agent.encryption.enabled", "false");
                props.setProperty("agent.setup.completed", "false");
                props.setProperty("tls.enabled", "false");
                props.setProperty("tls.truststore.path", "");
                props.setProperty("tls.truststore.password", "");

                try (OutputStream os = Files.newOutputStream(configFile)) {
                    props.store(os, "Private Cloud Desktop Agent Configuration");
                }
            }

            return new AgentConfig(props, appDir);
        } catch (IOException e) {
            throw new RuntimeException("Không thể khởi tạo cấu hình Agent", e);
        }
    }

    /**
     * Lưu cấu hình sau khi người dùng chọn thư mục và bấm "Lưu & Kết nối" trên
     * hộp thoại
     */
    public synchronized void saveSettings(Path newSyncDir, String newMasterEndpoint, String newAuthToken) {
        Path normalizedSyncDir = newSyncDir.toAbsolutePath().normalize();
        String normalizedMasterEndpoint = (newMasterEndpoint != null) ? newMasterEndpoint.trim() : "";
        String normalizedAuthToken = (newAuthToken != null) ? newAuthToken.trim() : "";
        boolean resetSyncState = !this.syncDirectory.equals(normalizedSyncDir)
                || !this.masterEndpoint.equals(normalizedMasterEndpoint)
                || !this.authToken.equals(normalizedAuthToken);
        this.syncDirectory = normalizedSyncDir;
        this.masterEndpoint = normalizedMasterEndpoint;
        this.authToken = normalizedAuthToken;
        this.setupCompleted = true;
        if (resetSyncState) {
            this.syncCursor = 0;
            try {
                Files.deleteIfExists(appDir.resolve("sync-manifest.properties"));
            } catch (IOException e) {
                throw new RuntimeException("Không thể đặt lại trạng thái đồng bộ Agent", e);
            }
        }

        Path configFile = appDir.resolve(CONFIG_FILE);
        Properties props = new Properties();
        try {
            if (Files.exists(configFile)) {
                try (InputStream is = Files.newInputStream(configFile)) {
                    props.load(is);
                }
            }
            props.setProperty("agent.sync.dir", this.syncDirectory.toString());
            props.setProperty("agent.master.endpoint", this.masterEndpoint);
            props.setProperty("agent.auth.token", this.authToken);
            props.setProperty("agent.sync.cursor", Long.toString(this.syncCursor));
            props.setProperty("agent.setup.completed", "true");

            try (OutputStream os = Files.newOutputStream(configFile)) {
                props.store(os, "Private Cloud Desktop Agent Configuration");
            }

            // Lúc này mới chính thức tạo thư mục đồng bộ mà người dùng đã chọn
            Files.createDirectories(this.syncDirectory);
        } catch (IOException e) {
            throw new RuntimeException("Không thể lưu cấu hình Agent", e);
        }
    }

    // Kiểm tra xem Agent đã cấu hình xong và có Token hợp lệ chưa
    public boolean isAuthenticated() {
        return setupCompleted
                && authToken != null && !authToken.isEmpty()
                && masterEndpoint != null && !masterEndpoint.isEmpty();
    }

    // Xóa Token khi người dùng đăng xuất (giữ lại deviceId, syncDir và masterEndpoint)
    public synchronized void clearAuthToken() {
        this.authToken = "";
        this.setupCompleted = false;

        Path configFile = appDir.resolve(CONFIG_FILE);
        Properties props = new Properties();
        try {
            if (Files.exists(configFile)) {
                try (InputStream is = Files.newInputStream(configFile)) {
                    props.load(is);
                }
            }
            props.setProperty("agent.auth.token", "");
            props.setProperty("agent.setup.completed", "false");

            try (OutputStream os = Files.newOutputStream(configFile)) {
                props.store(os, "Private Cloud Desktop Agent Configuration");
            }
        } catch (IOException e) {
            throw new RuntimeException("Không thể xóa Token khỏi cấu hình Agent", e);
        }
    }

    public synchronized long getSyncCursor() {
        return syncCursor;
    }

    public synchronized void saveSyncCursor(long cursor) {
        if (cursor < syncCursor) {
            throw new IllegalArgumentException("Sync cursor cannot move backwards.");
        }
        this.syncCursor = cursor;
        Path configFile = appDir.resolve(CONFIG_FILE);
        Properties props = new Properties();
        try {
            if (Files.exists(configFile)) {
                try (InputStream is = Files.newInputStream(configFile)) {
                    props.load(is);
                }
            }
            props.setProperty("agent.sync.cursor", Long.toString(cursor));
            try (OutputStream os = Files.newOutputStream(configFile)) {
                props.store(os, "Private Cloud Desktop Agent Configuration");
            }
        } catch (IOException e) {
            throw new RuntimeException("Không thể lưu vị trí đồng bộ Agent", e);
        }
    }

    // --- Getters ---
    public Path getAppDir() {
        return appDir;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public Path getSyncDirectory() {
        return syncDirectory;
    }

    public String getMasterEndpoint() {
        return masterEndpoint;
    }

    public String getAuthToken() {
        return authToken;
    }

    public boolean isEncryptionEnabled() {
        return encryptionEnabled;
    }

    public boolean isSetupCompleted() {
        return setupCompleted;
    }

    public int getUdpDiscoveryPort() {
        return CloudConstants.LAN_DISCOVERY_PORT;
    }

    public boolean isTlsEnabled() { return tlsEnabled; }
    public Path getTlsTrustStorePath() { return tlsTrustStorePath; }
    public String getTlsTrustStorePassword() { return tlsTrustStorePassword; }
    public Socket createTcpClientSocket(String host, int port) throws IOException {
        return tlsEnabled
                ? TlsContextFactory.createClientSocket(host, port, tlsTrustStorePath, tlsTrustStorePassword)
                : new Socket(host, port);
    }
}
