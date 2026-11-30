package util;


import crypto.HashUtils;
import exception.StorageException;
import model.ChunkMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FileChunkerTest {

    @TempDir
    Path tempDir; // JUnit 5 tự tạo thư mục tạm và xóa sạch sau khi test xong

    @Test
    @DisplayName("Kiểm tra ghi các Chunk không theo thứ tự vẫn ghép thành file chuẩn xác 100%")
    void testOutOfOrderChunkWriting() throws Exception {
        // 1. Tạo dữ liệu file gốc ngẫu nhiên 10MB (gồm 3 chunks: 4MB + 4MB + 2MB)
        int chunkSize = 4 * 1024 * 1024;
        int totalSize = (2 * chunkSize) + (2 * 1024 * 1024);
        byte[] originalFileBytes = new byte[totalSize];
        new Random(42).nextBytes(originalFileBytes);

        // Tách thành 3 mảng byte riêng biệt
        byte[] chunk0Data = new byte[chunkSize];
        byte[] chunk1Data = new byte[chunkSize];
        byte[] chunk2Data = new byte[2 * 1024 * 1024];

        System.arraycopy(originalFileBytes, 0, chunk0Data, 0, chunkSize);
        System.arraycopy(originalFileBytes, chunkSize, chunk1Data, 0, chunkSize);
        System.arraycopy(originalFileBytes, 2 * chunkSize, chunk2Data, 0, chunk2Data.length);

        ChunkMetadata meta0 = new ChunkMetadata(0, 0L, chunk0Data.length, HashUtils.sha256(chunk0Data), false);
        ChunkMetadata meta1 = new ChunkMetadata(1, chunkSize, chunk1Data.length, HashUtils.sha256(chunk1Data), false);
        ChunkMetadata meta2 = new ChunkMetadata(2, 2L * chunkSize, chunk2Data.length, HashUtils.sha256(chunk2Data), false);

        Path targetFile = tempDir.resolve("storage/item-01/v1_video.mp4");

        // 2. Cố tình ghi đảo lộn thứ tự: Chunk #2 -> Chunk #0 -> Chunk #1
        FileChunker.writeChunkData(targetFile, meta2, chunk2Data);
        FileChunker.writeChunkData(targetFile, meta0, chunk0Data);
        FileChunker.writeChunkData(targetFile, meta1, chunk1Data);

        // 3. Đọc lại toàn bộ file đích và đối chiếu từng byte với file gốc
        assertTrue(Files.exists(targetFile));
        byte[] reconstructedBytes = Files.readAllBytes(targetFile);
        assertArrayEquals(originalFileBytes, reconstructedBytes);
    }

    @Test
    @DisplayName("Kiểm tra phát hiện và từ chối Chunk bị hỏng dữ liệu (Sai mã SHA-256)")
    void testCorruptedChunkRejected() {
        byte[] validData = "Dữ liệu gốc ban đầu".getBytes();
        String validHash = HashUtils.sha256(validData);

        // Giả lập dữ liệu bị biến đổi 1 byte trên đường truyền mạng
        byte[] corruptedData = "Dữ liệu gốc bị sửa".getBytes();
        ChunkMetadata meta = new ChunkMetadata(0, 0L, validData.length, validHash, false);

        Path targetFile = tempDir.resolve("storage/corrupted.bin");

        StorageException ex = assertThrows(StorageException.class, () ->
                FileChunker.writeChunkData(targetFile, meta, corruptedData)
        );
        assertEquals("CORRUPTED_CHUNK", ex.getErrorCode());
        assertFalse(Files.exists(targetFile)); // Đảm bảo không tạo file rác khi lỗi
    }
}
