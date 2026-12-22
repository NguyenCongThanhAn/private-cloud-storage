package config;

import model.NodeInfo;
import protocol.CloudConstants;
import util.HardwareIdUtil;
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

public final class NodeConfig {

    private static final String CONFIG_FILE_NAME = "node.properties";

    private final Path configFilePath;
    private final String nodeId;
    private String nodeName;
    private NodeInfo.NodeRole role;
    private int tcpPort;
    private int webPort;
    private int udpDiscoveryPort;
    private Path storageDir;
    private long maxCapacityBytes;
    private boolean enableUpnp;
    private boolean masterFileStorageEnabled;
    private String masterHost;
    private int masterTcpPort;
    private String clusterSecret;

    private String tunnelWebUrl;
    private String tunnelTcpEndpoint;
    private boolean tlsEnabled;
    private Path tlsKeyStorePath;
    private String tlsKeyStorePassword;
    private Path tlsTrustStorePath;
    private String tlsTrustStorePassword;

    private NodeConfig(Properties props, Path baseDir, Path configFilePath) {
        this.configFilePath = configFilePath;
        String storedId = props.getProperty("node.id");
        this.nodeId = (storedId != null && !storedId.isBlank()) ? storedId : HardwareIdUtil.getHardwareId();
        this.nodeName = props.getProperty("node.name", "Cloud-Node");
        this.role = NodeInfo.NodeRole.valueOf(props.getProperty("node.role", "MASTER").toUpperCase());
        this.tcpPort = Integer.parseInt(props.getProperty("node.tcp.port", String.valueOf(CloudConstants.DEFAULT_TCP_PORT)));
        this.webPort = Integer.parseInt(props.getProperty("node.web.port", String.valueOf(CloudConstants.DEFAULT_NODE_PORT)));
        this.udpDiscoveryPort = Integer.parseInt(props.getProperty("node.udp.port", String.valueOf(CloudConstants.LAN_DISCOVERY_PORT)));

        String rawStoragePath = props.getProperty("node.storage.dir", baseDir.resolve("storage").toString());
        this.storageDir = Paths.get(rawStoragePath).toAbsolutePath().normalize();

        long maxCapGb = Long.parseLong(props.getProperty("node.storage.max_gb", "50"));
        this.maxCapacityBytes = maxCapGb * 1024L * 1024L * 1024L;

        this.enableUpnp = Boolean.parseBoolean(props.getProperty("network.upnp.enabled", "false"));
        this.masterFileStorageEnabled = Boolean.parseBoolean(props.getProperty("master.storage.enabled", "true"));
        this.masterHost = props.getProperty("cluster.master.host", "");
        this.masterTcpPort = Integer.parseInt(props.getProperty("cluster.master.port", String.valueOf(CloudConstants.DEFAULT_TCP_PORT)));
        this.clusterSecret = props.getProperty("cluster.secret", "default-private-cloud-secret");

        this.tunnelWebUrl = normalizeUrl(props.getProperty("tunnel.web.url", ""));
        this.tunnelTcpEndpoint = props.getProperty("tunnel.tcp.endpoint", "").trim();
        this.tlsEnabled = Boolean.parseBoolean(props.getProperty("tls.enabled", "false"));
        String keyStorePath = props.getProperty("tls.keystore.path", "").trim();
        this.tlsKeyStorePath = keyStorePath.isEmpty() ? null : Paths.get(keyStorePath).toAbsolutePath().normalize();
        this.tlsKeyStorePassword = props.getProperty("tls.keystore.password", "");
        String trustStorePath = props.getProperty("tls.truststore.path", "").trim();
        this.tlsTrustStorePath = trustStorePath.isEmpty() ? null : Paths.get(trustStorePath).toAbsolutePath().normalize();
        this.tlsTrustStorePassword = props.getProperty("tls.truststore.password", "");
    }

