package watcher;


import model.SyncAction;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class FolderWatcherService implements AutoCloseable {

    private static final int MAX_RECURSION_DEPTH = 15;
    private static final long DEBOUNCE_DELAY_MS = 1500L; // Chờ 1.5 giây sau lần sửa cuối cùng mới đồng bộ

    // Danh sách các thư mục và đuôi file tạm cần bỏ qua
    private static final Set<String> IGNORED_NAMES = Set.of(
            ".git", ".idea", ".vscode", "node_modules", ".DS_Store", "Thumbs.db", "desktop.ini"
    );

    private final Path rootDir;
    private final Consumer<FileSyncEvent> onFileEventReady;

    private WatchService watchService;
    private final Map<WatchKey, Path> keyToDirMap = new ConcurrentHashMap<>();
    private final Map<Path, ScheduledFuture<?>> pendingTasks = new ConcurrentHashMap<>();
    private final Map<Path, String> pendingMoveOrigins = new ConcurrentHashMap<>();
    private final Map<Path, Object> fileKeysByPath = new ConcurrentHashMap<>();
    private final Set<Path> knownFilePaths = ConcurrentHashMap.newKeySet();
    private final Set<Path> knownDirectories = ConcurrentHashMap.newKeySet();
    private final Map<Path, PendingMove> pendingMovePaths = new ConcurrentHashMap<>();
    private final ScheduledExecutorService debounceScheduler;

    private volatile boolean running = false;
    private volatile boolean paused = false;
    private Thread watcherThread;

    private static final class PendingMove {
        private final Object fileKey;
        private final boolean directory;
        private final long createdAtNanos;
        private ScheduledFuture<?> expiration;

        private PendingMove(Object fileKey, boolean directory) {
            this.fileKey = fileKey;
            this.directory = directory;
            this.createdAtNanos = System.nanoTime();
        }
    }

    public FolderWatcherService(Path rootDir, Consumer<FileSyncEvent> onFileEventReady) {
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.onFileEventReady = onFileEventReady;
        this.debounceScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "watcher-debounce-worker");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Khởi động luồng theo dõi thư mục gốc và toàn bộ thư mục con (tối đa 15 cấp)
     */
    public void start() {
        if (running) return;
        try {
            Files.createDirectories(rootDir);
            this.watchService = FileSystems.getDefault().newWatchService();
            registerRecursive(rootDir);

            this.running = true;
            this.watcherThread = new Thread(this::watchLoop, "folder-watcher-thread");
            this.watcherThread.setDaemon(true);
            this.watcherThread.start();

            System.out.println("[Watcher] Đang theo dõi thư mục: " + rootDir + " (Độ sâu tối đa: " + MAX_RECURSION_DEPTH + " cấp)");
        } catch (IOException e) {
            throw new RuntimeException("Không thể khởi tạo WatchService cho thư mục: " + rootDir, e);
        }
    }

    /**
     * Đăng ký đệ quy các thư mục con với giới hạn độ sâu MAX_RECURSION_DEPTH và không đi theo Symlink
     */
    private void registerRecursive(Path startDir) throws IOException {
        Files.walkFileTree(startDir, EnumSet.noneOf(FileVisitOption.class), MAX_RECURSION_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (shouldIgnore(dir)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                rememberFileKey(dir, attrs);
                Path normalized = dir.toAbsolutePath().normalize();
                knownFilePaths.add(normalized);
                knownDirectories.add(normalized);
                registerSingleDirectory(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                rememberFileKey(file, attrs);
                knownFilePaths.add(file.toAbsolutePath().normalize());
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.SKIP_SUBTREE;
            }
        });
    }

    private void registerSingleDirectory(Path dir) throws IOException {
        WatchKey key = dir.register(
                watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE
        );
        keyToDirMap.put(key, dir);
    }

    private void watchLoop() {
        while (running) {
            WatchKey key;
            try {
                // Luồng ngủ đông hoàn toàn (0% CPU) cho đến khi có sự kiện từ hệ điều hành
                key = watchService.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                if (running) {
                    System.err.println("[Watcher] Lỗi nhận sự kiện WatchService: " + e.getMessage());
                }
                break;
            }

            Path parentDir = keyToDirMap.get(key);
            if (parentDir == null) {
                key.reset();
                continue;
            }

            for (WatchEvent<?> event : key.pollEvents()) {
                WatchEvent.Kind<?> kind = event.kind();
                if (kind == StandardWatchEventKinds.OVERFLOW) {
                    continue;
                }

                @SuppressWarnings("unchecked")
                WatchEvent<Path> pathEvent = (WatchEvent<Path>) event;
                Path childPath = parentDir.resolve(pathEvent.context()).normalize();

                if (shouldIgnore(childPath)) {
                    continue;
                }

                String oldRelativePath = null;
                if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
                    rememberPendingMove(childPath);
                } else if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
                    oldRelativePath = findMovedFromPath(childPath);
                }

                // Nếu vừa tạo thư mục mới -> Đăng ký theo dõi đệ quy thư mục đó nếu chưa vượt quá 15 cấp
                if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                    int depth = rootDir.relativize(childPath).getNameCount();
                    if (depth <= MAX_RECURSION_DEPTH) {
                        try {
                            registerRecursive(childPath);
                        } catch (IOException ignored) {
                        }
                    }
                }

                if (!paused && kind != StandardWatchEventKinds.ENTRY_DELETE) {
                    SyncAction action = mapEventKindToSyncAction(kind);
                    if (oldRelativePath != null) {
                        action = SyncAction.RENAME_OR_MOVE;
                    }
                    scheduleDebouncedEvent(childPath, action, oldRelativePath);
                }
            }

            boolean valid = key.reset();
            if (!valid) {
                keyToDirMap.remove(key);
                if (keyToDirMap.isEmpty()) {
                    break;
                }
            }
        }
    }

    /**
     * Gom nhóm các sự kiện liên tiếp trên cùng một đường dẫn để chờ thao tác ghi hoàn tất.
     */
    private void scheduleDebouncedEvent(Path filePath, SyncAction action, String oldRelativePath) {
        if (oldRelativePath != null) {
            pendingMoveOrigins.put(filePath, oldRelativePath);
        } else {
            oldRelativePath = pendingMoveOrigins.get(filePath);
        }
        if (oldRelativePath != null) {
            action = SyncAction.RENAME_OR_MOVE;
        }
        SyncAction scheduledAction = action;
        String scheduledOldRelativePath = oldRelativePath;
        ScheduledFuture<?> existingTask = pendingTasks.get(filePath);
        if (existingTask != null && !existingTask.isDone()) {
            existingTask.cancel(false);
        }

        ScheduledFuture<?> newTask = debounceScheduler.schedule(() -> {
            pendingTasks.remove(filePath);

            if (scheduledAction != SyncAction.DELETE && !Files.exists(filePath)) {
                pendingMoveOrigins.remove(filePath);
                System.out.println("[Watcher] Bỏ qua tệp đã bị di chuyển hoặc xóa trước khi đồng bộ: " + filePath);
                return;
            }

            // Kiểm tra xem file còn đang bị tiến trình khác khóa ghi (file lock) hay không
            if (scheduledAction != SyncAction.DELETE && !Files.isDirectory(filePath)) {
                if (!isFileReady(filePath)) {
                    // Nếu file vẫn đang được copy/ghi dở -> Hoãn thêm 1.5 giây nữa
                    scheduleDebouncedEvent(filePath, scheduledAction, scheduledOldRelativePath);
                    return;
                }
            }

            if (onFileEventReady != null) {
                onFileEventReady.accept(new FileSyncEvent(filePath, scheduledAction, scheduledOldRelativePath));
            }
            pendingMoveOrigins.remove(filePath);
        }, DEBOUNCE_DELAY_MS, TimeUnit.MILLISECONDS);

        pendingTasks.put(filePath, newTask);
    }

    private void rememberFileKey(Path path, BasicFileAttributes attributes) {
        Object fileKey = attributes.fileKey();
        if (fileKey == null) {
            return;
        }
        Path normalized = path.toAbsolutePath().normalize();
        fileKeysByPath.put(normalized, fileKey);
    }

    private void rememberPendingMove(Path deletedPath) {
        Path normalized = deletedPath.toAbsolutePath().normalize();
        knownFilePaths.remove(normalized);
        Object fileKey = fileKeysByPath.remove(normalized);
        boolean directory = knownDirectories.remove(normalized);
        PendingMove pendingMove = new PendingMove(fileKey, directory);
        PendingMove replaced = pendingMovePaths.put(normalized, pendingMove);
        if (replaced != null && replaced.expiration != null) {
            replaced.expiration.cancel(false);
        }
        ScheduledFuture<?> expiration = debounceScheduler.schedule(() -> {
            if (pendingMovePaths.remove(normalized, pendingMove) && !paused && onFileEventReady != null) {
                onFileEventReady.accept(new FileSyncEvent(normalized, SyncAction.DELETE, null));
            }
        }, 2500, TimeUnit.MILLISECONDS);
        pendingMove.expiration = expiration;
    }

    private String findMovedFromPath(Path createdPath) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(createdPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Object fileKey = attributes.fileKey();
            boolean directory = attributes.isDirectory();
            rememberFileKey(createdPath, attributes);
            Path normalizedCreatedPath = createdPath.toAbsolutePath().normalize();
            knownFilePaths.add(normalizedCreatedPath);
            if (directory) knownDirectories.add(normalizedCreatedPath);
            Path oldPath = pendingMovePaths.entrySet().stream()
                    .filter(entry -> entry.getValue().directory == directory)
                    .filter(entry -> fileKey != null && fileKey.equals(entry.getValue().fileKey))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
            if (oldPath == null) {
                long fallbackWindowNanos = TimeUnit.MILLISECONDS.toNanos(2500);
                var possibleMoves = pendingMovePaths.entrySet().stream()
                        .filter(entry -> entry.getValue().directory == directory)
                        .filter(entry -> System.nanoTime() - entry.getValue().createdAtNanos <= fallbackWindowNanos)
                        .toList();
                if (possibleMoves.size() == 1) {
                    oldPath = possibleMoves.get(0).getKey();
                }
            }
            if (oldPath == null) {
                return null;
            }
            PendingMove pendingMove = pendingMovePaths.remove(oldPath);
            if (pendingMove != null && pendingMove.expiration != null) {
                pendingMove.expiration.cancel(false);
            }
            if (oldPath.equals(createdPath)) {
                return null;
            }
            if (directory) {
                clearKnownSubtree(oldPath);
            }
            return rootDir.relativize(oldPath).toString().replace('\\', '/');
        } catch (IOException e) {
            return null;
        }
    }

    private void clearKnownSubtree(Path movedFromPath) {
        knownFilePaths.removeIf(path -> path.startsWith(movedFromPath));
        knownDirectories.removeIf(path -> path.startsWith(movedFromPath));
        fileKeysByPath.keySet().removeIf(path -> path.startsWith(movedFromPath));
        pendingMovePaths.forEach((path, move) -> {
            if (path.startsWith(movedFromPath) && pendingMovePaths.remove(path, move)
                    && move.expiration != null) {
                move.expiration.cancel(false);
            }
        });
    }

    /**
     * Kiểm tra kích thước file ổn định trong 200ms để chắc chắn tiến trình copy/lưu file đã hoàn tất
     */
    private boolean isFileReady(Path filePath) {
        try {
            long size1 = Files.size(filePath);
            Thread.sleep(200);
            long size2 = Files.size(filePath);
            return size1 == size2 && Files.isReadable(filePath);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean shouldIgnore(Path path) {
        if (path == null || path.getFileName() == null) return true;
        String name = path.getFileName().toString();
        // Bỏ qua file tạm của Microsoft Office (~$...) hoặc file tải dở (.tmp, .crdownload, .part)
        return IGNORED_NAMES.contains(name)
                || name.startsWith("~$")
                || name.endsWith(".tmp")
                || name.endsWith(".crdownload")
                || name.endsWith(".part");
    }

    private SyncAction mapEventKindToSyncAction(WatchEvent.Kind<?> kind) {
        if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
            return SyncAction.CREATE;
        } else if (kind == StandardWatchEventKinds.ENTRY_MODIFY) {
            return SyncAction.UPDATE;
        } else {
            return SyncAction.DELETE;
        }
    }

    // --- Điều khiển Tạm dừng / Tiếp tục từ nút bấm trên System Tray ---
    public void setPaused(boolean paused) {
        this.paused = paused;
        System.out.println("[Watcher] Trạng thái theo dõi: " + (paused ? "TẠM DỪNG" : "ĐANG HOẠT ĐỘNG"));
    }

    public boolean isPaused() {
        return paused;
    }

    @Override
    public void close() {
        running = false;
        debounceScheduler.shutdownNow();
        try {
            if (watchService != null) {
                watchService.close();
            }
        } catch (IOException ignored) {
        }
    }
}
