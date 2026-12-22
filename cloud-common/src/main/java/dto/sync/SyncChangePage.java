package dto.sync;

import java.util.List;

public record SyncChangePage(long nextCursor, List<SyncChange> changes) {
    public SyncChangePage {
        changes = changes == null ? List.of() : List.copyOf(changes);
    }
}