    public static NodeConfig loadOrCreate(String baseDirPath) {
        Path baseDir = Paths.get(baseDirPath).toAbsolutePath().normalize();
        Path configFile = baseDir.resolve(CONFIG_FILE_NAME);

        try {
            Files.createDirectories(baseDir);
            Properties props = new Properties();

            if (Files.exists(configFile)) {
                try (InputStream is = Files.newInputStream(configFile)) {
                    props.load(is);
                }
            } else {
                String defaultHostname = InetAddress.getLocalHost().getHostName();
                props.setProperty("node.id", HardwareIdUtil.getHardwareId());
                props.setProperty("node.name", defaultHostname + "-Node");
                props.setProperty("node.role", "MASTER");
                props.setProperty("node.tcp.port", String.valueOf(CloudConstants.DEFAULT_TCP_PORT));
                props.setProperty("node.web.port", String.valueOf(CloudConstants.DEFAULT_NODE_PORT));
                props.setProperty("node.udp.port", String.valueOf(CloudConstants.LAN_DISCOVERY_PORT));
                props.setProperty("node.storage.dir", baseDir.resolve("storage").toString());
                props.setProperty("node.storage.max_gb", "50");
                props.setProperty("network.upnp.enabled", "false");
                props.setProperty("master.storage.enabled", "true");
                props.setProperty("cluster.master.host", "");
                props.setProperty("cluster.master.port", String.valueOf(CloudConstants.DEFAULT_TCP_PORT));
                props.setProperty("cluster.secret", "secret-" + UUID.randomUUID().toString().substring(0, 8));
                props.setProperty("tunnel.web.url", "");
                props.setProperty("tunnel.tcp.endpoint", "");
                props.setProperty("tls.enabled", "false");
                props.setProperty("tls.keystore.path", "");
                props.setProperty("tls.keystore.password", "");
                props.setProperty("tls.truststore.path", "");
                props.setProperty("tls.truststore.password", "");

                try (OutputStream os = Files.newOutputStream(configFile)) {
                    props.store(os, "Private Cloud Storage Node Configuration");
                }
            }

            NodeConfig config = new NodeConfig(props, baseDir, configFile);
            Files.createDirectories(config.getStorageDir());
            return config;
        } catch (IOException e) {
            throw new RuntimeException("Không thể khởi tạo cấu hình Storage Node tại: " + configFile, e);
        }
    }

    public synchronized void saveNodeBinding(
            NodeInfo.NodeRole newRole,
            String newMasterHost,
            int newMasterPort,
            String newClusterSecret
    ) {
        this.role = newRole;
        this.masterHost = (newMasterHost != null) ? newMasterHost.trim() : "";
        this.masterTcpPort = newMasterPort;
        this.clusterSecret = (newClusterSecret != null) ? newClusterSecret.trim() : this.clusterSecret;
        persistToDisk("Updated Node Binding Configuration");
    }

    public synchronized void saveTunnelConfig(String newTunnelWebUrl, String newTunnelTcpEndpoint) {
        this.tunnelWebUrl = normalizeUrl(newTunnelWebUrl);
        this.tunnelTcpEndpoint = (newTunnelTcpEndpoint != null) ? newTunnelTcpEndpoint.trim() : "";
        persistToDisk("Updated Tunnel Endpoint Configuration");
    }

    public synchronized void saveMasterFileStorageEnabled(boolean enabled) {
        this.masterFileStorageEnabled = enabled;
        persistToDisk("Updated Master Storage Configuration");
    }

    public synchronized void saveGeneralSettings(
            String newNodeName,
            Path newStorageDir,
            long newMaxCapGb,
            boolean newEnableUpnp
    ) throws IOException {
        if (newNodeName != null && !newNodeName.isBlank()) {
            this.nodeName = newNodeName.trim();
        }
        if (newStorageDir != null) {
            this.storageDir = newStorageDir.toAbsolutePath().normalize();
            Files.createDirectories(this.storageDir);
        }
        if (newMaxCapGb > 0) {
            this.maxCapacityBytes = newMaxCapGb * 1024L * 1024L * 1024L;
        }
        this.enableUpnp = newEnableUpnp;
        persistToDisk("Updated General Node Configuration");
    }

    private void persistToDisk(String comment) {
        Properties props = new Properties();
        try {
            if (Files.exists(configFilePath)) {
                try (InputStream is = Files.newInputStream(configFilePath)) {
                    props.load(is);
                }
            }
            props.setProperty("node.id", nodeId);
            props.setProperty("node.name", nodeName);
            props.setProperty("node.role", role.name());
            props.setProperty("node.tcp.port", String.valueOf(tcpPort));
            props.setProperty("node.web.port", String.valueOf(webPort));
            props.setProperty("node.udp.port", String.valueOf(udpDiscoveryPort));
            props.setProperty("node.storage.dir", storageDir.toString());
            props.setProperty("node.storage.max_gb", String.valueOf(maxCapacityBytes / (1024L * 1024L * 1024L)));
            props.setProperty("network.upnp.enabled", String.valueOf(enableUpnp));
            props.setProperty("master.storage.enabled", String.valueOf(masterFileStorageEnabled));
            props.setProperty("cluster.master.host", masterHost);
            props.setProperty("cluster.master.port", String.valueOf(masterTcpPort));
            props.setProperty("cluster.secret", clusterSecret);
            props.setProperty("tunnel.web.url", tunnelWebUrl);
            props.setProperty("tunnel.tcp.endpoint", tunnelTcpEndpoint);
            props.setProperty("tls.enabled", String.valueOf(tlsEnabled));
            props.setProperty("tls.keystore.path", tlsKeyStorePath == null ? "" : tlsKeyStorePath.toString());
            props.setProperty("tls.keystore.password", tlsKeyStorePassword);
            props.setProperty("tls.truststore.path", tlsTrustStorePath == null ? "" : tlsTrustStorePath.toString());
            props.setProperty("tls.truststore.password", tlsTrustStorePassword);

            try (OutputStream os = Files.newOutputStream(configFilePath)) {
                props.store(os, comment);
            }
        } catch (IOException e) {
            throw new RuntimeException("Không thể lưu file cấu hình tại: " + configFilePath, e);
        }
    }

