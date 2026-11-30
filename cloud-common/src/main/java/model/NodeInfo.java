package model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record NodeInfo(
        String nodeId,
        String nodeName,
        String lanIpAddress, // IP nội bộ (ưu tiên dùng khi 2 Node cùng mạng LAN)
        String publicEndpoint, // IP Public hoặc Domain (dùng khi 2 Node khác mạng qua Internet)
        int port,
        long totalCapacity,
        long freeSpace,
        NodeStatus status,
        NodeRole role, // Vai trò của Node trong mạng lưới
        long lastHeartbeat) {

    public enum NodeStatus {
        ONLINE, OFFLINE, FULL, SYNCING
    }

    public enum NodeRole {
        MASTER, // Node chính: giữ DB, chạy Web UI, quản lý user/link chia sẻ & điều phối
        SLAVE   // Node phụ thuộc: kết nối vào Master, đóng góp ổ cứng chứa chunk & nhận bản sao
    }

    @JsonIgnore
    public boolean isAvailableForReplication(long requiredBytes) {
        return (status == NodeStatus.ONLINE || status == NodeStatus.SYNCING)
                && freeSpace >= requiredBytes;
    }
}
