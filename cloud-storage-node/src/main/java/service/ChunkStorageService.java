package service;

import config.NodeConfig;
import exception.StorageException;
import model.ChunkMetadata;
import protocol.binary.BinarySerializer;
import util.FileChunker;
import util.PathUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

public class ChunkStorageService {

    private final NodeConfig config;

    public ChunkStorageService(NodeConfig config) {
        this.config = config;
    }

    public Path resolvePhysicalFilePath(String itemId, int versionNumber) {
        String safeRelative = "/" + itemId + "/v" + versionNumber + ".dat";
        return PathUtils.resolveSafePath(config.getStorageDir(), safeRelative);
    }

    public void saveIncomingChunk(BinarySerializer.ChunkPacketPayload packetPayload) throws StorageException {
        byte[] data = packetPayload.chunkData();

        long freeDisk = config.getStorageDir().toFile().getFreeSpace();
        if (freeDisk < data.length) {
            throw new StorageException("NODE_STORAGE_FULL", "Ổ cứng trên Node " + config.getNodeName() + " đã đầy.");
        }

        Path targetFile = resolvePhysicalFilePath(packetPayload.itemId(), packetPayload.versionNumber());
        FileChunker.writeChunkData(targetFile, packetPayload.metadata(), data);
    }

    public byte[] readChunk(String itemId, int versionNumber, ChunkMetadata chunkMeta) throws StorageException {
        Path targetFile = resolvePhysicalFilePath(itemId, versionNumber);
        if (!Files.exists(targetFile)) {
            throw new StorageException("FILE_NOT_FOUND", "Không tìm thấy dữ liệu vật lý cho item: " + itemId);
        }
        return FileChunker.readChunkData(targetFile, chunkMeta);
    }

    public boolean deleteItemStorage(String itemId) {
        Path itemDir = PathUtils.resolveSafePath(config.getStorageDir(), "/" + itemId);
        if (!Files.exists(itemDir)) return true;
        try (Stream<Path> walk = Files.walk(itemDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {}
            });
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public long calculateUsedStorageBytes() {
        Path root = config.getStorageDir();
        if (!Files.exists(root)) return 0L;
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                       .mapToLong(p -> p.toFile().length())
                       .sum();
        } catch (IOException e) {
            return 0L;
        }
    }
}
