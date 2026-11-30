package dto.handshake;


import model.NodeInfo;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;

public record HandshakeRequest(
        String protocolVersion,
        DiscoveryPacket.SenderType senderType,
        String senderId,
        String senderName,
        String authToken,
        NodeInfo nodeInfo // Có dữ liệu nếu senderType == STORAGE_NODE, null nếu là AGENT
) {
    public HandshakeRequest {
        if (protocolVersion == null || protocolVersion.isBlank()) {
            protocolVersion = CloudConstants.PROTOCOL_VERSION;
        }
    }
}
