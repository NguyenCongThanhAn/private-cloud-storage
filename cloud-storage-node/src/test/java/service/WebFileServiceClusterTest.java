package service;

import config.NodeConfig;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import model.AccountTier;
import model.NodeInfo;
import model.UserRole;
import network.tcp.BinarySocketServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import repository.CloudItemRepository;
import repository.DatabaseManager;
import repository.NodeRepository;
import repository.UserRepository;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class WebFileServiceClusterTest {

    @TempDir
    Path tempDir;

    @Test
    void browserFileTransferUsesAuthorizationGrantOnSlaveNode() throws Exception {
        int masterPort = freePort();
        int slavePort = freePort();
        NodeConfig masterConfig = configureNode(
                tempDir.resolve("master"), "web-master-test", masterPort, "MASTER", null, 0, null);
        DatabaseManager db = new DatabaseManager(tempDir.resolve("master.db"));
        UserRepository users = new UserRepository(db);
        NodeRepository nodes = new NodeRepository(db);
        CloudItemRepository items = new CloudItemRepository(db);
        users.createUser("cluster-web", "cluster-web@privatecloud.local", "cluster-password",
                UserRole.USER, AccountTier.FREE, AccountTier.FREE.getDefaultQuotaBytes());
        AuthResponse auth = users.authenticateAgent(
                new LoginRequest("cluster-web", "cluster-password", "web-agent", "Browser", null), "127.0.0.1");

        ChunkStorageService masterStorage = new ChunkStorageService(masterConfig);
        BinarySocketServer masterServer = new BinarySocketServer(
                masterConfig,
                new NodePacketDispatcher(masterConfig, masterStorage, nodes, users, null),
                ip -> true);
        NodeConfig slaveConfig = configureNode(
                tempDir.resolve("slave"), "web-slave-test", slavePort, "SLAVE",
                "127.0.0.1", masterPort, masterConfig.getClusterSecret());
        ChunkStorageService slaveStorage = new ChunkStorageService(slaveConfig);
        BinarySocketServer slaveServer = new BinarySocketServer(
                slaveConfig,
                new NodePacketDispatcher(slaveConfig, slaveStorage, null, null, null),
                ip -> true);

        try {
            masterServer.start();
            slaveServer.start();
            nodes.upsertNode(new NodeInfo(
                    slaveConfig.getNodeId(), "Test Slave", "127.0.0.1", null, slavePort,
                    1_000_000_000_000L, 1_000_000_000_000L, NodeInfo.NodeStatus.ONLINE,
                    NodeInfo.NodeRole.SLAVE, System.currentTimeMillis()));

            WebFileService files = new WebFileService(masterConfig, nodes, items, masterStorage);
            byte[] expected = "stored on a remote storage node".getBytes(StandardCharsets.UTF_8);
            var uploaded = files.upload(
                    auth.profile().userId(),
                    auth.accessToken(),
                    auth.profile(),
                    null,
                    "cluster.txt",
                    new ByteArrayInputStream(expected));

            var location = items.findFileLocation(uploaded.itemId()).orElseThrow();
            assertEquals(slaveConfig.getNodeId(), location.storageNode().nodeId());

            ByteArrayOutputStream downloaded = new ByteArrayOutputStream();
            files.download(auth.profile().userId(), auth.accessToken(), uploaded.itemId(), downloaded);
            assertArrayEquals(expected, downloaded.toByteArray());

            ByteArrayOutputStream sharedDownload = new ByteArrayOutputStream();
            files.downloadShared(uploaded.itemId(), sharedDownload);
            assertArrayEquals(expected, sharedDownload.toByteArray());
        } finally {
            slaveServer.close();
            masterServer.close();
            db.close();
        }
    }

    private NodeConfig configureNode(
            Path directory,
            String nodeId,
            int port,
            String role,
            String masterHost,
            int masterPort,
            String clusterSecret
    ) throws Exception {
        NodeConfig initial = NodeConfig.loadOrCreate(directory.toString());
        Properties properties = new Properties();
        try (var input = Files.newInputStream(initial.getConfigFilePath())) {
            properties.load(input);
        }
        properties.setProperty("node.id", nodeId);
        properties.setProperty("node.role", role);
        properties.setProperty("node.tcp.port", String.valueOf(port));
        properties.setProperty("network.upnp.enabled", "false");
        if (masterHost != null) {
            properties.setProperty("cluster.master.host", masterHost);
            properties.setProperty("cluster.master.port", String.valueOf(masterPort));
            properties.setProperty("cluster.secret", clusterSecret);
        }
        try (var output = Files.newOutputStream(initial.getConfigFilePath())) {
            properties.store(output, "Cluster file transfer test");
        }
        return NodeConfig.loadOrCreate(directory.toString());
    }

    private int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
