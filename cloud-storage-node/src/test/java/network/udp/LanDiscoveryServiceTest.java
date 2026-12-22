package network.udp;

import config.NodeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import protocol.DiscoveryPacket;
import protocol.binary.BinarySerializer;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanDiscoveryServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void respondsToAgentDiscoveryRequestWithMasterTcpEndpoint() throws Exception {
        int udpPort;
        try (DatagramSocket portProbe = new DatagramSocket(0)) {
            udpPort = portProbe.getLocalPort();
        }
        Path configDir = Files.createDirectories(tempDir.resolve("master"));
        Files.writeString(configDir.resolve("node.properties"), """
                node.id=test-master-id
                node.name=test-master
                node.role=MASTER
                node.tcp.port=19000
                node.udp.port=%d
                """.formatted(udpPort));
        NodeConfig config = NodeConfig.loadOrCreate(configDir.toString());

        try (LanDiscoveryService discovery = new LanDiscoveryService(config, null);
             DatagramSocket agentSocket = new DatagramSocket()) {
            discovery.start();
            agentSocket.setSoTimeout(2000);
            byte[] request = BinarySerializer.encodeDiscovery(
                    DiscoveryPacket.createAgentRequest("test-agent", "test-agent"));
            agentSocket.send(new DatagramPacket(
                    request, request.length, InetAddress.getLoopbackAddress(), udpPort));

            byte[] responseBuffer = new byte[1024];
            DatagramPacket response = new DatagramPacket(responseBuffer, responseBuffer.length);
            agentSocket.receive(response);
            byte[] responseBytes = new byte[response.getLength()];
            System.arraycopy(response.getData(), 0, responseBytes, 0, response.getLength());
            DiscoveryPacket packet = BinarySerializer.decodeDiscovery(responseBytes);

            assertTrue(packet.isValid());
            assertEquals(DiscoveryPacket.PacketType.DISCOVER_RES, packet.type());
            assertEquals(DiscoveryPacket.SenderType.STORAGE_NODE, packet.senderType());
            assertEquals("test-master-id", packet.senderId());
            assertEquals(19000, packet.servicePort());
            assertEquals(udpPort, discovery.getListeningPort());
        }
    }
}
