package util;

import crypto.HashUtils;
import exception.StorageException;
import model.ChunkMetadata;
import model.FileMetadata;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

public final class FileChunker {

    public static final int DEFAULT_CHUNK_SIZE = 4 * 1024 * 1024; // 4MB
    private static final int BUFFER_SIZE = 8192;

    private FileChunker() {
    }

    /**
     * Quét file trên ổ cứng, tự động nhận diện MIME type, cắt chunk và tính
     * SHA-256
     */
    public static FileMetadata analyzeFile(Path rootDir, Path filePath, int chunkSize) throws StorageException {
        if (!Files.exists(filePath)) {
            throw new StorageException("FILE_NOT_FOUND", "Không tìm thấy file: " + filePath);
        }

        try {
            String relativePath = PathUtils.toRelativePath(rootDir, filePath);
            String itemName = PathUtils.extractItemName(relativePath);
            long lastModified = Files.getLastModifiedTime(filePath).toMillis();

            if (Files.isDirectory(filePath)) {
                return FileMetadata.forDirectory(null, null, relativePath, itemName, lastModified);
            }

            String mimeType = MimeTypeUtils.detectMimeType(filePath);
            long fileSize = Files.size(filePath);
            List<ChunkMetadata> chunks = new ArrayList<>();

            MessageDigest fileDigest = HashUtils.newSha256Digest();
            MessageDigest chunkDigest = HashUtils.newSha256Digest();

            byte[] buffer = new byte[BUFFER_SIZE];
            int chunkIndex = 0;
            long currentChunkOffset = 0;
            int currentChunkBytesRead = 0;

            try (InputStream is = Files.newInputStream(filePath)) {
                int bytesRead;
                while ((bytesRead = is.read(buffer)) != -1) {
                    int bufferPos = 0;

                    while (bufferPos < bytesRead) {
                        int spaceLeftInChunk = chunkSize - currentChunkBytesRead;
                        int bytesToProcess = Math.min(bytesRead - bufferPos, spaceLeftInChunk);

                        fileDigest.update(buffer, bufferPos, bytesToProcess);
                        chunkDigest.update(buffer, bufferPos, bytesToProcess);

                        currentChunkBytesRead += bytesToProcess;
                        bufferPos += bytesToProcess;

                        if (currentChunkBytesRead == chunkSize) {
                            String chunkHash = HexFormat.of().formatHex(chunkDigest.digest());
                            chunks.add(new ChunkMetadata(chunkIndex, currentChunkOffset, currentChunkBytesRead, chunkHash, false));

                            chunkIndex++;
                            currentChunkOffset += currentChunkBytesRead;
                            currentChunkBytesRead = 0;
                        }
                    }
                }

                if (currentChunkBytesRead > 0 || fileSize == 0) {
                    String chunkHash = HexFormat.of().formatHex(chunkDigest.digest());
                    chunks.add(new ChunkMetadata(chunkIndex, currentChunkOffset, currentChunkBytesRead, chunkHash, false));
                }
            }

            String totalFileHash = HexFormat.of().formatHex(fileDigest.digest());

            return new FileMetadata(
                    null,
                    null,
                    relativePath,
                    itemName,
                    mimeType,
                    false,
                    1,
                    fileSize,
                    totalFileHash,
                    lastModified,
                    false,
                    chunks
            );
        } catch (IOException e) {
            throw new StorageException("FILE_READ_ERROR", "Lỗi khi đọc và phân tích file: " + filePath, e);
        }
    }

    /**
     * Đọc dữ liệu nhị phân của một chunk cụ thể từ file
     */
    public static byte[] readChunkData(Path filePath, ChunkMetadata chunk) throws StorageException {
        byte[] data = new byte[chunk.chunkSize()];
        try (FileChannel channel = FileChannel.open(filePath, StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.wrap(data);
            long position = chunk.offset();
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer, position);
                if (read == -1) {
                    break;
                }
                position += read;
            }
            return data;
        } catch (IOException e) {
            throw new StorageException("CHUNK_READ_ERROR", "Lỗi đọc chunk #" + chunk.chunkIndex() + " từ file: " + filePath, e);
        }
    }

    /**
     * Ghi một chunk nhận được từ mạng vào đúng vị trí offset trên Storage Node
     */
    public static void writeChunkData(Path targetFilePath, ChunkMetadata chunk, byte[] data) throws StorageException {
        String actualHash = HashUtils.sha256(data);
        if (!actualHash.equalsIgnoreCase(chunk.chunkHash())) {
            throw new StorageException("CORRUPTED_CHUNK", "Chunk #" + chunk.chunkIndex() + " bị hỏng dữ liệu (Sai mã SHA-256).");
        }

        try {
            if (targetFilePath.getParent() != null) {
                Files.createDirectories(targetFilePath.getParent());
            }

            try (FileChannel channel = FileChannel.open(targetFilePath, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) {
                    channel.write(buffer, chunk.offset() + buffer.position());
                }
            }
        } catch (IOException e) {
            throw new StorageException("CHUNK_WRITE_ERROR", "Lỗi ghi chunk #" + chunk.chunkIndex() + " xuống ổ đĩa: " + targetFilePath, e);
        }
    }
}
