package network.udp;

import config.NodeConfig;
import model.NodeInfo;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.binary.BinarySerializer;
import util.NetworkIpUtils;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.function.BiConsumer;

public class LanDiscoveryService implements AutoCloseable {

    private static final int BUFFER_SIZE = 1024;

    private final NodeConfig config;
    private final BiConsumer<DiscoveryPacket, String> onPeerDiscovered;
    private DatagramSocket socket;
    private volatile boolean running = false;
    private Thread listenerThread;

    public LanDiscoveryService(NodeConfig config, BiConsumer<DiscoveryPacket, String> onPeerDiscovered) {
        this.config = config;
        this.onPeerDiscovered = onPeerDiscovered;
    }

    public void start() {
        if (running) return;
        try {
            this.socket = new DatagramSocket(null);
            this.socket.setReuseAddress(true);
            try {
                this.socket.bind(new InetSocketAddress(config.getUdpDiscoveryPort()));
            } catch (SocketException bindEx) {
                // Fallback sang cổng ngẫu nhiên nếu cổng 8888 đang bị tiến trình khác trên cùng máy chiếm
                this.socket.bind(new InetSocketAddress(0));
                System.err.printf("[UDP Discovery] Cổng cấu hình %d đang bận; đang nghe tạm trên cổng %d, "
                                + "thiết bị khác không thể dò node này bằng broadcast tới cổng cấu hình.%n",
                        config.getUdpDiscoveryPort(), this.socket.getLocalPort());
            }
            this.socket.setBroadcast(true);
            this.running = true;

            this.listenerThread = new Thread(this::listenLoop, "udp-discovery-listener");
            this.listenerThread.setDaemon(true);
            this.listenerThread.start();

            System.out.println("[UDP Discovery] Đang lắng nghe trên cổng " + socket.getLocalPort());
        } catch (SocketException e) {
            throw new RuntimeException("Không thể khởi tạo UDP Discovery Socket", e);
        }
    }

    public int getListeningPort() {
        return socket == null ? -1 : socket.getLocalPort();
    }

    private void listenLoop() {
        byte[] receiveBuffer = new byte[BUFFER_SIZE];

        while (running && !socket.isClosed()) {
            try {
                DatagramPacket udpPacket = new DatagramPacket(receiveBuffer, receiveBuffer.length);
                socket.receive(udpPacket);

                byte[] actualData = new byte[udpPacket.getLength()];
                System.arraycopy(udpPacket.getData(), 0, actualData, 0, udpPacket.getLength());

                DiscoveryPacket packet = BinarySerializer.decodeDiscovery(actualData);
                if (!packet.isValid() || config.getNodeId().equals(packet.senderId())) {
                    continue;
                }

                String senderIp = udpPacket.getAddress().getHostAddress();
                int senderUdpPort = udpPacket.getPort();
                handleIncomingPacket(packet, senderIp, senderUdpPort);

            } catch (IOException e) {
                if (running) {
                    System.err.println("[UDP Discovery] Lỗi nhận gói tin: " + e.getMessage());
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void handleIncomingPacket(DiscoveryPacket packet, String senderIp, int senderUdpPort) {
        switch (packet.type()) {
            case DISCOVER_REQ -> {
                System.out.printf("[UDP Discovery] Nhận yêu cầu tìm kiếm từ %s (%s - %s)%n",
                        packet.senderName(), packet.senderType(), senderIp);
                sendDiscoveryResponse(senderIp, senderUdpPort);
            }
            case DISCOVER_RES, NODE_ANNOUNCE -> {
                if (onPeerDiscovered != null && packet.senderType() == DiscoveryPacket.SenderType.STORAGE_NODE) {
                    onPeerDiscovered.accept(packet, senderIp);
                }
            }
        }
    }

    private void sendDiscoveryResponse(String targetIp, int targetUdpPort) {
        try {
            String myLanIp = NetworkIpUtils.getLocalLanIp();
            NodeInfo myInfo = config.toCurrentNodeInfo(myLanIp, null, NodeInfo.NodeStatus.ONLINE);
            DiscoveryPacket responsePacket = DiscoveryPacket.createNodeResponse(myInfo);

            byte[] data = BinarySerializer.encodeDiscovery(responsePacket);
            InetAddress address = InetAddress.getByName(targetIp);
            DatagramPacket datagram = new DatagramPacket(data, data.length, address, targetUdpPort);
            socket.send(datagram);
        } catch (IOException e) {
            System.err.println("[UDP Discovery] Lỗi gửi phản hồi tới " + targetIp + ": " + e.getMessage());
        }
    }

    public void broadcastDiscoverRequest() {
        if (socket == null || socket.isClosed()) return;
        try {
            DiscoveryPacket req = new DiscoveryPacket(
                    CloudConstants.DISCOVERY_MAGIC_HEADER,
                    DiscoveryPacket.PacketType.DISCOVER_REQ,
                    DiscoveryPacket.SenderType.STORAGE_NODE,
                    config.getNodeId(),
                    config.getNodeName(),
                    config.getTcpPort(),
                    config.getRole(),
                    System.currentTimeMillis()
            );

            byte[] data = BinarySerializer.encodeDiscovery(req);
            for (InetAddress broadcastAddr : NetworkIpUtils.getBroadcastAddresses()) {
                DatagramPacket packet = new DatagramPacket(data, data.length, broadcastAddr, config.getUdpDiscoveryPort());
                socket.send(packet);
            }
            System.out.println("[UDP Discovery] Đã phát tín hiệu tìm kiếm trong mạng LAN...");
        } catch (IOException e) {
            System.err.println("[UDP Discovery] Lỗi phát Broadcast: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        running = false;
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
    }
}
