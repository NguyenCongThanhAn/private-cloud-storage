package repository;


import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import exception.NetworkNodeException;
import model.AccountTier;
import model.FileMetadata;
import model.NodeInfo;
import model.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class RepositoryIntegrationTest {

    @TempDir
    Path tempDir;

    private DatabaseManager dbManager;
    private UserRepository userRepository;
    private NodeRepository nodeRepository;
    private CloudItemRepository itemRepository;

    @BeforeEach
    void setUp() {
        this.dbManager = new DatabaseManager(tempDir.resolve("test-cloud.db"));
        this.userRepository = new UserRepository(dbManager);
        this.nodeRepository = new NodeRepository(dbManager);
        this.itemRepository = new CloudItemRepository(dbManager);
    }

    @Test
    void testDefaultAdminAndAgentAuthentication() {
        // Default admin must no longer accept the historical hard-coded credential.
        assertEquals("admin", userRepository.findAllUsers().get(0).username());
        assertFalse(userRepository.verifyAdminCredentials("admin", "admin123"));
        userRepository.createUser("test-admin", "test-admin@privatecloud.local", "correct-pass",
                UserRole.ADMIN, AccountTier.FREE, AccountTier.FREE.getDefaultQuotaBytes());

        // 2. Đăng nhập từ Client Agent gắn với deviceId
        LoginRequest loginReq = new LoginRequest("test-admin", "correct-pass", "device-win-01", "Desktop-Home", null);
        AuthResponse authRes = userRepository.authenticateAgent(loginReq, "192.168.1.25");

        assertNotNull(authRes.accessToken());
        assertNotNull(authRes.refreshToken());
        assertEquals("test-admin", authRes.profile().username());
        assertEquals(UserRole.ADMIN, authRes.profile().role());

        // 3. Sai mật khẩu phải ném lỗi UNAUTHORIZED
        LoginRequest badReq = new LoginRequest("test-admin", "sai-mat-khau", "device-win-01", "Desktop-Home", null);
        assertThrows(NetworkNodeException.class, () -> userRepository.authenticateAgent(badReq, "192.168.1.25"));
    }

    @Test
    void disablingUserRevokesSessionsAndPreventsAuthentication() {
        var user = userRepository.createUser(
        "disable-test", "disable-test@privatecloud.local", "password",
        UserRole.USER, AccountTier.FREE, AccountTier.FREE.getDefaultQuotaBytes());
        LoginRequest login = new LoginRequest("disable-test", "password", "disable-device", "Test PC", null);
        AuthResponse authenticated = userRepository.authenticateAgent(login, "127.0.0.1");
        assertNotNull(userRepository.findByAccessToken(authenticated.accessToken()));

        userRepository.setUserEnabled(user.userId(), false);
        assertNull(userRepository.findByAccessToken(authenticated.accessToken()));
        assertFalse(userRepository.findAllUsersForAdmin().stream()
        .filter(adminUser -> adminUser.profile().userId().equals(user.userId()))
        .findFirst().orElseThrow().enabled());
        assertThrows(NetworkNodeException.class, () -> userRepository.authenticateAgent(login, "127.0.0.1"));

        userRepository.setUserEnabled(user.userId(), true);
        assertNotNull(userRepository.authenticateAgent(login, "127.0.0.1").accessToken());
    }

    @Test
    void lastEnabledAdministratorCannotBeDisabled() {
        String adminId = userRepository.findAllUsers().get(0).userId();
        assertThrows(NetworkNodeException.class, () -> userRepository.setUserEnabled(adminId, false));
        assertTrue(userRepository.isUserEnabled(adminId));
    }

    @Test
    void testNodeSelectionAndFileVersionRecording() {
        NodeInfo smallNode = new NodeInfo("node-1", "Slave-Small", "192.168.1.11", null, 9000,
                10_000_000L, 5_000_000L, NodeInfo.NodeStatus.ONLINE, NodeInfo.NodeRole.SLAVE, System.currentTimeMillis());
        NodeInfo largeNode = new NodeInfo("node-2", "Slave-Large", "192.168.1.12", null, 9000,
                100_000_000L, 80_000_000L, NodeInfo.NodeStatus.ONLINE, NodeInfo.NodeRole.SLAVE, System.currentTimeMillis());

        nodeRepository.upsertNode(smallNode);
        nodeRepository.upsertNode(largeNode);

        // Phải ưu tiên chọn node-2 vì có nhiều dung lượng trống nhất
        NodeInfo best = nodeRepository.findBestAvailableNode(10_000_000L).orElseThrow();
        assertEquals("node-2", best.nodeId());

        // Lưu metadata file đồng bộ và kiểm tra vị trí vật lý
        String adminId = userRepository.findAllUsers().get(0).userId();
        FileMetadata fileMeta = new FileMetadata(
                "file-uuid-1", null, "/docs/report.pdf", "report.pdf",
                "application/pdf", false, 1, 2_048_000L, "hash123", System.currentTimeMillis(), false, Collections.emptyList()
        );
        itemRepository.recordSyncedFileVersion(adminId, fileMeta, "node-2", "device-win-01");

        var locationOpt = itemRepository.findFileLocation("file-uuid-1");
        assertTrue(locationOpt.isPresent());
        assertEquals("node-2", locationOpt.get().storageNode().nodeId());
        assertEquals("/file-uuid-1/v1.dat", locationOpt.get().physicalPath());
        assertEquals(adminId, itemRepository.findOwnerId("file-uuid-1").orElseThrow());
        assertTrue(itemRepository.findOwnerId("missing-item").isEmpty());
    }

    @Test
    void staleOnlineNodeCanBeDetectedForOfflineLogging() throws Exception {
        NodeInfo staleNode = new NodeInfo("stale-node", "Stale", "192.168.1.10", null, 9000,
                1000L, 500L, NodeInfo.NodeStatus.ONLINE, NodeInfo.NodeRole.SLAVE, 1L);
        nodeRepository.upsertNode(staleNode);
        try (var conn = dbManager.getConnection();
             var ps = conn.prepareStatement(
                     "UPDATE storage_nodes SET last_heartbeat = 1 WHERE node_id = 'stale-node'")) {
            ps.executeUpdate();
        }

        var staleNodes = nodeRepository.findStaleOnlineNodes(System.currentTimeMillis());

        assertEquals(1, staleNodes.size());
        assertEquals("stale-node", staleNodes.get(0).nodeId());
        assertEquals(NodeInfo.NodeStatus.OFFLINE, staleNodes.get(0).status());
    }

    @Test
    void testTwoFactorIsRequiredAndFirewallRulesAreApplied() throws Exception {
        String adminId = userRepository.findAllUsers().get(0).userId();
        userRepository.resetUserPassword(adminId, "2fa-test-password");
        try (var conn = dbManager.getConnection();
             var ps = conn.prepareStatement(
                     "UPDATE users SET two_factor_secret = ?, two_factor_enabled = 1 WHERE id = ?")) {
            ps.setString(1, "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
            ps.setString(2, adminId);
            ps.executeUpdate();
        }

        AuthResponse challenge = userRepository.authenticateAgent(
                new LoginRequest("admin", "2fa-test-password", "device-2fa", "2FA-Test", null), "127.0.0.1");
        assertTrue(challenge.twoFactorRequired());
        assertNull(challenge.accessToken());
        assertThrows(NetworkNodeException.class, () -> userRepository.authenticateAgent(
                new LoginRequest("admin", "2fa-test-password", "device-2fa", "2FA-Test", "abcdef"), "127.0.0.1"));

        FirewallRepository firewall = new FirewallRepository(dbManager);
        assertFalse(firewall.isBlocked("127.0.0.1"));
        firewall.blockIp("127.0.0.1", "test");
        assertTrue(firewall.isBlocked("127.0.0.1"));
        assertEquals(1, firewall.findBlockedIps().size());
        firewall.unblockIp("127.0.0.1");
        assertFalse(firewall.isBlocked("127.0.0.1"));
    }

    @Test
    void folderOperationsAreOwnerScopedAndSoftDeleteTheEntireTree() {
        String ownerId = userRepository.findAllUsers().get(0).userId();
        FileMetadata parent = itemRepository.createDirectory(ownerId, null, "Documents");
        FileMetadata child = itemRepository.createDirectory(ownerId, parent.itemId(), "Reports");
        assertTrue(itemRepository.ownsDirectory(ownerId, parent.itemId()));
        assertFalse(itemRepository.ownsDirectory("not-the-owner", parent.itemId()));

        NodeInfo node = new NodeInfo(
                "local-node", "Local", "127.0.0.1", null, 9000,
                10_000_000L, 10_000_000L, NodeInfo.NodeStatus.ONLINE,
                NodeInfo.NodeRole.MASTER, System.currentTimeMillis());
        nodeRepository.upsertNode(node);
        FileMetadata storedFile = new FileMetadata(
                "nested-file", child.itemId(), "/Documents/Reports/report.txt", "report.txt",
                "text/plain", false, 1, 123L, "hash", System.currentTimeMillis(),
                false, Collections.emptyList());
        itemRepository.recordSyncedFileVersion(ownerId, storedFile, node.nodeId(), "test-device");

        itemRepository.renameItem(ownerId, parent.itemId(), "Archive");
        assertEquals("/Archive", itemRepository.findItemByOwner(ownerId, parent.itemId()).orElseThrow().relativePath());
        assertEquals("/Archive/Reports", itemRepository.findItemByOwner(ownerId, child.itemId()).orElseThrow().relativePath());

        assertThrows(NetworkNodeException.class,
                () -> itemRepository.renameItem("not-the-owner", parent.itemId(), "Stolen"));
        itemRepository.softDeleteItem(ownerId, parent.itemId());
        assertTrue(itemRepository.findItemByOwner(ownerId, parent.itemId()).isEmpty());
        assertTrue(itemRepository.findItemByOwner(ownerId, child.itemId()).isEmpty());
        assertTrue(itemRepository.findOwnerId(storedFile.itemId()).isEmpty());
        assertTrue(itemRepository.findItemsByOwner(ownerId, null).isEmpty());
    }

    @Test
    void agentSyncCreatesMissingNestedFoldersBeforeRecordingFile() {
        String ownerId = userRepository.findAllUsers().get(0).userId();
        FileMetadata webFolder = itemRepository.createDirectory(ownerId, null, "WebDocuments");
        String parentId = itemRepository.ensureSyncedDirectory(ownerId, "/AgentDocs/Source");
        NodeInfo node = new NodeInfo(
                "agent-sync-node", "Agent Sync Node", "127.0.0.1", null, 9000,
                10_000_000L, 10_000_000L, NodeInfo.NodeStatus.ONLINE,
                NodeInfo.NodeRole.MASTER, System.currentTimeMillis());
        nodeRepository.upsertNode(node);
        FileMetadata syncedFile = new FileMetadata(
                "agent-sync-file", parentId, "/AgentDocs/Source/testcode.cpp", "testcode.cpp",
                "text/x-c++src", false, 1, 4L, "hash", System.currentTimeMillis(),
                false, Collections.emptyList());
        itemRepository.recordSyncedFileVersion(ownerId, syncedFile, node.nodeId(), "agent-device");

        var webItems = itemRepository.findItemsByOwner(ownerId, null);
        assertEquals(1, webItems.size());
        assertEquals(webFolder.itemId(), webItems.get(0).itemId());

        FileMetadata folder = itemRepository.findItemsByOwner(ownerId, null, true).stream()
                .filter(FileMetadata::directory).findFirst().orElseThrow();
        FileMetadata nestedFolder = itemRepository.findItemsByOwner(ownerId, folder.itemId(), true).stream()
                .filter(FileMetadata::directory).findFirst().orElseThrow();
        FileMetadata storedFile = itemRepository.findItemsByOwner(ownerId, nestedFolder.itemId(), true).stream()
                .findFirst().orElseThrow();

        assertEquals("/AgentDocs", folder.relativePath());
        assertEquals("/AgentDocs/Source", nestedFolder.relativePath());
        assertEquals("testcode.cpp", storedFile.itemName());
        assertEquals(nestedFolder.itemId(), storedFile.parentId());
        assertTrue(itemRepository.findItemsByOwner(ownerId, null, true).stream()
                .noneMatch(item -> item.itemId().equals(webFolder.itemId())));
    }

    @Test
    void movingSyncedFilePreservesItemAndVersionIdentity() {
        String ownerId = userRepository.findAllUsers().get(0).userId();
        String oldParentId = itemRepository.ensureSyncedDirectory(ownerId, "/Source");
        String newParentId = itemRepository.ensureSyncedDirectory(ownerId, "/Archive");
        NodeInfo node = new NodeInfo(
                "move-sync-node", "Move Sync Node", "127.0.0.1", null, 9000,
                10_000_000L, 10_000_000L, NodeInfo.NodeStatus.ONLINE,
                NodeInfo.NodeRole.MASTER, System.currentTimeMillis());
        nodeRepository.upsertNode(node);
        FileMetadata original = new FileMetadata(
                "moved-file", oldParentId, "/Source/testcode.cpp", "testcode.cpp",
                "text/x-c++src", false, 2, 123L, "same-hash", System.currentTimeMillis(),
                false, Collections.emptyList());
        itemRepository.recordSyncedFileVersion(ownerId, original, node.nodeId(), "agent-device");
        FileMetadata movedMetadata = new FileMetadata(
                null, newParentId, "/Archive/testcode.cpp", "testcode.cpp",
                "text/x-c++src", false, 1, 123L, "same-hash", System.currentTimeMillis(),
                false, Collections.emptyList());

        FileMetadata moved = itemRepository.moveSyncedFile(
                ownerId, "agent-device", "/Source/testcode.cpp", movedMetadata);

        assertEquals("moved-file", moved.itemId());
        assertEquals(2, moved.versionNumber());
        assertTrue(itemRepository.findItemByOwnerAndRelativePath(ownerId, "/Source/testcode.cpp").isEmpty());
        assertEquals("moved-file",
                itemRepository.findItemByOwnerAndRelativePath(ownerId, "/Archive/testcode.cpp").orElseThrow().itemId());
    }

    @Test
    void movingSyncedDirectoryPreservesFolderAndDescendantIdentity() {
        String ownerId = userRepository.findAllUsers().get(0).userId();
        String oldParentId = itemRepository.ensureSyncedDirectory(ownerId, "/Parent");
        String sourceId = itemRepository.ensureSyncedDirectory(ownerId, "/Parent/New Folder");
        String childId = itemRepository.ensureSyncedDirectory(ownerId, "/Parent/New Folder/Child");
        NodeInfo node = new NodeInfo(
                "move-directory-node", "Move Directory Node", "127.0.0.1", null, 9000,
                10_000_000L, 10_000_000L, NodeInfo.NodeStatus.ONLINE,
                NodeInfo.NodeRole.MASTER, System.currentTimeMillis());
        nodeRepository.upsertNode(node);
        FileMetadata nestedFile = new FileMetadata(
                "inside-folder", childId, "/Parent/New Folder/Child/file.txt", "file.txt",
                "text/plain", false, 1, 10L, "file-hash", System.currentTimeMillis(),
                false, Collections.emptyList());
        itemRepository.recordSyncedFileVersion(ownerId, nestedFile, node.nodeId(), "directory-device");
        FileMetadata movedMetadata = new FileMetadata(
                sourceId, oldParentId, "/Parent/new", "new",
                "inode/directory", true, 1, 0L, null, System.currentTimeMillis(),
                false, Collections.emptyList());

        FileMetadata moved = itemRepository.moveSyncedDirectory(
                ownerId, "/Parent/New Folder", movedMetadata);

        assertEquals(sourceId, moved.itemId());
        assertEquals("/Parent/new", moved.relativePath());
        assertTrue(itemRepository.findItemByOwnerAndRelativePath(ownerId, "/Parent/New Folder").isEmpty());
        assertEquals(childId, itemRepository.findItemByOwnerAndRelativePath(
                ownerId, "/Parent/new/Child").orElseThrow().itemId());
        assertEquals("inside-folder", itemRepository.findItemByOwnerAndRelativePath(
                ownerId, "/Parent/new/Child/file.txt").orElseThrow().itemId());
    }

    @Test
    void storageReservationsPreventQuotaOvercommitAndCanBeReleased() {
        var user = userRepository.createUser(
                "small-quota", "small-quota@privatecloud.local", "password",
                UserRole.USER, AccountTier.FREE, 5L);
        String firstReservation = itemRepository.reserveStorage(user.userId(), 4L);
        assertThrows(NetworkNodeException.class, () -> itemRepository.reserveStorage(user.userId(), 2L));
        itemRepository.releaseStorageReservation(firstReservation);
        String nextReservation = itemRepository.reserveStorage(user.userId(), 5L);
        itemRepository.releaseStorageReservation(nextReservation);
    }

    @Test
    void restoringTrashChecksQuotaIncludingActiveReservations() {
        var user = userRepository.createUser(
                "restore-quota", "restore-quota@privatecloud.local", "password",
                UserRole.USER, AccountTier.FREE, 1_000L);
        NodeInfo node = new NodeInfo("restore-node", "Restore Node", "127.0.0.1", null, 9000,
                10_000L, 10_000L, NodeInfo.NodeStatus.ONLINE, NodeInfo.NodeRole.SLAVE,
                System.currentTimeMillis());
        nodeRepository.upsertNode(node);
        FileMetadata file = new FileMetadata(
                "restore-file", null, "/restore.txt", "restore.txt", "text/plain",
                false, 1, 800L, "restore-hash", System.currentTimeMillis(), true, Collections.emptyList());
        itemRepository.recordSyncedFileVersion(user.userId(), file, node.nodeId(), "restore-device");
        itemRepository.softDeleteItem(user.userId(), file.itemId());

        String reservation = itemRepository.reserveStorage(user.userId(), 300L);
        assertThrows(NetworkNodeException.class,
                () -> itemRepository.restoreTrashItem(user.userId(), file.itemId()));
        itemRepository.releaseStorageReservation(reservation);

        itemRepository.restoreTrashItem(user.userId(), file.itemId());
        assertTrue(itemRepository.findItemByOwner(user.userId(), file.itemId()).isPresent());
    }
}
