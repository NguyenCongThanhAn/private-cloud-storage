package service;

import config.NodeConfig;
import model.NodeInfo;
import network.cluster.SlaveSyncClient;
import network.tcp.BinarySocketServer;
import network.tunnel.EndpointParser;
import network.udp.LanDiscoveryService;
import network.udp.NetworkIpUtils;
import network.upnp.PortForwardingService;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.function.Consumer;

public class SlaveCoordinator implements AutoCloseable {

    private final NodeConfig config;
    private final Consumer<String> logger;

    private SlaveSyncClient slaveClient;
    private LanDiscoveryService discoveryService;

    public SlaveCoordinator(NodeConfig config, Consumer<String> logger) {
        this.config = config;
        this.logger = logger;
    }

    public void start(BinarySocketServer tcpServer, PortForwardingService upnpService) {
        logger.accept("[Slave] Đang khởi động dịch vụ đồng bộ và dò tìm Master...");

        this.slaveClient = new SlaveSyncClient(config, tcpServer, upnpService);
        this.slaveClient.start();

        this.discoveryService = new LanDiscoveryService(config, (packet, senderIp) -> {
            if (packet.role() == NodeInfo.NodeRole.MASTER) {
                slaveClient.onMasterDiscovered(senderIp, packet.servicePort());
                logger.accept("[LAN] Đã tự động tìm thấy Master Node tại " + senderIp + ":" + packet.servicePort());
            }
        });
        this.discoveryService.start();

        if (config.getMasterHost() == null || config.getMasterHost().isBlank()) {
            discoveryService.broadcastDiscoverRequest();
        }
    }

    public BinarySerializer.NodeAuthResponse linkToMaster(String masterEndpoint, String username, String password) {
        EndpointParser.HostPort hp = EndpointParser.parse(masterEndpoint, 9000);
        if (hp == null) {
            return new BinarySerializer.NodeAuthResponse(false, "Địa chỉ Master không hợp lệ", null, null);
        }

        try (Socket socket = config.createTcpClientSocket(hp.host(), hp.port());
             OutputStream out = socket.getOutputStream();
             InputStream in = socket.getInputStream()) {

            socket.setSoTimeout(10_000);
            String lanIp = NetworkIpUtils.getLocalLanIp();
            NodeInfo myInfo = config.toCurrentNodeInfo(lanIp, null, NodeInfo.NodeStatus.ONLINE);

            BinarySerializer.NodeAuthRequest authReq = new BinarySerializer.NodeAuthRequest(username, password, myInfo);
            PacketSender.sendNodeAuthReq(out, authReq);

            BinaryPacketCodec.BinaryFrame resFrame = BinaryPacketCodec.readFrame(in);
            if (resFrame.type() == PacketType.NODE_AUTH_RES) {
                BinarySerializer.NodeAuthResponse authRes = BinarySerializer.decodeNodeAuthRes(resFrame.payload());
                if (authRes.success()) {
                    config.saveNodeBinding(NodeInfo.NodeRole.SLAVE, hp.host(), hp.port(), authRes.clusterSecret());
                }
                return authRes;
            }
            return new BinarySerializer.NodeAuthResponse(false, "Phản hồi không hợp lệ từ Master", null, null);
        } catch (Exception e) {
            return new BinarySerializer.NodeAuthResponse(false, "Không thể kết nối tới Master: " + e.getMessage(), null, null);
        }
    }

    public SlaveSyncClient getSlaveClient() {
        return slaveClient;
    }

    @Override
    public void close() {
        if (discoveryService != null) discoveryService.close();
        if (slaveClient != null) slaveClient.close();
        logger.accept("[Slave] Đã dừng dịch vụ đồng bộ.");
    }
}
