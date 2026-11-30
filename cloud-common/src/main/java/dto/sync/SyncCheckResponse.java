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
        List<Integer> missingChunkIndexes
) {
    public SyncCheckResponse {
        missingChunkIndexes = (missingChunkIndexes == null) ? Collections.emptyList() : List.copyOf(missingChunkIndexes);
    }
}
