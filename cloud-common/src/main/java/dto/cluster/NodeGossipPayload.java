package dto.cluster;


import model.NodeInfo;
import java.util.Collections;
import java.util.List;

public record NodeGossipPayload(
        NodeInfo senderNode,
        List<NodeInfo> knownPeers,
        long clusterMetadataVersion
) {
    public NodeGossipPayload {
        knownPeers = (knownPeers == null) ? Collections.emptyList() : List.copyOf(knownPeers);
    }
}
