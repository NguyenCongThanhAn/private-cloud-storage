package service;

import config.AgentConfig;
import model.SyncAction;
import network.AgentNetworkClient;
import watcher.FileSyncEvent;
import watcher.FolderWatcherService;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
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
    private final AtomicInteger activeTasks = new AtomicInteger(0);

    private volatile SyncState currentState = SyncState.IDLE;
    private BiConsumer<SyncState, String> statusListener;

    public AgentEngine(AgentConfig config) {
        this.config = config;
        this.networkClient = new AgentNetworkClient(config);

        this.syncWorkerPool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "cloud-agent-sync-worker");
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
    }

    /**
     * Khởi động lại Watcher sau khi người dùng đổi thư mục đồng bộ hoặc IP Master mới
     */
    public void restartWatcher() {
        if (watcherService != null) {
            watcherService.close();
        }
        this.watcherService = new FolderWatcherService(config.getSyncDirectory(), this::enqueueSyncTask);
        start();
    }

    private void enqueueSyncTask(FileSyncEvent event) {
        Path filePath = event.path();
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
        syncWorkerPool.shutdownNow();
    }
}
