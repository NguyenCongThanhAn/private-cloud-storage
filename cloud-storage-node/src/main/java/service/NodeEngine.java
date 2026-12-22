package service;

import config.NodeConfig;
import model.NodeInfo;
import network.tcp.BinarySocketServer;
import network.udp.NetworkIpUtils;
import network.upnp.PortForwardingService;
import protocol.binary.BinarySerializer;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class NodeEngine {

    private final NodeConfig config;
    private ChunkStorageService chunkStorageService;
    private PortForwardingService upnpService;
    private BinarySocketServer tcpServer;

    private MasterCoordinator masterCoordinator;
    private SlaveCoordinator slaveCoordinator;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean transitioning = new AtomicBoolean(false);
    private boolean masterFileStorageEnabled;

    private Consumer<String> logListener;
    private Consumer<Boolean> stateChangeListener;

    public NodeEngine(NodeConfig config) {
        this.config = config;
        this.masterFileStorageEnabled = config.isMasterFileStorageEnabled();
    }

    public void setLogListener(Consumer<String> logListener) {
        this.logListener = logListener;
    }

    public void setStateChangeListener(Consumer<Boolean> stateChangeListener) {
        this.stateChangeListener = stateChangeListener;
    }

    public void setMasterFileStorageEnabled(boolean enabled) {
        this.masterFileStorageEnabled = enabled;
        config.saveMasterFileStorageEnabled(enabled);
    }

    private void emitLog(String message) {
        System.out.println(message);
        if (logListener != null) {
            logListener.accept(message);
        }
    }

    private void notifyStateChanged(boolean isRunning) {
        if (stateChangeListener != null) {
            stateChangeListener.accept(isRunning);
        }
    }

    public CompletableFuture<Void> startAsync() {
        return CompletableFuture.runAsync(() -> {
            if (running.get() || !transitioning.compareAndSet(false, true)) {
                return;
            }
            emitLog("[System] Đang khởi động Storage Node (" + config.getRole() + ")...");

            try {
                String lanIp = NetworkIpUtils.getLocalLanIp();

                // 1. Khởi tạo hạ tầng lưu trữ và UPnP
                this.chunkStorageService = new ChunkStorageService(config);
                this.upnpService = new PortForwardingService(config);
                this.upnpService.start();

                // 2. Khởi tạo dịch vụ điều phối nếu là Master
                if (config.isMaster()) {
                    this.masterCoordinator = new MasterCoordinator(config, this::emitLog);
                    this.masterCoordinator.start(chunkStorageService, upnpService, lanIp, masterFileStorageEnabled);
                }

                // 3. Mở TCP Server nhận gói tin nhị phân
                NodePacketDispatcher dispatcher = new NodePacketDispatcher(
                        config,
                        chunkStorageService,
                        (masterCoordinator != null) ? masterCoordinator.getNodeRepository() : null,
                        (masterCoordinator != null) ? masterCoordinator.getUserRepository() : null,
                        (masterCoordinator != null) ? masterCoordinator.getItemRepository() : null,
                        upnpService,
                        this::emitLog
                );
                this.tcpServer = new BinarySocketServer(config, dispatcher, clientIp ->
                        masterCoordinator == null
                                || masterCoordinator.getFirewallRepository() == null
                                || !masterCoordinator.getFirewallRepository().isBlocked(clientIp));
                this.tcpServer.start();

                // 4. Khởi động luồng đồng bộ nếu là Slave
                if (!config.isMaster()) {
                    this.slaveCoordinator = new SlaveCoordinator(config, this::emitLog);
                    this.slaveCoordinator.start(tcpServer, upnpService);
                }

                running.set(true);
                notifyStateChanged(true);
                emitLog("[System] Storage Node đã sẵn sàng hoạt động tại " + lanIp + ":" + config.getTcpPort());
            } catch (Exception e) {
                emitLog("[Error] Khởi động thất bại: " + e.getMessage());
                cleanupResources();
                running.set(false);
                notifyStateChanged(false);
                throw new RuntimeException(e);
            } finally {
                transitioning.set(false);
            }
        });
    }

    public CompletableFuture<Void> stopAsync() {
        return CompletableFuture.runAsync(() -> {
            if (!running.get() || !transitioning.compareAndSet(false, true)) {
                return;
            }
            emitLog("[System] Đang dừng Storage Node...");
            try {
                cleanupResources();
                running.set(false);
                notifyStateChanged(false);
                emitLog("[System] Đã tắt an toàn.");
            } finally {
                transitioning.set(false);
            }
        });
    }

    public CompletableFuture<Void> restartAsync() {
        return stopAsync().thenCompose(v -> startAsync());
    }

    private void cleanupResources() {
        if (slaveCoordinator != null) {
            slaveCoordinator.close();
            slaveCoordinator = null;
        }
        if (tcpServer != null) {
            tcpServer.close();
            tcpServer = null;
        }
        if (masterCoordinator != null) {
            masterCoordinator.close();
            masterCoordinator = null;
        }
        if (upnpService != null) {
            upnpService.close();
            upnpService = null;
        }
    }

    // --- API DÀNH CHO GIAO DIỆN (SWING UI) ---

    public BinarySerializer.NodeAuthResponse linkToMaster(String masterEndpoint, String username, String password) {
        if (slaveCoordinator == null) {
            slaveCoordinator = new SlaveCoordinator(config, this::emitLog);
        }
        return slaveCoordinator.linkToMaster(masterEndpoint, username, password);
    }

    public List<NodeInfo> getClusterNodes() {
        return (masterCoordinator != null) ? masterCoordinator.getClusterNodes() : Collections.emptyList();
    }

    public ChunkStorageService getChunkStorageService() { return chunkStorageService; }
    public MasterCoordinator getMasterCoordinator() { return masterCoordinator; }
    public SlaveCoordinator getSlaveCoordinator() { return slaveCoordinator; }
    public boolean isRunning() { return running.get(); }
    public NodeConfig getConfig() { return config; }
    public String getLocalLanIp() { return NetworkIpUtils.getLocalLanIp(); }

    public String getShareBaseUrl() {
        String extIp = (upnpService != null) ? upnpService.getExternalIpAddress() : null;
        return config.resolveShareBaseUrl(extIp, getLocalLanIp());
    }

    public String getPublicTcpEndpoint() {
        String extIp = (upnpService != null) ? upnpService.getExternalIpAddress() : null;
        return config.resolvePublicTcpEndpoint(extIp);
    }

    public int getActiveConnectionsCount() {
        return (tcpServer != null) ? tcpServer.getActiveConnectionsCount() : 0;
    }
}