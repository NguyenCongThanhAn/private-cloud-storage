package crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SharePasswordHasherTest {

    @Test
    void hashesPasswordsWithUniqueSaltsAndVerifiesWithoutPlaintextStorage() {
        String first = SharePasswordHasher.hash("correct horse battery");
        String second = SharePasswordHasher.hash("correct horse battery");

        assertNotEquals(first, second);
        assertTrue(first.startsWith("pbkdf2-sha256$"));
        assertTrue(SharePasswordHasher.verify("correct horse battery", first));
        assertFalse(SharePasswordHasher.verify("wrong password", first));
    }

    @Test
    void verifiesLegacyShareHashesForTransparentUpgrade() {
        String legacy = HashUtils.sha256("legacy-share-password");

        assertTrue(SharePasswordHasher.verify("legacy-share-password", legacy));
        assertFalse(SharePasswordHasher.verify("wrong password", legacy));
    }
}
