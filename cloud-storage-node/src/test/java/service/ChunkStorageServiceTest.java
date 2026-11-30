package service;


import config.NodeConfig;
import crypto.HashUtils;
import exception.StorageException;
import model.ChunkMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import protocol.binary.BinarySerializer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ChunkStorageServiceTest {

    @TempDir
    Path tempDir;

    private ChunkStorageService storageService;

    @BeforeEach
    void setUp() {
        NodeConfig config = NodeConfig.loadOrCreate(tempDir.toString());
        this.storageService = new ChunkStorageService(config);
    }

    @Test
    void testSaveAndReadChunkSuccess() {
        byte[] sampleData = "Du lieu kiem thu he thong luu tru phan tan 4MB chunk".getBytes(StandardCharsets.UTF_8);
        String validHash = HashUtils.sha256(sampleData);

        ChunkMetadata meta = new ChunkMetadata(0, 0L, sampleData.length, validHash, false);
        BinarySerializer.ChunkPacketPayload payload = new BinarySerializer.ChunkPacketPayload(
                "item-test-001", 1, meta, sampleData
        );

        assertDoesNotThrow(() -> storageService.saveIncomingChunk(payload));

        byte[] readBack = storageService.readChunk("item-test-001", 1, meta);
        assertArrayEquals(sampleData, readBack);
        assertEquals(sampleData.length, storageService.calculateUsedStorageBytes());
    }

    @Test
    void testSaveChunkCorruptedHashThrowsException() {
        byte[] sampleData = "Du lieu goc".getBytes(StandardCharsets.UTF_8);
        String fakeWrongHash = "0000000000000000000000000000000000000000000000000000000000000000";

        ChunkMetadata meta = new ChunkMetadata(0, 0L, sampleData.length, fakeWrongHash, false);
        BinarySerializer.ChunkPacketPayload payload = new BinarySerializer.ChunkPacketPayload(
                "item-corrupt", 1, meta, sampleData
        );

        assertThrows(StorageException.class, () -> storageService.saveIncomingChunk(payload));
    }

    @Test
    void testPathTraversalBlocked() {
        assertThrows(Exception.class, () -> storageService.resolvePhysicalFilePath("../../Windows/System32", 1));
    }
}
