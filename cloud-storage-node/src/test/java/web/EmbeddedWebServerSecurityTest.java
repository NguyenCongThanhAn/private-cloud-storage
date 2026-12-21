package web;

import config.NodeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import repository.CloudItemRepository;
import repository.DatabaseManager;
import repository.FirewallRepository;
import repository.ShareLinkRepository;
import repository.UserRepository;
import service.ChunkStorageService;
import util.TlsContextFactory;

import javax.net.ssl.SSLContext;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddedWebServerSecurityTest {

    @TempDir
    Path tempDir;

    @Test
    void shareCreationRejectsClientSuppliedIdentityWithoutBearerToken() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        NodeConfig initialConfig = NodeConfig.loadOrCreate(tempDir.resolve("node").toString());
        Properties properties = new Properties();
        try (var input = Files.newInputStream(initialConfig.getConfigFilePath())) {
            properties.load(input);
        }
        properties.setProperty("node.web.port", String.valueOf(port));
        try (var output = Files.newOutputStream(initialConfig.getConfigFilePath())) {
            properties.store(output, "Web security test");
        }
        NodeConfig config = NodeConfig.loadOrCreate(tempDir.resolve("node").toString());
        DatabaseManager db = new DatabaseManager(tempDir.resolve("test.db"));
        CloudItemRepository items = new CloudItemRepository(db);
        UserRepository users = new UserRepository(db);
        EmbeddedWebServer server = new EmbeddedWebServer(
                config, items, new ShareLinkRepository(db), new ChunkStorageService(config), null);
        server.setUserRepository(users);
        server.setFirewallRepository(new FirewallRepository(db));

        try {
            server.start();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/shares"))
                    .header("Content-Type", "application/json")
                    .header("X-User-Id", users.findAllUsers().get(0).userId())
                    .POST(HttpRequest.BodyPublishers.ofString("{\"itemId\":\"not-owned\"}"))
                    .build();
            HttpResponse<String> response = HttpClient.newHttpClient()
                    .send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(401, response.statusCode());
        } finally {
            server.close();
            db.close();
        }
    }

    @Test
    void servesHttpsWhenTlsIsConfigured() throws Exception {
        Path keyStore = tempDir.resolve("node.p12");
        Path trustStore = tempDir.resolve("trust.p12");
        Path certificate = tempDir.resolve("node.crt");
        createTlsStores(keyStore, trustStore, certificate);

        try (ServerSocket tlsSocket = TlsContextFactory.createServerSocket(0, keyStore, "changeit")) {
            CompletableFuture<Void> acceptedHandshake = CompletableFuture.runAsync(() -> {
                try (var accepted = tlsSocket.accept()) {
                    ((javax.net.ssl.SSLSocket) accepted).startHandshake();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            try (var client = TlsContextFactory.createClientSocket(
                    "localhost", tlsSocket.getLocalPort(), trustStore, "changeit")) {
                assertTrue(client.isConnected());
            }
            acceptedHandshake.join();
        }

        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        Path nodeDir = tempDir.resolve("tls-node");
        NodeConfig initialConfig = NodeConfig.loadOrCreate(nodeDir.toString());
        Properties properties = new Properties();
        try (var input = Files.newInputStream(initialConfig.getConfigFilePath())) {
            properties.load(input);
        }
        properties.setProperty("node.web.port", String.valueOf(port));
        properties.setProperty("tls.enabled", "true");
        properties.setProperty("tls.keystore.path", keyStore.toString());
        properties.setProperty("tls.keystore.password", "changeit");
        properties.setProperty("tls.truststore.path", trustStore.toString());
        properties.setProperty("tls.truststore.password", "changeit");
        try (var output = Files.newOutputStream(initialConfig.getConfigFilePath())) {
            properties.store(output, "TLS integration test");
        }

        NodeConfig config = NodeConfig.loadOrCreate(nodeDir.toString());
        DatabaseManager db = new DatabaseManager(tempDir.resolve("tls-test.db"));
        EmbeddedWebServer server = new EmbeddedWebServer(
                config,
                new CloudItemRepository(db),
                new ShareLinkRepository(db),
                new ChunkStorageService(config),
                null);
        server.setUserRepository(new UserRepository(db));
        server.setFirewallRepository(new FirewallRepository(db));

        try {
            server.start();
            SSLContext clientContext = TlsContextFactory.createClientContext(trustStore, "changeit");
            HttpResponse<String> response = HttpClient.newBuilder()
                    .sslContext(clientContext)
                    .build()
                    .send(HttpRequest.newBuilder()
                            .uri(URI.create("https://localhost:" + port + "/"))
                            .GET()
                            .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
        } finally {
            server.close();
            db.close();
        }
    }

    private void createTlsStores(Path keyStore, Path trustStore, Path certificate) throws Exception {
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "keytool.exe" : "keytool";
        Path keytool = Paths.get(System.getProperty("java.home"), "bin", executable);
        runKeytool(keytool, "-genkeypair", "-alias", "private-cloud", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                "-storepass", "changeit", "-keypass", "changeit", "-dname", "CN=localhost",
                "-ext", "SAN=DNS:localhost");
        runKeytool(keytool, "-exportcert", "-alias", "private-cloud", "-keystore", keyStore.toString(),
                "-storepass", "changeit", "-rfc", "-file", certificate.toString());
        runKeytool(keytool, "-importcert", "-noprompt", "-alias", "private-cloud", "-file", certificate.toString(),
                "-keystore", trustStore.toString(), "-storetype", "PKCS12", "-storepass", "changeit");
    }

    private void runKeytool(Path keytool, String... arguments) throws Exception {
        String[] command = new String[arguments.length + 1];
        command[0] = keytool.toString();
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }
}
