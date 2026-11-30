package protocol;


import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import model.NodeInfo;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DiscoveryPacket(
        String magicHeader,      // Luôn là CloudConstants.DISCOVERY_MAGIC_HEADER để lọc gói tin rác
        PacketType type,         // Loại gói tin: Ai đang hỏi hay ai đang trả lời
        SenderType senderType,   // Người gửi là Agent hay Storage Node
        String senderId,         // deviceId (nếu là Agent) hoặc nodeId (nếu là Storage Node)
        String senderName,       // Tên máy tính hiển thị
        int servicePort,         // Cổng HTTP/API đang mở của Storage Node (0 nếu là Agent)
        NodeInfo.NodeRole role,  // Vai trò của Node (PRIMARY, REPLICA, PEER - null nếu là Agent)
        long timestamp           // Thời điểm gửi gói tin
) {
    public enum PacketType {
        DISCOVER_REQ,   // Gửi broadcast để tìm các Node đang hoạt động trong LAN
        DISCOVER_RES,  // Node phản hồi lại thông tin kết nối của mình
        NODE_ANNOUNCE       // Node chủ động thông báo khi vừa khởi động hoặc sắp tắt
    }

    public enum SenderType {
        AGENT,
        STORAGE_NODE
    }

    /**
     * Hàm tạo nhanh gói tin dò tìm từ phía Agent
     */
    public static DiscoveryPacket createAgentRequest(String deviceId, String deviceName) {
        return new DiscoveryPacket(
                CloudConstants.DISCOVERY_MAGIC_HEADER,
                PacketType.DISCOVER_REQ,
                SenderType.AGENT,
                deviceId,
                deviceName,
                0,
                null,
                System.currentTimeMillis()
        );
    }

    /**
     * Hàm tạo nhanh gói tin phản hồi từ phía Storage Node
     */
    public static DiscoveryPacket createNodeResponse(NodeInfo nodeInfo) {
        return new DiscoveryPacket(
                CloudConstants.DISCOVERY_MAGIC_HEADER,
                PacketType.DISCOVER_RES,
                SenderType.STORAGE_NODE,
                nodeInfo.nodeId(),
                nodeInfo.nodeName(),
                nodeInfo.port(),
                nodeInfo.role(),
                System.currentTimeMillis()
        );
    }

    /**
     * Kiểm tra gói tin UDP nhận được có đúng là của hệ thống mình hay không
     */
    @JsonIgnore
    public boolean isValid() {
        return CloudConstants.DISCOVERY_MAGIC_HEADER.equals(magicHeader) && type != null && senderId != null;
    }
}
