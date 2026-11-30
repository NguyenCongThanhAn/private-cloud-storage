package dto.sync;


import model.FileMetadata;
import java.util.Collections;
import java.util.List;

public record DeltaSyncResponse(
        long currentServerTimestamp,
        List<FileMetadata> changedItems
) {
    public DeltaSyncResponse {
        changedItems = (changedItems == null) ? Collections.emptyList() : List.copyOf(changedItems);
    }
}
