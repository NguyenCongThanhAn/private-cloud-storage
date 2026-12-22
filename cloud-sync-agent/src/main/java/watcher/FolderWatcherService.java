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
import java.util.function.BiConsumer;

public class FolderWatcherService implements AutoCloseable {

    private static final int MAX_RECURSION_DEPTH = 15;
    private static final long DEBOUNCE_DELAY_MS = 1500L; // Chờ 1.5 giây sau lần sửa cuối cùng mới đồng bộ

    // Danh sách các thư mục và đuôi file tạm cần bỏ qua
    private static final Set<String> IGNORED_NAMES = Set.of(
            ".git", ".idea", ".vscode", "node_modules", ".DS_Store", "Thumbs.db", "desktop.ini"
    );

    private final Path rootDir;
    private final BiConsumer<Path, SyncAction> onFileEventReady; // Callback báo cho AgentEngine xử lý đồng bộ

    private WatchService watchService;
    private final Map<WatchKey, Path> keyToDirMap = new ConcurrentHashMap<>();
    private final Map<Path, ScheduledFuture<?>> pendingTasks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService debounceScheduler;

    private volatile boolean running = false;
    private volatile boolean paused = false;
    private Thread watcherThread;

    public FolderWatcherService(Path rootDir, BiConsumer<Path, SyncAction> onFileEventReady) {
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
                registerSingleDirectory(dir);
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

                if (!paused) {
                    SyncAction action = mapEventKindToSyncAction(kind);
                    scheduleDebouncedEvent(childPath, action);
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
     * Gom nhóm các sự kiện liên tiếp trên cùng 1 file và chờ 1.5 giây để file ghi xong hoàn toàn
     */
    private void scheduleDebouncedEvent(Path filePath, SyncAction action) {
        ScheduledFuture<?> existingTask = pendingTasks.get(filePath);
        if (existingTask != null && !existingTask.isDone()) {
            existingTask.cancel(false);
        }

        ScheduledFuture<?> newTask = debounceScheduler.schedule(() -> {
            pendingTasks.remove(filePath);

            if (action != SyncAction.DELETE && !Files.exists(filePath)) {
                System.out.println("[Watcher] Bỏ qua tệp đã bị di chuyển hoặc xóa trước khi đồng bộ: " + filePath);
                return;
            }

            // Kiểm tra xem file còn đang bị tiến trình khác khóa ghi (file lock) hay không
            if (action != SyncAction.DELETE && !Files.isDirectory(filePath)) {
                if (!isFileReady(filePath)) {
                    // Nếu file vẫn đang được copy/ghi dở -> Hoãn thêm 1.5 giây nữa
                    scheduleDebouncedEvent(filePath, action);
                    return;
                }
            }

            if (onFileEventReady != null) {
                onFileEventReady.accept(filePath, action);
            }
        }, DEBOUNCE_DELAY_MS, TimeUnit.MILLISECONDS);

        pendingTasks.put(filePath, newTask);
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
