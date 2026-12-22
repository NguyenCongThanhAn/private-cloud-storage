package service;

import config.AgentConfig;
import model.SyncAction;
import network.AgentNetworkClient;
import watcher.FileSyncEvent;
import watcher.FolderWatcherService;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

public class AgentEngine implements AutoCloseable {

    public enum SyncState {
        IDLE("Đã đồng bộ xong"),
        SYNCING("Đang đồng bộ dữ liệu..."),
        PAUSED("Đã tạm dừng đồng bộ"),
        ERROR("Lỗi kết nối tới Cloud");

        private final String displayText;

        SyncState(String displayText) {
            this.displayText = displayText;
        }

        public String getDisplayText() {
            return displayText;
        }
    }

    private final AgentConfig config;
    private final AgentNetworkClient networkClient;
    private FolderWatcherService watcherService;
    private final ExecutorService syncWorkerPool;
    private final ScheduledExecutorService cloudPoller;
    private final AtomicInteger activeTasks = new AtomicInteger(0);
    private final AtomicBoolean cloudSyncRunning = new AtomicBoolean(false);
    private final ConcurrentHashMap<Path, Long> cloudAppliedPaths = new ConcurrentHashMap<>();

    private volatile SyncState currentState = SyncState.IDLE;
    private BiConsumer<SyncState, String> statusListener;
    private ScheduledFuture<?> cloudPollTask;
    private volatile boolean reconciledThisRun;

    public AgentEngine(AgentConfig config) {
        this.config = config;
        this.networkClient = new AgentNetworkClient(config);
        this.networkClient.setCloudChangeListener(this::suppressCloudAppliedPath);

        this.syncWorkerPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "cloud-agent-sync-worker");
            t.setDaemon(true);
            return t;
        });
        this.cloudPoller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cloud-agent-pull-worker");
            t.setDaemon(true);
            return t;
        });

        this.watcherService = new FolderWatcherService(config.getSyncDirectory(), this::enqueueSyncTask);
    }

    public void setStatusListener(BiConsumer<SyncState, String> statusListener) {
        this.statusListener = statusListener;
    }

    public void start() {
        try {
            networkClient.resolveMasterEndpoint();
            watcherService.start();
            updateState(SyncState.IDLE, "Đang theo dõi thư mục: " + config.getSyncDirectory());
        } catch (Exception e) {
            watcherService.start();
            updateState(SyncState.ERROR, "Chưa kết nối được Master Node. Nhấp chuột phải chọn 'Cài đặt kết nối...'");
        }
        if (cloudPollTask != null) cloudPollTask.cancel(false);
        cloudPollTask = cloudPoller.scheduleWithFixedDelay(this::synchronizeFromCloud, 0, 10, TimeUnit.SECONDS);
    }

    /**
     * Khởi động lại Watcher sau khi người dùng đổi thư mục đồng bộ hoặc IP Master mới
     */
    public void restartWatcher() {
        if (watcherService != null) {
            watcherService.close();
        }
        this.watcherService = new FolderWatcherService(config.getSyncDirectory(), this::enqueueSyncTask);
        reconciledThisRun = false;
        start();
    }

    private void enqueueSyncTask(FileSyncEvent event) {
        Path filePath = event.path();
        if (isCloudApplied(filePath)) return;
        SyncAction action = event.action();
        activeTasks.incrementAndGet();
        updateState(SyncState.SYNCING, "Đang xử lý: " + filePath.getFileName());

        syncWorkerPool.submit(() -> {
            try {
                networkClient.syncFileToCloud(filePath, action, event.oldRelativePath());
                if (activeTasks.decrementAndGet() == 0 && !watcherService.isPaused()) {
                    updateState(SyncState.IDLE, "Đã đồng bộ xong: " + filePath.getFileName());
                }
            } catch (Exception e) {
                activeTasks.decrementAndGet();
                System.err.println("[AgentEngine] Lỗi đồng bộ " + filePath.getFileName() + ": " + e.getMessage());
                updateState(SyncState.ERROR, "Lỗi đồng bộ: " + e.getMessage());
            }
        });
    }

    private void synchronizeFromCloud() {
        if (watcherService == null || watcherService.isPaused()
                || !config.isAuthenticated() || !cloudSyncRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            networkClient.pullCloudChanges(config.getSyncCursor(), this::suppressCloudAppliedPath);
            if (!reconciledThisRun) {
                networkClient.reconcileLocalFiles();
                reconciledThisRun = true;
            }
            if (activeTasks.get() == 0) {
                updateState(SyncState.IDLE, "Đã đồng bộ thay đổi Cloud và thiết bị này");
            }
        } catch (Exception e) {
            System.err.println("[AgentEngine] Không thể nhận thay đổi từ Cloud: " + e.getMessage());
            updateState(SyncState.ERROR, "Lỗi đồng bộ từ Cloud: " + e.getMessage());
        } finally {
            cloudSyncRunning.set(false);
        }
    }

    private void suppressCloudAppliedPath(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        cloudAppliedPaths.put(normalized, System.currentTimeMillis() + 30_000L);
    }

    private boolean isCloudApplied(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        long now = System.currentTimeMillis();
        cloudAppliedPaths.entrySet().removeIf(entry -> entry.getValue() < now);
        return cloudAppliedPaths.entrySet().stream()
                .anyMatch(entry -> normalized.equals(entry.getKey()) || normalized.startsWith(entry.getKey()));
    }

    public void togglePause() {
        boolean nextPause = !watcherService.isPaused();
        watcherService.setPaused(nextPause);
        if (nextPause) {
            updateState(SyncState.PAUSED, "Người dùng đã tạm dừng đồng bộ");
        } else {
            updateState(SyncState.IDLE, "Đã tiếp tục theo dõi thư mục");
        }
    }

    public boolean isPaused() {
        return watcherService != null && watcherService.isPaused();
    }

    public AgentConfig getConfig() {
        return config;
    }

    public AgentNetworkClient getNetworkClient() {
        return networkClient;
    }

    private void updateState(SyncState state, String detailMessage) {
        this.currentState = state;
        if (statusListener != null) {
            statusListener.accept(state, detailMessage);
        }
    }

    @Override
    public void close() {
        if (watcherService != null) {
            watcherService.close();
        }
        if (cloudPollTask != null) cloudPollTask.cancel(true);
        cloudPoller.shutdownNow();
        syncWorkerPool.shutdownNow();
    }
}
