package network.tcp;


import config.NodeConfig;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import util.TlsContextFactory;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

public class BinarySocketServer implements AutoCloseable {

    private final NodeConfig config;
    private final PacketDispatcher dispatcher;
    private final Predicate<String> firewallCheck; // Kiểm tra IP có bị chặn trước khi nhận kết nối
    private final ExecutorService connectionPool;
    private final AtomicInteger activeConnections = new AtomicInteger(0);

    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private Thread acceptThread;

    public BinarySocketServer(NodeConfig config, PacketDispatcher dispatcher, Predicate<String> firewallCheck) {
        this.config = config;
        this.dispatcher = dispatcher;
        this.firewallCheck = firewallCheck;
        // Dùng CachedThreadPool (hoặc VirtualThreadPerTaskExecutor nếu dùng Java 21+)
        this.connectionPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        if (running) return;
        try {
            this.serverSocket = config.isTlsEnabled()
                    ? TlsContextFactory.createServerSocket(config.getTcpPort(),
                            config.getTlsKeyStorePath(), config.getTlsKeyStorePassword())
                    : new ServerSocket(config.getTcpPort());
            this.running = true;

            this.acceptThread = new Thread(this::acceptLoop, "tcp-binary-acceptor");
            this.acceptThread.start();

            System.out.println("[TCP Server] Đang lắng nghe kết nối nhị phân tại cổng " + config.getTcpPort());
        } catch (IOException e) {
            throw new RuntimeException("Không thể mở cổng TCP Server: " + config.getTcpPort(), e);
        }
    }

    private void acceptLoop() {
        while (running && !serverSocket.isClosed()) {
            try {
                Socket clientSocket = serverSocket.accept();
                String clientIp = clientSocket.getInetAddress().getHostAddress();

                // Kiểm tra tường lửa (Firewall Rules) ngay tại tầng Socket
                boolean allowed;
                try {
                    allowed = firewallCheck == null || firewallCheck.test(clientIp);
                } catch (RuntimeException e) {
                    System.err.println("[Firewall] Không thể kiểm tra rule cho " + clientIp
                            + "; từ chối kết nối an toàn: " + e.getMessage());
                    allowed = false;
                }
                if (!allowed) {
                    System.err.println("[Firewall] Chặn kết nối trái phép từ IP: " + clientIp);
                    clientSocket.close();
                    continue;
                }

                activeConnections.incrementAndGet();
                connectionPool.submit(() -> {
                    try {
                        new ClientConnectionHandler(clientSocket, dispatcher).run();
                    } finally {
                        activeConnections.decrementAndGet();
                    }
                });

            } catch (IOException e) {
                if (running) {
                    System.err.println("[TCP Server] Lỗi chấp nhận kết nối: " + e.getMessage());
                }
            }
        }
    }

    public int getActiveConnectionsCount() {
        return activeConnections.get();
    }

    @Override
    public void close() {
        running = false;
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        connectionPool.shutdownNow();
    }
}
