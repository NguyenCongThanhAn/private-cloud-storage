package config;


import model.NodeInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.HardwareIdUtil;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class NodeConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void testLoadOrCreateAndPersistence() {
        NodeConfig config = NodeConfig.loadOrCreate(tempDir.toString());

        assertNotNull(config.getNodeId());
        assertEquals(HardwareIdUtil.getHardwareId(), config.getNodeId());
        assertEquals(NodeInfo.NodeRole.MASTER, config.getRole());
        assertTrue(Files.exists(tempDir.resolve("node.properties")));
        assertTrue(Files.isDirectory(config.getStorageDir()));

        // Cập nhật sang chế độ SLAVE và lưu Tunnel
        config.saveNodeBinding(NodeInfo.NodeRole.SLAVE, "192.168.1.50", 9000, "secret-xyz");
        config.saveTunnelConfig("https://trycloudflare.com", "0.tcp.ngrok.io:12345");

        // Tải lại từ ổ đĩa để xác nhận dữ liệu đã ghi bền vững
        NodeConfig reloaded = NodeConfig.loadOrCreate(tempDir.toString());
        assertEquals(NodeInfo.NodeRole.SLAVE, reloaded.getRole());
        assertEquals("192.168.1.50", reloaded.getMasterHost());
        assertEquals("secret-xyz", reloaded.getClusterSecret());
        assertEquals("https://trycloudflare.com", reloaded.getTunnelWebUrl());
        assertEquals("0.tcp.ngrok.io:12345", reloaded.getTunnelTcpEndpoint());
    }

    @Test
    void testResolveShareBaseUrlPriority() {
        NodeConfig config = NodeConfig.loadOrCreate(tempDir.toString());

        // 1. Mặc định ưu tiên LAN IP nếu không có UPnP hay Tunnel
        assertEquals("http://192.168.1.10:8080", config.resolveShareBaseUrl(null, "192.168.1.10"));

        // 2. Có UPnP External IP -> ưu tiên hơn LAN IP
        assertEquals("http://113.160.1.2:8080", config.resolveShareBaseUrl("113.160.1.2", "192.168.1.10"));

        // 3. Có Tunnel Web URL -> ưu tiên cao nhất
        config.saveTunnelConfig("https://example.com", "");
        assertEquals("https://example.com", config.resolveShareBaseUrl("113.160.1.2", "192.168.1.10"));
    }
}
