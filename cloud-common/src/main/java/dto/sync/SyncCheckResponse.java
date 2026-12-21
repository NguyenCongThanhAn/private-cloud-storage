package dto.sync;


import model.NodeInfo;
import model.SyncAction;

import java.util.Collections;
import java.util.List;

public record SyncCheckResponse(
        SyncAction requiredAction,
        String itemId,
        int targetVersion,
        NodeInfo targetNode,
        List<Integer> missingChunkIndexes,
        String uploadAuthorization
) {
    public SyncCheckResponse(
            SyncAction requiredAction,
            String itemId,
            int targetVersion,
            NodeInfo targetNode,
            List<Integer> missingChunkIndexes
    ) {
        this(requiredAction, itemId, targetVersion, targetNode, missingChunkIndexes, null);
    }

    public SyncCheckResponse {
        missingChunkIndexes = (missingChunkIndexes == null) ? Collections.emptyList() : List.copyOf(missingChunkIndexes);
    }
}