    public NodeInfo toCurrentNodeInfo(String lanIp, String publicEndpoint, NodeInfo.NodeStatus status) {
        long actualDiskFree = storageDir.toFile().getFreeSpace();
        long usableFreeSpace = Math.min(actualDiskFree, maxCapacityBytes);

        return new NodeInfo(
                nodeId,
                nodeName,
                lanIp,
                publicEndpoint,
                tcpPort,
                maxCapacityBytes,
                usableFreeSpace,
                status,
                role,
                System.currentTimeMillis()
        );
    }

    public String resolveShareBaseUrl(String upnpExternalIp, String localLanIp) {
        if (!tunnelWebUrl.isEmpty()) {
            if (tlsEnabled && tunnelWebUrl.startsWith("http://")) {
                return "https://" + tunnelWebUrl.substring("http://".length());
            }
            return tunnelWebUrl;
        }
        if (upnpExternalIp != null && !upnpExternalIp.isBlank()) {
            return (tlsEnabled ? "https://" : "http://") + upnpExternalIp + ":" + webPort;
        }
        return (tlsEnabled ? "https://" : "http://") + localLanIp + ":" + webPort;
    }

    public String resolvePublicTcpEndpoint(String upnpExternalIp) {
        if (!tunnelTcpEndpoint.isEmpty()) {
            return tunnelTcpEndpoint;
        }
        if (upnpExternalIp != null && !upnpExternalIp.isBlank()) {
            return upnpExternalIp + ":" + tcpPort;
        }
        return null;
    }

    private static String normalizeUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    public Path getConfigFilePath() { return configFilePath; }
    public String getNodeId() { return nodeId; }
    public String getNodeName() { return nodeName; }
    public NodeInfo.NodeRole getRole() { return role; }
    public int getTcpPort() { return tcpPort; }
    public int getWebPort() { return webPort; }
    public int getUdpDiscoveryPort() { return udpDiscoveryPort; }
    public Path getStorageDir() { return storageDir; }
    public long getMaxCapacityBytes() { return maxCapacityBytes; }
    public boolean isEnableUpnp() { return enableUpnp; }
    public boolean isMasterFileStorageEnabled() { return masterFileStorageEnabled; }
    public String getMasterHost() { return masterHost; }
    public int getMasterTcpPort() { return masterTcpPort; }
    public String getClusterSecret() { return clusterSecret; }
    public boolean isMaster() { return role == NodeInfo.NodeRole.MASTER; }
    public boolean hasSavedMasterBinding(String host, int port) {
        return !isMaster()
                && masterHost != null
                && !masterHost.isBlank()
                && clusterSecret != null
                && !clusterSecret.isBlank()
                && masterHost.equalsIgnoreCase(host)
                && masterTcpPort == port;
    }
    public String getTunnelWebUrl() { return tunnelWebUrl; }
    public String getTunnelTcpEndpoint() { return tunnelTcpEndpoint; }
    public boolean isTlsEnabled() { return tlsEnabled; }
    public Path getTlsKeyStorePath() { return tlsKeyStorePath; }
    public String getTlsKeyStorePassword() { return tlsKeyStorePassword; }
    public Path getTlsTrustStorePath() { return tlsTrustStorePath; }
    public String getTlsTrustStorePassword() { return tlsTrustStorePassword; }
    public javax.net.ssl.SSLContext createTlsServerContext() {
        return TlsContextFactory.createServerContext(tlsKeyStorePath, tlsKeyStorePassword);
    }
    public Socket createTcpClientSocket(String host, int port) throws IOException {
        return tlsEnabled
                ? TlsContextFactory.createClientSocket(host, port, tlsTrustStorePath, tlsTrustStorePassword)
                : new Socket(host, port);
    }
}