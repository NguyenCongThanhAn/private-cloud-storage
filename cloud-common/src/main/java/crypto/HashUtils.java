package crypto;


import exception.CryptoException;
import exception.StorageException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

public final class HashUtils {

    private static final String SHA_256 = "SHA-256";
    private static final String BASE62_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private HashUtils() {
    }

    /**
     * Khởi tạo bộ băm SHA-256 mới (dùng cho luồng dữ liệu lớn)
     */
    public static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance(SHA_256);
        } catch (NoSuchAlgorithmException e) {
            throw new CryptoException("ALGORITHM_NOT_SUPPORTED", "Không hỗ trợ SHA-256", e);
        }
    }

    /**
     * Băm mảng byte (dùng kiểm tra nhanh từng chunk)
     */
    public static String sha256(byte[] data) {
        MessageDigest digest = newSha256Digest();
        return HexFormat.of().formatHex(digest.digest(data));
    }

    /**
     * Băm chuỗi văn bản (dùng kết hợp với salt để lưu password_hash)
     */
    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Băm toàn bộ file thông qua stream (tối ưu RAM cho file dung lượng lớn)
     */
    public static String sha256(Path filePath) {
        MessageDigest digest = newSha256Digest();
        byte[] buffer = new byte[8192];
        try (InputStream is = Files.newInputStream(filePath)) {
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        } catch (IOException e) {
            throw new StorageException("FILE_HASH_ERROR", "Lỗi khi tính mã băm file: " + filePath, e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Sinh chuỗi token ngẫu nhiên chuẩn bảo mật (dùng làm share_token cho link chia sẻ)
     */
    public static String generateShareToken(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            int index = SECURE_RANDOM.nextInt(BASE62_CHARS.length());
            sb.append(BASE62_CHARS.charAt(index));
        }
        return sb.toString();
    }

    /**
     * Sinh chuỗi Salt ngẫu nhiên (dùng cho password_salt trong bảng users)
     */
    public static String generateSalt(int byteLength) {
        byte[] salt = new byte[byteLength];
        SECURE_RANDOM.nextBytes(salt);
        return HexFormat.of().formatHex(salt);
    }
}
