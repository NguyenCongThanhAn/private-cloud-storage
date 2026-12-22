package network.tcp;


import config.NodeConfig;
import crypto.HashUtils;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import model.ChunkMetadata;
import model.FileMetadata;
import model.SyncAction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import repository.DatabaseManager;
import repository.CloudItemRepository;
import repository.NodeRepository;
import repository.UserRepository;
import service.ChunkStorageService;
import service.NodePacketDispatcher;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class BinaryProtocolEndToEndTest {

    @TempDir
    Path tempDir;

    private BinarySocketServer tcpServer;
    private int testPort;
    private DatabaseManager db;
    private CloudItemRepository itemRepository;

    @BeforeEach
    void setUp() throws Exception {
        // Tìm 1 cổng TCP trống ngẫu nhiên để chạy test
        try (ServerSocket s = new ServerSocket(0)) {
            this.testPort = s.getLocalPort();
        }

        NodeConfig config = NodeConfig.loadOrCreate(tempDir.toString());
        // Ghi đè port test thông qua file properties
        java.nio.file.Files.writeString(config.getConfigFilePath(),
                java.nio.file.Files.readString(config.getConfigFilePath()).replace("node.tcp.port=9000", "node.tcp.port=" + testPort));
        NodeConfig testConfig = NodeConfig.loadOrCreate(tempDir.toString());

        db = new DatabaseManager(tempDir.resolve("e2e.db"));
        NodeRepository nodeRepo = new NodeRepository(db);
        UserRepository userRepo = new UserRepository(db);
        itemRepository = new CloudItemRepository(db);
        userRepo.createUser("e2e-admin", "e2e-admin@privatecloud.local", "e2e-test-password",
                model.UserRole.ADMIN, model.AccountTier.FREE, model.AccountTier.FREE.getDefaultQuotaBytes());
        ChunkStorageService storageService = new ChunkStorageService(testConfig);

        NodePacketDispatcher dispatcher = new NodePacketDispatcher(
                testConfig, storageService, nodeRepo, userRepo, itemRepository, null);
        this.tcpServer = new BinarySocketServer(testConfig, dispatcher, ip -> true);
        this.tcpServer.start();
    }

    @AfterEach
    void tearDown() {
        if (tcpServer != null) {
            tcpServer.close();
        }
        if (db != null) {
            db.close();
        }
    }

    @Test
    void testFullAgentFlowOverTcpSocket() throws Exception {
        try (Socket client = new Socket("127.0.0.1", testPort);
             OutputStream out = client.getOutputStream();
             InputStream in = client.getInputStream()) {

            client.setSoTimeout(5000);

            // 1. Test PING -> PONG
            PacketSender.sendPing(out);
            BinaryPacketCodec.BinaryFrame pong = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.PONG, pong.type());

            byte[] unauthorizedBytes = "x".getBytes(StandardCharsets.UTF_8);
            ChunkMetadata unauthorizedChunk = new ChunkMetadata(
                    0, 0L, unauthorizedBytes.length, HashUtils.sha256(unauthorizedBytes), false);
            PacketSender.sendChunkUpload(out, new BinarySerializer.ChunkPacketPayload(
                    "unauthorized-item", 1, unauthorizedChunk, unauthorizedBytes), BinaryPacketCodec.FLAG_NONE);
            assertEquals(PacketType.ERROR, BinaryPacketCodec.readFrame(in).type());

            // 2. Test AGENT_AUTH_REQ -> AGENT_AUTH_RES
            LoginRequest login = new LoginRequest("e2e-admin", "e2e-test-password", "dev-e2e-01", "TestPC", null);
            PacketSender.sendAgentAuthReq(out, login);
            BinaryPacketCodec.BinaryFrame authFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.AGENT_AUTH_RES, authFrame.type());
            AuthResponse authRes = BinarySerializer.decodeAuthRes(authFrame.payload());
            assertNotNull(authRes.accessToken());

            ChunkMetadata deniedChunk = new ChunkMetadata(
                    0, 0L, unauthorizedBytes.length, HashUtils.sha256(unauthorizedBytes), false);
            PacketSender.sendChunkUpload(out, new BinarySerializer.ChunkPacketPayload(
                    "unauthorized-item", 1, deniedChunk, unauthorizedBytes, null), BinaryPacketCodec.FLAG_NONE);
            assertEquals(PacketType.ERROR, BinaryPacketCodec.readFrame(in).type());

            // 3. Test SYNC_CHECK_REQ -> SYNC_CHECK_RES
            byte[] fileBytes = "Noi dung file test E2E qua TCP Binary Socket".getBytes(StandardCharsets.UTF_8);
            String fileHash = HashUtils.sha256(fileBytes);
            ChunkMetadata chunkMeta = new ChunkMetadata(0, 0L, fileBytes.length, fileHash, false);
            FileMetadata fileMeta = new FileMetadata(
                    "e2e-item-1", null, "/test.txt", "test.txt",
                    "text/plain", false, 0, fileBytes.length, fileHash,
                    System.currentTimeMillis(), false, Collections.singletonList(chunkMeta)
            );

            SyncCheckRequest syncReq = new SyncCheckRequest("dev-e2e-01", SyncAction.CREATE, null, null, fileMeta);
            PacketSender.sendSyncCheckReq(out, syncReq);
            BinaryPacketCodec.BinaryFrame syncFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.SYNC_CHECK_RES, syncFrame.type());
            SyncCheckResponse syncRes = BinarySerializer.decodeSyncCheckRes(syncFrame.payload());
            assertEquals(SyncAction.UPLOAD_REQUIRED, syncRes.requiredAction());
            assertEquals(1, syncRes.targetVersion());

            // 4. Test CHUNK_UPLOAD -> CHUNK_ACK
            BinarySerializer.ChunkPacketPayload uploadPayload = new BinarySerializer.ChunkPacketPayload(
                    syncRes.itemId(), syncRes.targetVersion(), chunkMeta, fileBytes,
                    syncRes.uploadAuthorization()
            );
            PacketSender.sendChunkUpload(out, uploadPayload, BinaryPacketCodec.FLAG_NONE);
            BinaryPacketCodec.BinaryFrame ackFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.CHUNK_ACK, ackFrame.type());
            ChunkAckPayload ack = BinarySerializer.decodeChunkAck(ackFrame.payload());
            assertTrue(ack.success());
            assertEquals(0, ack.chunkIndex());

            FileMetadata committedMetadata = new FileMetadata(
                    syncRes.itemId(), null, fileMeta.relativePath(), fileMeta.itemName(),
                    fileMeta.mimeType(), false, syncRes.targetVersion(), fileMeta.fileSize(),
                    fileMeta.fileHash(), fileMeta.lastModified(), false, fileMeta.chunks());
            PacketSender.sendSyncCommitReq(out, new SyncCommitRequest(
                    "dev-e2e-01", syncRes.itemId(), syncRes.targetVersion(),
                    syncRes.targetNode().nodeId(), syncRes.uploadAuthorization(), committedMetadata));
            BinaryPacketCodec.BinaryFrame commitFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.SYNC_COMMIT_RES, commitFrame.type());
            assertEquals("test.txt", itemRepository.findItemsByOwner(
                    authRes.profile().userId(), null, true).get(0).itemName());
            assertTrue(itemRepository.findFileLocation(syncRes.itemId()).isPresent());

            FileMetadata movedMetadata = new FileMetadata(
                    null, null, "/Moved/test.txt", "test.txt",
                    fileMeta.mimeType(), false, 1, fileMeta.fileSize(), fileMeta.fileHash(),
                    fileMeta.lastModified(), false, fileMeta.chunks());
            PacketSender.sendSyncCheckReq(out, new SyncCheckRequest(
                    "dev-e2e-01", SyncAction.RENAME_OR_MOVE, "/test.txt", null, movedMetadata));
            BinaryPacketCodec.BinaryFrame moveFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.SYNC_CHECK_RES, moveFrame.type());
            SyncCheckResponse moveRes = BinarySerializer.decodeSyncCheckRes(moveFrame.payload());
            assertEquals(SyncAction.NO_ACTION, moveRes.requiredAction());
            assertEquals(syncRes.itemId(), moveRes.itemId());
            assertTrue(itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/test.txt").isEmpty());
            assertEquals(syncRes.itemId(), itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/Moved/test.txt").orElseThrow().itemId());

            FileMetadata movedAgainMetadata = new FileMetadata(
                    null, null, "/MovedAgain/test.txt", "test.txt",
                    fileMeta.mimeType(), false, 1, fileMeta.fileSize(), fileMeta.fileHash(),
                    fileMeta.lastModified(), false, fileMeta.chunks());
            PacketSender.sendSyncCheckReq(out, new SyncCheckRequest(
                    "dev-e2e-01", SyncAction.RENAME_OR_MOVE, null, null, movedAgainMetadata));
            BinaryPacketCodec.BinaryFrame moveAgainFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.SYNC_CHECK_RES, moveAgainFrame.type());
            SyncCheckResponse moveAgainRes = BinarySerializer.decodeSyncCheckRes(moveAgainFrame.payload());
            assertEquals(SyncAction.NO_ACTION, moveAgainRes.requiredAction());
            assertEquals(syncRes.itemId(), moveAgainRes.itemId());
            assertTrue(itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/Moved/test.txt").isEmpty());
            assertEquals(syncRes.itemId(), itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/MovedAgain/test.txt").orElseThrow().itemId());

            FileMetadata folderMetadata = FileMetadata.forDirectory(
                    null, null, "/New Folder", "New Folder", System.currentTimeMillis());
            PacketSender.sendSyncCheckReq(out, new SyncCheckRequest(
                    "dev-e2e-01", SyncAction.CREATE, null, null, folderMetadata));
            SyncCheckResponse folderCreateResponse = BinarySerializer.decodeSyncCheckRes(
                    BinaryPacketCodec.readFrame(in).payload());
            assertEquals(SyncAction.NO_ACTION, folderCreateResponse.requiredAction());
            String folderId = itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/New Folder").orElseThrow().itemId();

            FileMetadata childFolderMetadata = FileMetadata.forDirectory(
                    null, null, "/New Folder/Child", "Child", System.currentTimeMillis());
            PacketSender.sendSyncCheckReq(out, new SyncCheckRequest(
                    "dev-e2e-01", SyncAction.CREATE, null, null, childFolderMetadata));
            BinaryPacketCodec.readFrame(in);

            FileMetadata renamedFolderMetadata = FileMetadata.forDirectory(
                    null, null, "/new", "new", System.currentTimeMillis());
            PacketSender.sendSyncCheckReq(out, new SyncCheckRequest(
                    "dev-e2e-01", SyncAction.RENAME_OR_MOVE, "/New Folder", null, renamedFolderMetadata));
            BinaryPacketCodec.BinaryFrame folderMoveFrame = BinaryPacketCodec.readFrame(in);
            assertEquals(PacketType.SYNC_CHECK_RES, folderMoveFrame.type());
            SyncCheckResponse folderMoveResponse = BinarySerializer.decodeSyncCheckRes(folderMoveFrame.payload());
            assertEquals(SyncAction.NO_ACTION, folderMoveResponse.requiredAction());
            assertEquals(folderId, folderMoveResponse.itemId());
            assertTrue(itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/New Folder").isEmpty());
            assertEquals(folderId, itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/new").orElseThrow().itemId());
            assertTrue(itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/New Folder/Child").isEmpty());
            assertTrue(itemRepository.findItemByOwnerAndRelativePath(
                    authRes.profile().userId(), "/new/Child").isPresent());
        }
    }
}
