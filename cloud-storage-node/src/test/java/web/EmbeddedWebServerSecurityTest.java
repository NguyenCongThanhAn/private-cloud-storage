package web;

import config.NodeConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import model.AccountTier;
import model.SharePermission;
import model.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import repository.CloudItemRepository;
import repository.DatabaseManager;
import repository.FirewallRepository;
import repository.NodeRepository;
import repository.ShareLinkRepository;
import repository.UserRepository;
import service.ChunkStorageService;
import service.WebFileService;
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
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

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

    @Test
    void browserFileApiSupportsAuthenticatedFolderAndFileOperations() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Path nodeDir = tempDir.resolve("file-api-node");
        NodeConfig initialConfig = NodeConfig.loadOrCreate(nodeDir.toString());
        Properties properties = new Properties();
        try (var input = Files.newInputStream(initialConfig.getConfigFilePath())) {
            properties.load(input);
        }
        properties.setProperty("node.web.port", String.valueOf(port));
        try (var output = Files.newOutputStream(initialConfig.getConfigFilePath())) {
            properties.store(output, "File API test");
        }
        NodeConfig config = NodeConfig.loadOrCreate(nodeDir.toString());
        DatabaseManager db = new DatabaseManager(tempDir.resolve("file-api.db"));
        CloudItemRepository items = new CloudItemRepository(db);
        ShareLinkRepository shares = new ShareLinkRepository(db);
        UserRepository users = new UserRepository(db);
        NodeRepository nodes = new NodeRepository(db);
        ChunkStorageService storage = new ChunkStorageService(config);
        users.createUser("web-test", "web-test@privatecloud.local", "web-password",
                UserRole.USER, AccountTier.FREE, AccountTier.FREE.getDefaultQuotaBytes());
        EmbeddedWebServer server = new EmbeddedWebServer(config, items, shares, storage, null);
        server.setUserRepository(users);
        server.setFirewallRepository(new FirewallRepository(db));
        server.setWebFileService(new WebFileService(config, nodes, items, storage));
        ObjectMapper mapper = new ObjectMapper();
        HttpClient client = HttpClient.newHttpClient();

        try {
            server.start();
            HttpResponse<String> homepage = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, homepage.statusCode());
            assertTrue(homepage.body().contains("Private Cloud"));

            HttpResponse<String> unauthorized = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauthorized.statusCode());

            HttpResponse<String> login = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"username\":\"web-test\",\"password\":\"web-password\",\"deviceId\":\"web-test-device\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, login.statusCode());
            JsonNode loginData = mapper.readTree(login.body()).path("data");
            String accessToken = loginData.path("accessToken").asText();
            assertFalse(accessToken.isBlank());

            HttpResponse<String> createdFolder = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/folders"))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"Web Docs\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, createdFolder.statusCode(), createdFolder.body());
            String folderId = mapper.readTree(createdFolder.body()).path("data").path("itemId").asText();
            assertFalse(folderId.isBlank());

            byte[] fileBytes = "file uploaded from browser".getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> uploaded = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port
                            + "/api/v1/files/upload?parentId=" + folderId + "&name=notes.txt"))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "text/html")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(fileBytes))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, uploaded.statusCode(), uploaded.body());
            JsonNode uploadedData = mapper.readTree(uploaded.body()).path("data");
            String fileId = uploadedData.path("itemId").asText();
            assertEquals("text/plain", uploadedData.path("mimeType").asText());

            HttpResponse<String> versions = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/versions"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, versions.statusCode(), versions.body());
            JsonNode versionList = mapper.readTree(versions.body()).path("data");
            assertEquals(1, versionList.size());
            assertEquals(1, versionList.get(0).path("versionNumber").asInt());
            assertTrue(versionList.get(0).path("current").asBoolean());

            HttpResponse<byte[]> historicalDownload = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/versions/1/download"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, historicalDownload.statusCode());
            assertArrayEquals(fileBytes, historicalDownload.body());

            HttpResponse<byte[]> preview = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/preview"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, preview.statusCode());
            assertArrayEquals(fileBytes, preview.body());
            assertTrue(preview.headers().firstValue("Content-Disposition").orElse("").startsWith("inline;"));
            assertEquals("nosniff", preview.headers().firstValue("X-Content-Type-Options").orElse(""));
            HttpResponse<String> unauthenticatedPreview = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/preview"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauthenticatedPreview.statusCode());

            long expiresAt = System.currentTimeMillis() + 24 * 60 * 60 * 1000L;
            HttpResponse<String> createdShare = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/shares"))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(
                            new dto.share.CreateShareLinkRequest(
                                    fileId, "correct horse battery", SharePermission.VIEW_ONLY, expiresAt))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, createdShare.statusCode(), createdShare.body());
            JsonNode createdShareData = mapper.readTree(createdShare.body()).path("data");
            String shareToken = createdShareData.path("shareToken").asText();
            String linkId = createdShareData.path("linkId").asText();
            assertTrue(createdShareData.path("shareUrl").asText().endsWith("/share/" + shareToken));
            assertTrue(shares.findByToken(shareToken).orElseThrow().passwordHash().startsWith("pbkdf2-sha256$"));

            HttpResponse<String> sharePage = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/share/" + shareToken))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, sharePage.statusCode());
            assertTrue(sharePage.body().contains("Mật khẩu chia sẻ"));

            String shareContentUrl = "http://127.0.0.1:" + port
                    + "/api/v1/public-shares/" + shareToken + "/content";
            HttpResponse<String> passwordRequired = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(shareContentUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, passwordRequired.statusCode());
            HttpResponse<String> wrongPassword = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(shareContentUrl))
                    .header("X-Share-Password", "incorrect password")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, wrongPassword.statusCode());
            HttpResponse<byte[]> sharedContent = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(shareContentUrl))
                    .header("X-Share-Password", "correct horse battery")
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, sharedContent.statusCode());
            assertArrayEquals(fileBytes, sharedContent.body());
            assertEquals("true", sharedContent.headers().firstValue("X-Share-Preview").orElse(""));
            assertEquals("no-store", sharedContent.headers().firstValue("Cache-Control").orElse(""));

            HttpResponse<String> listedShares = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/shares"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, listedShares.statusCode());
            assertEquals(shareToken, mapper.readTree(listedShares.body()).path("data").get(0).path("shareToken").asText());

            users.createUser("other-web-test", "other-web-test@privatecloud.local", "other-password",
                    UserRole.USER, AccountTier.FREE, AccountTier.FREE.getDefaultQuotaBytes());
            HttpResponse<String> otherLogin = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"username\":\"other-web-test\",\"password\":\"other-password\",\"deviceId\":\"other-device\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            String otherToken = mapper.readTree(otherLogin.body()).path("data").path("accessToken").asText();
            HttpResponse<String> otherRevoke = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/shares/" + linkId))
                    .header("Authorization", "Bearer " + otherToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, otherRevoke.statusCode());
            HttpResponse<String> deniedDownload = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/download"))
                    .header("Authorization", "Bearer " + otherToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, deniedDownload.statusCode());

            byte[] htmlBytes = "<script>document.body.innerText='unsafe'</script>".getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> htmlUpload = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port
                            + "/api/v1/files/upload?parentId=" + folderId + "&name=page.html"))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "text/html")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(htmlBytes))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, htmlUpload.statusCode(), htmlUpload.body());
            String htmlFileId = mapper.readTree(htmlUpload.body()).path("data").path("itemId").asText();
            HttpResponse<String> activeContentPreview = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + htmlFileId + "/preview"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(415, activeContentPreview.statusCode());
            String ownerId = users.findByAccessToken(accessToken).userId();
            items.ensureSyncedDirectory(ownerId, "/Agent Sync Test");
            HttpResponse<String> syncChanges = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/sync/changes?after=0"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, syncChanges.statusCode(), syncChanges.body());
            JsonNode syncPage = mapper.readTree(syncChanges.body()).path("data");
            assertTrue(syncPage.path("changes").toString().contains("Agent Sync Test"));
            long syncCursor = syncPage.path("nextCursor").asLong();
            assertTrue(items.softDeleteSyncedItemByPath(ownerId, "/Agent Sync Test"));
            HttpResponse<String> syncDelete = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port
                            + "/api/v1/sync/changes?after=" + syncCursor))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, syncDelete.statusCode());
            assertTrue(mapper.readTree(syncDelete.body()).path("data").path("changes")
                    .toString().contains("\"TRASH\""));

            var link = shares.createShareLink(ownerId, htmlFileId, null, SharePermission.VIEW_ONLY, null);
            HttpResponse<String> htmlShare = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/s/" + link.shareToken()))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(415, htmlShare.statusCode());
            assertEquals("PREVIEW_UNSUPPORTED",
                    mapper.readTree(htmlShare.body()).path("errorCode").asText());

            byte[] presentationBytes = "presentation bytes".getBytes(StandardCharsets.UTF_8);
            HttpResponse<String> presentationUpload = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port
                            + "/api/v1/files/upload?parentId=" + folderId + "&name=slides.pptx"))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(presentationBytes))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, presentationUpload.statusCode(), presentationUpload.body());
            String presentationId = mapper.readTree(presentationUpload.body()).path("data").path("itemId").asText();
            var presentationLink = shares.createShareLink(
                    ownerId, presentationId, null, SharePermission.VIEW_ONLY, null);
            HttpResponse<String> presentationPreview = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port
                            + "/api/v1/public-shares/" + presentationLink.shareToken() + "/content"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(415, presentationPreview.statusCode());
            assertEquals("PREVIEW_UNSUPPORTED",
                    mapper.readTree(presentationPreview.body()).path("errorCode").asText());

            HttpResponse<String> fifthWrongPassword = null;
            for (int attempt = 0; attempt < 5; attempt++) {
                fifthWrongPassword = client.send(HttpRequest.newBuilder()
                        .uri(URI.create(shareContentUrl))
                        .header("X-Share-Password", "incorrect password")
                        .GET().build(), HttpResponse.BodyHandlers.ofString());
            }
            assertNotNull(fifthWrongPassword);
            assertEquals(429, fifthWrongPassword.statusCode());
            HttpResponse<String> lockedPassword = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(shareContentUrl))
                    .header("X-Share-Password", "correct horse battery")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(429, lockedPassword.statusCode());

            HttpResponse<String> revoked = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/shares/" + linkId))
                    .header("Authorization", "Bearer " + accessToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, revoked.statusCode());
            HttpResponse<String> revokedAccess = client.send(HttpRequest.newBuilder()
                    .uri(URI.create(shareContentUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, revokedAccess.statusCode());

            HttpResponse<byte[]> downloaded = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + fileId + "/download"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, downloaded.statusCode());
            assertArrayEquals(fileBytes, downloaded.body());

            HttpResponse<String> renamed = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + folderId))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"Archive\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, renamed.statusCode(), renamed.body());
            assertEquals("/Archive/notes.txt",
                    items.findItemByOwner(ownerId, fileId).orElseThrow().relativePath());

            HttpResponse<String> deleted = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + folderId))
                    .header("Authorization", "Bearer " + accessToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deleted.statusCode(), deleted.body());
            assertTrue(items.findItemByOwner(ownerId, fileId).isEmpty());

            HttpResponse<String> trash = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/trash"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, trash.statusCode(), trash.body());
            assertTrue(mapper.readTree(trash.body()).path("data").toString().contains(folderId));

            HttpResponse<String> restored = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/trash/" + folderId + "/restore"))
                    .header("Authorization", "Bearer " + accessToken)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, restored.statusCode(), restored.body());
            assertTrue(items.findItemByOwner(ownerId, fileId).isPresent());

            HttpResponse<String> deletedAgain = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/files/" + folderId))
                    .header("Authorization", "Bearer " + accessToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deletedAgain.statusCode());
            HttpResponse<String> purged = client.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/trash/" + folderId))
                    .header("Authorization", "Bearer " + accessToken)
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, purged.statusCode(), purged.body());
            assertFalse(Files.exists(storage.resolvePhysicalFilePath(fileId, 1)));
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
