package watcher;

import model.SyncAction;

import java.nio.file.Path;

public record FileSyncEvent(Path path, SyncAction action, String oldRelativePath) {
}
