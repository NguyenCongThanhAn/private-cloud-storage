package crypto;

import exception.CryptoException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.Base64;

public final class EncryptionUtils {

    private static final String ALGORITHM = "AES";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_SIZE_BITS = 256;
    private static final int IV_LENGTH_BYTES = 12;   // Chuẩn khuyến nghị cho GCM
    private static final int TAG_LENGTH_BITS = 128;  // Độ dài thẻ xác thực toàn vẹn
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private EncryptionUtils() {
    }

    /**
     * Tạo khóa bí mật AES-256 ngẫu nhiên mới
     */
    public static SecretKey generateKey() {
        try {
            KeyGenerator keyGen = KeyGenerator.getInstance(ALGORITHM);
            keyGen.init(KEY_SIZE_BITS, SECURE_RANDOM);
            return keyGen.generateKey();
        } catch (GeneralSecurityException e) {
            throw new CryptoException("KEY_GENERATION_FAILED", "Không thể tạo khóa bí mật AES-256", e);
        }
    }

    /**
     * Dẫn xuất khóa AES-256 từ mật khẩu người dùng và chuỗi salt (PBKDF2)
     */
    public static SecretKey deriveKeyFromPassword(char[] password, byte[] salt) {
        if (password == null || password.length == 0) {
            throw new CryptoException("INVALID_PASSWORD", "Mật khẩu dẫn xuất khóa không được để trống");
        }
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            KeySpec spec = new PBEKeySpec(password, salt, 65536, KEY_SIZE_BITS);
            byte[] keyBytes = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, ALGORITHM);
        } catch (GeneralSecurityException e) {
            throw new CryptoException("KEY_DERIVATION_FAILED", "Lỗi khi tạo khóa mã hóa từ mật khẩu", e);
        }
    }

    /**
     * Mã hóa mảng byte (VD: dữ liệu 1 chunk).
     * Kết quả trả về đã tự động gắn kèm 12 byte IV ở đầu mảng để tiện giải mã.
     */
    public static byte[] encrypt(byte[] plainData, SecretKey key) {
        if (plainData == null || key == null) {
            throw new CryptoException("INVALID_ENCRYPT_INPUT", "Dữ liệu gốc hoặc khóa mã hóa bị null");
        }
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            SECURE_RANDOM.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            GCMParameterSpec parameterSpec = new GCMParameterSpec(TAG_LENGTH_BITS, iv);
            cipher.init(Cipher.ENCRYPT_MODE, key, parameterSpec);

            byte[] cipherText = cipher.doFinal(plainData);

            ByteBuffer byteBuffer = ByteBuffer.allocate(iv.length + cipherText.length);
            byteBuffer.put(iv);
            byteBuffer.put(cipherText);
            return byteBuffer.array();
        } catch (GeneralSecurityException e) {
            throw new CryptoException("ENCRYPTION_FAILED", "Lỗi trong quá trình mã hóa dữ liệu AES-GCM", e);
        }
    }

    /**
     * Giải mã mảng byte đã được mã hóa bởi hàm encrypt()
     */
    public static byte[] decrypt(byte[] encryptedPayload, SecretKey key) {
        if (encryptedPayload == null || encryptedPayload.length < IV_LENGTH_BYTES) {
            throw new CryptoException("INVALID_ENCRYPTED_PAYLOAD", "Gói dữ liệu mã hóa không hợp lệ hoặc quá ngắn");
        }
        if (key == null) {
            throw new CryptoException("INVALID_DECRYPT_KEY", "Khóa giải mã không được để null");
        }
        try {
            ByteBuffer byteBuffer = ByteBuffer.wrap(encryptedPayload);
            byte[] iv = new byte[IV_LENGTH_BYTES];
            byteBuffer.get(iv);

            byte[] cipherText = new byte[byteBuffer.remaining()];
            byteBuffer.get(cipherText);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            GCMParameterSpec parameterSpec = new GCMParameterSpec(TAG_LENGTH_BITS, iv);
            cipher.init(Cipher.DECRYPT_MODE, key, parameterSpec);

            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException e) {
            throw new CryptoException("DECRYPTION_FAILED", "Giải mã thất bại: Sai khóa hoặc dữ liệu đã bị sửa đổi", e);
        }
    }

    public static String keyToBase64(SecretKey key) {
        if (key == null) {
            throw new CryptoException("INVALID_KEY", "Khóa bí mật bị null");
        }
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static SecretKey keyFromBase64(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new CryptoException("INVALID_BASE64_KEY", "Chuỗi khóa Base64 không hợp lệ");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Key);
            return new SecretKeySpec(decoded, ALGORITHM);
        } catch (IllegalArgumentException e) {
            throw new CryptoException("INVALID_BASE64_KEY", "Không thể giải mã chuỗi khóa Base64", e);
        }
    }
}
