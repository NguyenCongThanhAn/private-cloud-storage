package dto.cluster;


import model.FileMetadata;
import java.util.Collections;
import java.util.List;

public record NodeDeltaSyncResponse(
        long latestMetadataVersion,
        List<FileMetadata> changedFiles
) {
    public NodeDeltaSyncResponse {
        changedFiles = (changedFiles == null) ? Collections.emptyList() : List.copyOf(changedFiles);
    }
}
