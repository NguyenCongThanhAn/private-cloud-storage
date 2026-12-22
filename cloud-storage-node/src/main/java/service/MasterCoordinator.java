package service;

import config.NodeConfig;
import model.NodeInfo;
import network.udp.LanDiscoveryService;
import network.upnp.PortForwardingService;
import protocol.CloudConstants;
import repository.CloudItemRepository;
import repository.DatabaseManager;
import repository.FirewallRepository;
import repository.NodeRepository;
import repository.ShareLinkRepository;
import repository.UserRepository;
import web.EmbeddedWebServer;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class MasterCoordinator implements AutoCloseable {

    private final NodeConfig config;
    private final Consumer<String> logger;

    private DatabaseManager dbManager;
    private NodeRepository nodeRepository;
    private UserRepository userRepository;
    private CloudItemRepository itemRepository;
    private ShareLinkRepository shareLinkRepository;
    private FirewallRepository firewallRepository;
    private WebFileService webFileService;
    private EmbeddedWebServer webServer;
    private LanDiscoveryService discoveryService;
    private ScheduledExecutorService healthMonitorExecutor;

    public MasterCoordinator(NodeConfig config, Consumer<String> logger) {
        this.config = config;
        this.logger = logger;
    }

    public void start(ChunkStorageService chunkStorage, PortForwardingService upnpService, String lanIp, boolean allowFileStorage) {
        logger.accept("[Master] Đang khởi tạo SQLite Database và các dịch vụ điều phối...");

        Path dbPath = config.getConfigFilePath().getParent().resolve("cloud-master.db");
        this.dbManager = new DatabaseManager(dbPath);
        this.nodeRepository = new NodeRepository(dbManager);
        this.userRepository = new UserRepository(dbManager);
        this.itemRepository = new CloudItemRepository(dbManager);
        this.shareLinkRepository = new ShareLinkRepository(dbManager);
        this.firewallRepository = new FirewallRepository(dbManager);

        this.webServer = new EmbeddedWebServer(config, itemRepository, shareLinkRepository, chunkStorage, upnpService);
        this.webServer.setUserRepository(userRepository);
        this.webServer.setFirewallRepository(firewallRepository);
        this.webFileService = new WebFileService(config, nodeRepository, itemRepository, chunkStorage);
        this.webServer.setWebFileService(webFileService);
        this.webServer.start();

        String pubEndpoint = config.resolvePublicTcpEndpoint(upnpService.getExternalIpAddress());
        if (!allowFileStorage) {
            logger.accept("[Master] Chế độ chỉ điều phối (Không chứa file - Dung lượng khai báo = 0).");
        } else {
            logger.accept("[Master] Chế độ kết hợp điều phối + lưu trữ file.");
        }

        refreshSelfNode(lanIp, pubEndpoint, allowFileStorage);
        this.discoveryService = new LanDiscoveryService(config, null);
        this.discoveryService.start();
        logger.accept("[Master] Đã bật phản hồi dò tìm LAN qua UDP " + discoveryService.getListeningPort() + ".");
        startClusterHealthMonitor(lanIp, pubEndpoint, allowFileStorage);
    }

    private void refreshSelfNode(String lanIp, String publicEndpoint, boolean allowFileStorage) {
        NodeInfo selfInfo = config.toCurrentNodeInfo(lanIp, publicEndpoint, NodeInfo.NodeStatus.ONLINE);
        if (!allowFileStorage) {
            selfInfo = new NodeInfo(
                    selfInfo.nodeId(), selfInfo.nodeName(), selfInfo.lanIpAddress(),
                    selfInfo.publicEndpoint(), selfInfo.port(), 0L, 0L,
                    selfInfo.status(), selfInfo.role(), selfInfo.lastHeartbeat());
        }
        nodeRepository.upsertNode(selfInfo);
    }

    private void startClusterHealthMonitor(String lanIp, String publicEndpoint, boolean allowFileStorage) {
        this.healthMonitorExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Master-Heartbeat-Monitor");
            t.setDaemon(true);
            return t;
        });

        long interval = CloudConstants.HEARTBEAT_INTERVAL_MS;
        healthMonitorExecutor.scheduleAtFixedRate(() -> {
            try {
                long now = System.currentTimeMillis();
                refreshSelfNode(lanIp, publicEndpoint, allowFileStorage);
                long cutoff = now - CloudConstants.NODE_OFFLINE_TIMEOUT_MS;
                for (NodeInfo node : nodeRepository.findStaleOnlineNodes(cutoff)) {
                    if (node.nodeId().equals(config.getNodeId())) continue;
                    NodeInfo offlineNode = new NodeInfo(
                            node.nodeId(), node.nodeName(), node.lanIpAddress(),
                            node.publicEndpoint(), node.port(), node.totalCapacity(),
                            node.freeSpace(), NodeInfo.NodeStatus.OFFLINE,
                            node.role(), node.lastHeartbeat()
                    );
                    nodeRepository.upsertNode(offlineNode);
                    logger.accept("[Cluster] Node mất kết nối (OFFLINE): " + node.nodeName() + " (" + node.lanIpAddress() + ")");
                }
            } catch (Exception e) {
                logger.accept("[Error] Lỗi kiểm tra sức khỏe cụm: " + e.getMessage());
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    public List<NodeInfo> selectReplicationNodes(long requiredBytes, int replicationFactor) {
        if (nodeRepository == null) return List.of();
        return nodeRepository.findAllNodes().stream()
                .filter(n -> n.isAvailableForReplication(requiredBytes))
                .sorted(Comparator.comparingLong(NodeInfo::freeSpace).reversed())
                .limit(replicationFactor)
                .collect(Collectors.toList());
    }

    public List<NodeInfo> getClusterNodes() {
        return (nodeRepository != null) ? nodeRepository.findAllNodes() : List.of();
    }

    public NodeRepository getNodeRepository() { return nodeRepository; }
    public UserRepository getUserRepository() { return userRepository; }
    public CloudItemRepository getItemRepository() { return itemRepository; }
    public ShareLinkRepository getShareLinkRepository() { return shareLinkRepository; }
    public FirewallRepository getFirewallRepository() { return firewallRepository; }

    @Override
    public void close() {
        if (healthMonitorExecutor != null) healthMonitorExecutor.shutdownNow();
        if (discoveryService != null) discoveryService.close();
        if (webServer != null) webServer.close();
        if (dbManager != null) dbManager.close();
        logger.accept("[Master] Đã đóng Database và Web Server.");
    }
}
