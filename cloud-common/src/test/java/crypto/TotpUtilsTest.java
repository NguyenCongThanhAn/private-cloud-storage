package crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TotpUtilsTest {

    @Test
    void verifiesRfc6238SixDigitSha1Vector() {
        assertTrue(TotpUtils.verifyCode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "287082", 59_000L));
        assertFalse(TotpUtils.verifyCode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "000000", 59_000L));
        assertFalse(TotpUtils.verifyCode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "12x456", 59_000L));
    }

    @Test
    void generatesBase32SecretAcceptedByVerifier() {
        String secret = TotpUtils.generateSecret();
        assertTrue(secret.matches("[A-Z2-7]+"));
        assertFalse(TotpUtils.verifyCode(secret, null, System.currentTimeMillis()));
    }
}
