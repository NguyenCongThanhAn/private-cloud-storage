package network.cluster;

import config.NodeConfig;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.node.NodeHeartbeatRequest;
import model.NodeInfo;
import network.tcp.BinarySocketServer;
import network.tunnel.EndpointParser;
import network.upnp.PortForwardingService;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import util.NetworkIpUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public class SlaveSyncClient implements AutoCloseable {

    private final NodeConfig config;
    private final BinarySocketServer localTcpServer;
    private final PortForwardingService upnpService;
    private final ScheduledExecutorService scheduler;

    private final AtomicReference<String> targetMasterIp = new AtomicReference<>();
    private final AtomicReference<Integer> targetMasterPort = new AtomicReference<>();
    private final AtomicBoolean connectedToMaster = new AtomicBoolean(false);
    private final AtomicLong lastSuccessfulHeartbeat = new AtomicLong(0L);
    private volatile boolean running = false;

    public SlaveSyncClient(NodeConfig config, BinarySocketServer localTcpServer, PortForwardingService upnpService) {
        this.config = config;
        this.localTcpServer = localTcpServer;
        this.upnpService = upnpService;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "slave-heartbeat-worker");
            t.setDaemon(true);
            return t;
        });

        EndpointParser.HostPort masterEp = EndpointParser.parse(config.getMasterHost(), config.getMasterTcpPort());
        if (masterEp != null) {
            this.targetMasterIp.set(masterEp.host());
            this.targetMasterPort.set(masterEp.port());
        }
    }

    public void onMasterDiscovered(String ip, int port) {
        if (targetMasterIp.get() == null) {
            System.out.println("[Cluster] Tự động phát hiện Master Node tại " + ip + ":" + port);
            this.targetMasterIp.set(ip);
            this.targetMasterPort.set(port);
        }
    }

    public void start() {
        if (config.isMaster() || running) {
            return;
        }
        this.running = true;

        this.scheduler.scheduleAtFixedRate(
                this::sendHeartbeatCycle,
                1_000L,
                CloudConstants.HEARTBEAT_INTERVAL_MS,
                TimeUnit.MILLISECONDS
        );
    }

    private void sendHeartbeatCycle() {
        String masterIp = targetMasterIp.get();
        Integer masterPort = targetMasterPort.get();

        if (masterIp == null || masterPort == null) {
            connectedToMaster.set(false);
            System.out.println("[Cluster] Đang chờ tìm thấy Master Node trong mạng LAN hoặc cấu hình...");
            return;
        }

        try (Socket socket = config.createTcpClientSocket(masterIp, masterPort);
             OutputStream out = socket.getOutputStream();
             InputStream in = socket.getInputStream()) {

            socket.setSoTimeout(10_000);

            String lanIp = NetworkIpUtils.getLocalLanIp();
            String pubIp = upnpService != null ? upnpService.getExternalIpAddress() : null;
            String publicEndpoint = config.resolvePublicTcpEndpoint(pubIp);
            NodeInfo myInfo = config.toCurrentNodeInfo(lanIp, publicEndpoint, NodeInfo.NodeStatus.ONLINE);

            HandshakeRequest hsReq = new HandshakeRequest(
                    CloudConstants.PROTOCOL_VERSION,
                    DiscoveryPacket.SenderType.STORAGE_NODE,
                    config.getNodeId(),
                    config.getNodeName(),
                    config.getClusterSecret(),
                    myInfo
            );
            PacketSender.sendHandshakeReq(out, hsReq);

            BinaryPacketCodec.BinaryFrame hsFrame = BinaryPacketCodec.readFrame(in);
            if (hsFrame.type() == PacketType.ERROR) {
                connectedToMaster.set(false);
                System.err.println("[Cluster] Master từ chối kết nối Slave (Kiểm tra lại cluster.secret).");
                return;
            }

            HandshakeResponse hsRes = BinarySerializer.decodeHandshakeRes(hsFrame.payload());
            if (!hsRes.accepted()) {
                connectedToMaster.set(false);
                System.err.println("[Cluster] Handshake không được Master chấp nhận.");
                return;
            }

            NodeHeartbeatRequest hbReq = new NodeHeartbeatRequest(
                    myInfo,
                    localTcpServer != null ? localTcpServer.getActiveConnectionsCount() : 0
            );
            PacketSender.sendHeartbeat(out, hbReq);

            BinaryPacketCodec.BinaryFrame pongFrame = BinaryPacketCodec.readFrame(in);
            if (pongFrame.type() == PacketType.PONG) {
                connectedToMaster.set(true);
                lastSuccessfulHeartbeat.set(System.currentTimeMillis());
                System.out.printf("[Cluster] Đã gửi Heartbeat tới Master (%s:%d) - Trống: %.2f GB%n",
                        masterIp, masterPort, myInfo.freeSpace() / (1024.0 * 1024.0 * 1024.0));
            }

        } catch (IOException e) {
            connectedToMaster.set(false);
            System.err.println("[Cluster] Mất kết nối tới Master (" + masterIp + ":" + masterPort + "): " + e.getMessage());
        }
    }

    public boolean isConnectedToMaster() {
        return connectedToMaster.get();
    }

    public long getLastSuccessfulHeartbeat() {
        return lastSuccessfulHeartbeat.get();
    }

    public String getTargetMasterEndpoint() {
        String ip = targetMasterIp.get();
        Integer port = targetMasterPort.get();
        return (ip != null && port != null) ? (ip + ":" + port) : "Chưa kết nối";
    }

    @Override
    public void close() {
        running = false;
        connectedToMaster.set(false);
        scheduler.shutdownNow();
    }
}
