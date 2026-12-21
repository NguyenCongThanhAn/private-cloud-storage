package util;

import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

public final class TlsContextFactory {

    private TlsContextFactory() {
    }

    public static SSLContext createServerContext(Path keyStorePath, String keyStorePassword) {
        if (keyStorePath == null || !Files.isRegularFile(keyStorePath)
                || keyStorePassword == null || keyStorePassword.isEmpty()) {
            throw new IllegalStateException("TLS requires a readable keystore and a non-empty keystore password.");
        }
        try {
            KeyStore keyStore = loadKeyStore(keyStorePath, keyStorePassword);
            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(keyStore, keyStorePassword.toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keyManagers.getKeyManagers(), null, null);
            return context;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Unable to initialize TLS server context.", e);
        }
    }

    public static SSLContext createClientContext(Path trustStorePath, String trustStorePassword) {
        try {
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            if (trustStorePath == null || trustStorePath.toString().isBlank()) {
                trustManagers.init((KeyStore) null);
            } else {
                if (!Files.isRegularFile(trustStorePath) || trustStorePassword == null) {
                    throw new IllegalStateException("TLS truststore is missing or has no password.");
                }
                trustManagers.init(loadKeyStore(trustStorePath, trustStorePassword));
            }
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustManagers.getTrustManagers(), null);
            return context;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Unable to initialize TLS client context.", e);
        }
    }

    public static ServerSocket createServerSocket(int port, Path keyStorePath, String keyStorePassword) throws IOException {
        ServerSocketFactory factory = createServerContext(keyStorePath, keyStorePassword).getServerSocketFactory();
        return factory.createServerSocket(port);
    }

    public static Socket createClientSocket(String host, int port, Path trustStorePath, String trustStorePassword)
            throws IOException {
        SocketFactory factory = createClientContext(trustStorePath, trustStorePassword).getSocketFactory();
        Socket socket = factory.createSocket(host, port);
        ((javax.net.ssl.SSLSocket) socket).startHandshake();
        return socket;
    }

    private static KeyStore loadKeyStore(Path path, String password) throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        try (var input = Files.newInputStream(path)) {
            keyStore.load(input, password.toCharArray());
        }
        return keyStore;
    }
}
