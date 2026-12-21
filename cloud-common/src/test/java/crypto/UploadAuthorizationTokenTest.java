package crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UploadAuthorizationTokenTest {

    @Test
    void authorizationIsBoundToAgentItemVersionAndNode() {
        String fingerprint = UploadAuthorizationToken.fingerprint("agent-access-token");
        String token = UploadAuthorizationToken.issue(
                "cluster-secret", "user-1", "item-1", 2, "node-1", 10_000L, fingerprint);
        String downloadToken = UploadAuthorizationToken.issueForDownload(
                "cluster-secret", "user-1", "item-1", 2, "node-1", 10_000L, fingerprint);

        assertTrue(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-1", "item-1", 2, "node-1", fingerprint, 9_000L));
        assertFalse(UploadAuthorizationToken.isValidForDownload(
                token, "cluster-secret", "user-1", "item-1", 2, "node-1", fingerprint, 9_000L));
        assertTrue(UploadAuthorizationToken.isValidForDownload(
                downloadToken, "cluster-secret", "user-1", "item-1", 2, "node-1", fingerprint, 9_000L));
        assertTrue(UploadAuthorizationToken.isValid(
                token, "cluster-secret", null, "item-1", 2, "node-1", fingerprint, 9_000L));
        assertFalse(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-2", "item-1", 2, "node-1", fingerprint, 9_000L));
        assertFalse(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-1", "item-2", 2, "node-1", fingerprint, 9_000L));
        assertFalse(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-1", "item-1", 2, "node-2", fingerprint, 9_000L));
        assertFalse(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-1", "item-1", 2, "node-1",
                UploadAuthorizationToken.fingerprint("different-agent-token"), 9_000L));
        assertFalse(UploadAuthorizationToken.isValid(
                token, "cluster-secret", "user-1", "item-1", 2, "node-1", fingerprint, 10_001L));
        assertFalse(UploadAuthorizationToken.isValid(
                token + "tampered", "cluster-secret", "user-1", "item-1", 2, "node-1", fingerprint, 9_000L));
    }
}
