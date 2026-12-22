
import config.AgentConfig;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.UserProfileResponse;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import model.AccountTier;
import model.NodeInfo;
import model.SyncAction;
import model.UserRole;
import network.AgentNetworkClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import service.AgentEngine;
import service.AgentSyncState;
import watcher.FileSyncEvent;
import watcher.FolderWatcherService;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AgentSyncFlowTest {

    @TempDir
    Path tempRoot;

    @Test
    void syncManifestMovesFolderPathsAndPersistsItemIdentity() {
        Path appDir = tempRoot.resolve("manifest-test");
        AgentSyncState state = new AgentSyncState(appDir);
        state.record("old-folder", "folder-id", null, true);
        state.record("old-folder/test.txt", "file-id", "hash", 3, false);

        state.movePathPrefix("old-folder", "new-folder");

        assertNull(state.find("old-folder"));
        assertEquals("/new-folder", state.findByItemId("folder-id").relativePath());
        assertEquals("file-id", state.find("/new-folder/test.txt").itemId());
        assertEquals(3, state.find("/new-folder/test.txt").versionNumber());

        AgentSyncState reloaded = new AgentSyncState(appDir);
        assertEquals("file-id", reloaded.find("/new-folder/test.txt").itemId());
    }

    @Test
    void testAgentConfigSaveAndHardwareId() {
        Path appDir = tempRoot.resolve("agent-config-test");
        Path syncDir = tempRoot.resolve("MyPrivateCloud");

        AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());

        assertNotNull(config.getDeviceId(), "DeviceId phải được sinh tự động từ HardwareIdUtil");
        assertFalse(config.getDeviceId().isBlank());
        assertFalse(config.isSetupCompleted());

        config.saveSettings(syncDir, "127.0.0.1:8080", "test-jwt-token-123");

        assertTrue(config.isSetupCompleted());
        assertTrue(Files.exists(syncDir), "Thư mục sync phải được tạo sau khi saveSettings");
        assertEquals("127.0.0.1:8080", config.getMasterEndpoint());
        assertEquals("test-jwt-token-123", config.getAuthToken());

        // Nạp lại từ ổ cứng để kiểm tra tính bền vững
        AgentConfig reloaded = AgentConfig.loadOrCreate(appDir.toString());
        assertEquals(config.getDeviceId(), reloaded.getDeviceId());
        assertEquals("test-jwt-token-123", reloaded.getAuthToken());
        assertTrue(reloaded.isSetupCompleted());
    }

    @Test
    void testAgentLoginAndGetToken() throws Exception {
        Path appDir = tempRoot.resolve("agent-login-test");
        Path syncDir = tempRoot.resolve("SyncLogin");

        try (ServerSocket mockMaster = new ServerSocket(0)) {
            int port = mockMaster.getLocalPort();

            AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());
            config.saveSettings(syncDir, "127.0.0.1:" + port, "");
            AgentNetworkClient client = new AgentNetworkClient(config);

            // Chạy Mock Master Server trên luồng phụ
            CompletableFuture<LoginRequest> receivedReqFuture = CompletableFuture.supplyAsync(() -> {
                try (Socket s = mockMaster.accept(); InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream()) {

                    BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(in);
                    assertEquals(PacketType.AGENT_AUTH_REQ, frame.type());
                    LoginRequest req = BinarySerializer.decodeLoginReq(frame.payload());

                    UserProfileResponse profile = new UserProfileResponse(
                            "u-01", req.username(), "test@cloud.local",
                            UserRole.USER, AccountTier.PREMIUM,
                            10_000_000_000L, 1024L, false
                    );
                    AuthResponse res = new AuthResponse("valid-device-token-999", "refresh-999", false, profile);
                    PacketSender.sendAgentAuthRes(out, res);
                    return req;
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            String token = client.loginAndGetToken("nguyen_van_a", "secret123", config.getDeviceId(), config.getDeviceName());
            LoginRequest capturedReq = receivedReqFuture.get(5, TimeUnit.SECONDS);

            assertEquals("valid-device-token-999", token);
            assertEquals("nguyen_van_a", capturedReq.username());
            assertEquals(config.getDeviceId(), capturedReq.deviceId());
        }
    }

    @Test
    void testFullFileSyncUploadFlow() throws Exception {
        Path appDir = tempRoot.resolve("agent-sync-test");
        Path syncDir = tempRoot.resolve("SyncFiles");
        Files.createDirectories(syncDir);

        String sampleContent = "Xin chào Private Cloud! Đây là dữ liệu kiểm thử đồng bộ nhị phân.";
        Path testFile = syncDir.resolve("tai_lieu_test.txt");
        Files.writeString(testFile, sampleContent, StandardCharsets.UTF_8);

        try (ServerSocket mockNode = new ServerSocket(0)) {
            int port = mockNode.getLocalPort();

            AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());
            config.saveSettings(syncDir, "127.0.0.1:" + port, "token-sync-ok");
            AgentNetworkClient client = new AgentNetworkClient(config);

            ByteArrayOutputStream uploadedFileBuffer = new ByteArrayOutputStream();

            // Giả lập Master + Storage Node xử lý SyncCheck, ChunkUpload và metadata commit.
            CompletableFuture<Void> serverTask = CompletableFuture.runAsync(() -> {
                try {
                    // --- Kết nối 1: Handshake + SYNC_CHECK_REQ ---
                    try (Socket s1 = mockNode.accept(); InputStream in1 = s1.getInputStream(); OutputStream out1 = s1.getOutputStream()) {

                        handleMockHandshake(in1, out1, "token-sync-ok");

                        BinaryPacketCodec.BinaryFrame syncFrame = BinaryPacketCodec.readFrame(in1);
                        assertEquals(PacketType.SYNC_CHECK_REQ, syncFrame.type());
                        SyncCheckRequest syncReq = BinarySerializer.decodeSyncCheckReq(syncFrame.payload());
                        assertEquals("tai_lieu_test.txt", syncReq.fileMetadata().itemName());

                        NodeInfo targetNode = new NodeInfo(
                                "node-master-1", "MasterNode", "127.0.0.1", "127.0.0.1:" + port,
                                port, 100_000_000L, 90_000_000L,
                                NodeInfo.NodeStatus.ONLINE, NodeInfo.NodeRole.MASTER, System.currentTimeMillis()
                        );
                        SyncCheckResponse syncRes = new SyncCheckResponse(
                                SyncAction.UPLOAD_REQUIRED, "item-100", 1, targetNode, List.of(0)
                        );
                        PacketSender.sendSyncCheckRes(out1, syncRes);
                    }

                    // --- Kết nối 2: Handshake + CHUNK_UPLOAD ---
                    try (Socket s2 = mockNode.accept(); InputStream in2 = s2.getInputStream(); OutputStream out2 = s2.getOutputStream()) {

                        handleMockHandshake(in2, out2, "token-sync-ok");

                        BinaryPacketCodec.BinaryFrame chunkFrame = BinaryPacketCodec.readFrame(in2);
                        assertEquals(PacketType.CHUNK_UPLOAD, chunkFrame.type());
                        BinarySerializer.ChunkPacketPayload chunkPayload = BinarySerializer.decodeChunkUpload(chunkFrame.payload());

                        uploadedFileBuffer.write(chunkPayload.chunkData());

                        ChunkAckPayload ack = new ChunkAckPayload(chunkPayload.itemId(), chunkPayload.metadata().chunkIndex(), true, null);
                        PacketSender.sendChunkAck(out2, ack);
                    }

                    try (Socket s3 = mockNode.accept(); InputStream in3 = s3.getInputStream(); OutputStream out3 = s3.getOutputStream()) {
                        handleMockHandshake(in3, out3, "token-sync-ok");
                        BinaryPacketCodec.BinaryFrame commitFrame = BinaryPacketCodec.readFrame(in3);
                        assertEquals(PacketType.SYNC_COMMIT_REQ, commitFrame.type());
                        SyncCommitRequest commit = BinarySerializer.decodeSyncCommitReq(commitFrame.payload());
                        assertEquals("item-100", commit.itemId());
                        assertEquals("/tai_lieu_test.txt", commit.fileMetadata().relativePath());
                        BinaryPacketCodec.writeFrame(out3, PacketType.SYNC_COMMIT_RES,
                                BinaryPacketCodec.FLAG_NONE, new byte[0]);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            // Thực thi đồng bộ thật từ Client
            client.syncFileToCloud(testFile, SyncAction.CREATE);
            serverTask.get(5, TimeUnit.SECONDS);

            assertEquals(sampleContent, uploadedFileBuffer.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void testSyncSkipsMissingLocalCreateEvents() {
        Path appDir = tempRoot.resolve("agent-stale-event-test");
        Path syncDir = tempRoot.resolve("SyncStaleEvents");
        AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());
        config.saveSettings(syncDir, "127.0.0.1:1", "token-sync-ok");
        AgentNetworkClient client = new AgentNetworkClient(config);
        Path movedFile = syncDir.resolve("moved.txt");

        assertDoesNotThrow(() -> client.syncFileToCloud(movedFile, SyncAction.CREATE));
    }

    @Test
    void watcherPairsSameFileKeyDeleteAndCreateAsMove() throws Exception {
        Path syncDir = tempRoot.resolve("watcher-move-test");
        Path destinationDir = Files.createDirectories(syncDir.resolve("nested"));
        Path originalFile = syncDir.resolve("testcode.cpp");
        Path movedFile = destinationDir.resolve("testcode.cpp");
        Files.writeString(originalFile, "same local file");

        CompletableFuture<FileSyncEvent> eventFuture = new CompletableFuture<>();
        try (FolderWatcherService watcher = new FolderWatcherService(syncDir, event -> {
            if (event.action() == SyncAction.RENAME_OR_MOVE) {
                eventFuture.complete(event);
            }
        })) {
            watcher.start();
            Files.move(originalFile, movedFile, StandardCopyOption.ATOMIC_MOVE);

            FileSyncEvent event = eventFuture.get(8, TimeUnit.SECONDS);
            assertEquals(movedFile, event.path());
            assertEquals(SyncAction.RENAME_OR_MOVE, event.action());
            assertEquals("testcode.cpp", event.oldRelativePath());
        }
    }

    @Test
    void watcherRecognizesRenamedDirectoryAsMove() throws Exception {
        Path syncDir = tempRoot.resolve("watcher-directory-move-test");
        Files.createDirectories(syncDir);
        CompletableFuture<FileSyncEvent> createEvent = new CompletableFuture<>();
        CompletableFuture<FileSyncEvent> moveEvent = new CompletableFuture<>();
        List<FileSyncEvent> events = new CopyOnWriteArrayList<>();
        try (FolderWatcherService watcher = new FolderWatcherService(syncDir, event -> {
            events.add(event);
            if (event.action() == SyncAction.RENAME_OR_MOVE) {
                moveEvent.complete(event);
            } else if (event.action() == SyncAction.CREATE && Files.isDirectory(event.path())) {
                createEvent.complete(event);
            }
        })) {
            watcher.start();
            Path originalDirectory = Files.createDirectory(syncDir.resolve("New Folder"));
            assertEquals(originalDirectory, createEvent.get(8, TimeUnit.SECONDS).path());

            Path renamedDirectory = syncDir.resolve("new");
            Files.move(originalDirectory, renamedDirectory, StandardCopyOption.ATOMIC_MOVE);

            FileSyncEvent event = moveEvent.get(8, TimeUnit.SECONDS);
            assertEquals(renamedDirectory, event.path());
            assertEquals("New Folder", event.oldRelativePath());
            Thread.sleep(2800);
            assertFalse(events.stream().anyMatch(candidate ->
                    candidate.action() == SyncAction.DELETE
                            && candidate.path().equals(originalDirectory.toAbsolutePath().normalize())),
                    "A directory move must not be emitted as a cloud delete.");
        }
    }

    @Test
    void watcherEmitsDeleteAfterMoveDetectionWindowForActualDeletion() throws Exception {
        Path syncDir = Files.createDirectories(tempRoot.resolve("watcher-delete-test"));
        Path file = syncDir.resolve("deleted.txt");
        Files.writeString(file, "delete me");
        CompletableFuture<FileSyncEvent> deleteEvent = new CompletableFuture<>();
        try (FolderWatcherService watcher = new FolderWatcherService(syncDir, deleteEvent::complete)) {
            watcher.start();
            long deletedAt = System.nanoTime();
            Files.delete(file);

            FileSyncEvent event = deleteEvent.get(5, TimeUnit.SECONDS);
            assertEquals(SyncAction.DELETE, event.action());
            assertEquals(file, event.path());
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - deletedAt) >= 2000,
                    "A delete must wait long enough to distinguish a filesystem move.");
        }
    }

    @Test
    void testAgentEnginePauseAndStateTransitions() throws Exception {
        Path appDir = tempRoot.resolve("agent-engine-test");
        Path syncDir = tempRoot.resolve("SyncEngine");

        try (ServerSocket mockMaster = new ServerSocket(0)) {
            int port = mockMaster.getLocalPort();

            AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());
            config.saveSettings(syncDir, "127.0.0.1:" + port, "token-engine");

            List<AgentEngine.SyncState> recordedStates = new CopyOnWriteArrayList<>();

            try (AgentEngine engine = new AgentEngine(config)) {
                engine.setStatusListener((state, msg) -> recordedStates.add(state));
                engine.start();

                assertFalse(engine.isPaused());
                assertTrue(recordedStates.contains(AgentEngine.SyncState.IDLE));

                // Kiểm tra chức năng Tạm dừng / Tiếp tục từ Tray Icon
                engine.togglePause();
                assertTrue(engine.isPaused());
                assertTrue(recordedStates.contains(AgentEngine.SyncState.PAUSED));

                engine.togglePause();
                assertFalse(engine.isPaused());
                assertEquals(AgentEngine.SyncState.IDLE, recordedStates.get(recordedStates.size() - 1));
            }
        }
    }

    @Test
    void testUdpDiscoveryReceivesResponse() throws Exception {
        Path appDir = tempRoot.resolve("agent-udp-test");
        AgentConfig config = AgentConfig.loadOrCreate(appDir.toString());
        AgentNetworkClient client = new AgentNetworkClient(config);
// Lắng nghe trên cổng UDP Discovery thật (nếu cổng đang rảnh)
        try (DatagramSocket mockUdpServer = new DatagramSocket(CloudConstants.LAN_DISCOVERY_PORT)) {
            mockUdpServer.setSoTimeout(3000);
            CompletableFuture responder = CompletableFuture.runAsync(() -> {
                try {
                    byte[] buf = new byte[1024];
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    mockUdpServer.receive(pkt);
                    NodeInfo mockMasterInfo = new NodeInfo(
                            "master-01",
                            "Master-LAN",
                            "127.0.0.1",
                            "127.0.0.1:8080",
                            8080,
                            100_000_000L,
                            90_000_000L,
                            NodeInfo.NodeStatus.ONLINE,
                            NodeInfo.NodeRole.MASTER,
                            System.currentTimeMillis()
                    );
                    DiscoveryPacket res = DiscoveryPacket.createNodeResponse(mockMasterInfo);
                    byte[] resBytes = BinarySerializer.encodeDiscovery(res);
                    mockUdpServer.send(new DatagramPacket(resBytes, resBytes.length, pkt.getAddress(), pkt.getPort()));
                } catch (Exception ignored) {
                }
            });
            List<AgentNetworkClient.DiscoveredMaster> masters = client.discoverAllMastersInLan(1500);
            responder.get(3, TimeUnit.SECONDS);
            assertFalse(masters.isEmpty(), "Phải tìm thấy ít nhất 1 Master Node giả lập qua UDP");
            assertEquals(8080, masters.get(0).port());
        } catch (java.net.BindException e) {
            // Bỏ qua test UDP nếu cổng 8888 đang bị tiến trình Master thật chiếm dụng
            System.out.println("Cổng 8888 đang được sử dụng bởi tiến trình khác, bỏ qua mock UDP.");
        }
    }

    private void handleMockHandshake(InputStream in, OutputStream out, String expectedToken) throws Exception {
        BinaryPacketCodec.BinaryFrame hsFrame = BinaryPacketCodec.readFrame(in);
        assertEquals(PacketType.HANDSHAKE_REQ, hsFrame.type());
        HandshakeRequest hsReq = BinarySerializer.decodeHandshakeReq(hsFrame.payload());
        assertEquals(expectedToken, hsReq.authToken());
        HandshakeResponse hsRes = new HandshakeResponse(
                true, CloudConstants.PROTOCOL_VERSION, null,
                CloudConstants.DEFAULT_CHUNK_SIZE, false, "session-xyz"
        );
        PacketSender.sendHandshakeRes(out, hsRes);
    }
}
