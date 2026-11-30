package dto.sync;


import model.FileVersionInfo;
import java.util.Collections;
import java.util.List;

public record FileHistoryResponse(
        String itemId,
        String itemName,
        List<FileVersionInfo> versions
) {
    public FileHistoryResponse {
        versions = (versions == null) ? Collections.emptyList() : List.copyOf(versions);
    }
}
