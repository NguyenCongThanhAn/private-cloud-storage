package dto.node;


import model.NodeInfo;

public record NodeHeartbeatRequest(
        NodeInfo nodeInfo,
        int activeConnections
) {}
