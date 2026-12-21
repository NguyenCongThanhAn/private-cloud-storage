package crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.GeneralSecurityException;
import java.util.Base64;

public final class UploadAuthorizationToken {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private UploadAuthorizationToken() {}

    public static String fingerprint(String accessToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(accessToken.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public static String issue(
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            long expiresAt,
            String agentFingerprint
    ) {
        return issueForPurpose(
                "UPLOAD", clusterSecret, userId, itemId, version, targetNodeId, expiresAt, agentFingerprint);
    }

    public static String issueForDownload(
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            long expiresAt,
            String agentFingerprint
    ) {
        return issueForPurpose(
                "DOWNLOAD", clusterSecret, userId, itemId, version, targetNodeId, expiresAt, agentFingerprint);
    }

    private static String issueForPurpose(
            String purpose,
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            long expiresAt,
            String agentFingerprint
    ) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeUTF(purpose);
                out.writeUTF(userId);
                out.writeUTF(itemId);
                out.writeInt(version);
                out.writeUTF(targetNodeId);
                out.writeLong(expiresAt);
                out.writeUTF(agentFingerprint);
            }
            byte[] payload = bytes.toByteArray();
            byte[] signature = sign(clusterSecret, payload);
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return encoder.encodeToString(payload) + "." + encoder.encodeToString(signature);
        } catch (Exception e) {
            throw new IllegalStateException("Could not issue upload authorization token", e);
        }
    }

    public static boolean isValid(
            String token,
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            String agentFingerprint,
            long now
    ) {
        return isValidForPurpose(
                "UPLOAD", token, clusterSecret, userId, itemId, version, targetNodeId, agentFingerprint, now);
    }

    public static boolean isValidForUploadAbort(
            String token,
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            String agentFingerprint,
            long now
    ) {
        return isValidForPurpose(
                "UPLOAD", token, clusterSecret, userId, itemId, version, targetNodeId, agentFingerprint, now);
    }

    public static boolean isValidForDownload(
            String token,
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            String agentFingerprint,
            long now
    ) {
        return isValidForPurpose(
                "DOWNLOAD", token, clusterSecret, userId, itemId, version, targetNodeId, agentFingerprint, now);
    }

    private static boolean isValidForPurpose(
            String purpose,
            String token,
            String clusterSecret,
            String userId,
            String itemId,
            int version,
            String targetNodeId,
            String agentFingerprint,
            long now
    ) {
        if (token == null || clusterSecret == null || clusterSecret.isBlank()) {
            return false;
        }
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 2) {
                return false;
            }
            Base64.Decoder decoder = Base64.getUrlDecoder();
            byte[] payload = decoder.decode(parts[0]);
            byte[] signature = decoder.decode(parts[1]);
            if (!MessageDigest.isEqual(sign(clusterSecret, payload), signature)) {
                return false;
            }
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
                String tokenPurpose = in.readUTF();
                String tokenUserId = in.readUTF();
                String tokenItemId = in.readUTF();
                int tokenVersion = in.readInt();
                String tokenTargetNodeId = in.readUTF();
                long expiresAt = in.readLong();
                String tokenFingerprint = in.readUTF();
                return in.available() == 0
                        && tokenPurpose.equals(purpose)
                        && expiresAt >= now
                        && (userId == null || tokenUserId.equals(userId))
                        && tokenItemId.equals(itemId)
                        && tokenVersion == version
                        && tokenTargetNodeId.equals(targetNodeId)
                        && tokenFingerprint.equals(agentFingerprint);
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] sign(String secret, byte[] payload) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(HMAC_ALGORITHM);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
        return mac.doFinal(payload);
    }
}
