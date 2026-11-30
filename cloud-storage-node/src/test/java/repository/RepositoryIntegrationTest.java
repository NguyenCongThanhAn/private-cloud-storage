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
        // 1. Tài khoản mặc định admin / admin123 phải tồn tại
        assertTrue(userRepository.verifyAdminCredentials("admin", "admin123"));
        assertFalse(userRepository.verifyAdminCredentials("admin", "wrong-pass"));

        // 2. Đăng nhập từ Client Agent gắn với deviceId
        LoginRequest loginReq = new LoginRequest("admin", "admin123", "device-win-01", "Desktop-Home", null);
        AuthResponse authRes = userRepository.authenticateAgent(loginReq, "192.168.1.25");

        assertNotNull(authRes.accessToken());
        assertNotNull(authRes.refreshToken());
        assertEquals("admin", authRes.profile().username());
        assertEquals(UserRole.ADMIN, authRes.profile().role());

        // 3. Sai mật khẩu phải ném lỗi UNAUTHORIZED
        LoginRequest badReq = new LoginRequest("admin", "sai-mat-khau", "device-win-01", "Desktop-Home", null);
        assertThrows(NetworkNodeException.class, () -> userRepository.authenticateAgent(badReq, "192.168.1.25"));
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
    }
}
