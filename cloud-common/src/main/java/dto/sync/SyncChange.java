package dto.sync;

import model.FileMetadata;

public record SyncChange(long sequence, String action, FileMetadata metadata) {
}
