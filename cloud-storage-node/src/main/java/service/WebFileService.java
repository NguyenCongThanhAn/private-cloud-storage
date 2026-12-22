package service;

import config.NodeConfig;
import crypto.HashUtils;
import crypto.UploadAuthorizationToken;
import dto.auth.UserProfileResponse;
import dto.handshake.HandshakeRequest;
import exception.NetworkNodeException;
import exception.StorageException;
import model.ChunkMetadata;
import model.FileMetadata;
import model.NodeInfo;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import repository.CloudItemRepository;
import repository.NodeRepository;
import util.FileChunker;
import util.MimeTypeUtils;
import util.NetworkIpUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.HexFormat;

public final class WebFileService {

    private static final long AUTHORIZATION_LIFETIME_MS = 60 * 60 * 1000L;

    private final NodeConfig config;
    private final NodeRepository nodeRepository;
    private final CloudItemRepository itemRepository;
    private final ChunkStorageService localStorage;

    public WebFileService(
            NodeConfig config,
            NodeRepository nodeRepository,
            CloudItemRepository itemRepository,
            ChunkStorageService localStorage
    ) {
        this.config = config;
        this.nodeRepository = nodeRepository;
        this.itemRepository = itemRepository;
        this.localStorage = localStorage;
    }

    public FileMetadata upload(
            String ownerId,
            String accessToken,
            UserProfileResponse profile,
            String parentId,
            String itemName,
            InputStream input
    ) {
        Path stagingFile = null;
        String itemId = UUID.randomUUID().toString();
        NodeInfo target = null;
        String authorization = null;
        String reservationId = null;
        boolean metadataCommitted = false;
        try {
            long remainingQuota = Math.max(0, profile.storageQuota() - profile.usedStorage());
            stagingFile = Files.createTempFile("private-cloud-upload-", ".tmp");
            long size = copyWithinQuota(input, stagingFile, remainingQuota);
            reservationId = itemRepository.reserveStorage(ownerId, size);
            if (!itemRepository.ownsDirectory(ownerId, parentId)) {
                throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy thư mục đích.");
            }
            if (itemRepository.siblingNameExists(ownerId, parentId, itemName)) {
                throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục cùng tên trong thư mục.");
            }

            String parentPath = parentId == null || parentId.isBlank()
                    ? "/"
                    : itemRepository.findItemByOwner(ownerId, parentId)
                            .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy thư mục đích."))
                            .relativePath();
            String relativePath = ("/".equals(parentPath) ? "" : parentPath) + "/" + itemName;
            FileMetadata analyzed = FileChunker.analyzeFile(
                    stagingFile.getParent(), stagingFile, CloudConstants.DEFAULT_CHUNK_SIZE);
            String resolvedMime = MimeTypeUtils.detectByFileName(itemName);
            FileMetadata metadata = new FileMetadata(
                    itemId,
                    parentId == null || parentId.isBlank() ? null : parentId,
                    relativePath,
                    itemName,
                    resolvedMime,
                    false,
                    1,
                    size,
                    analyzed.fileHash(),
                    System.currentTimeMillis(),
                    false,
                    analyzed.chunks()
            );

            nodeRepository.upsertNode(config.toCurrentNodeInfo(
                    NetworkIpUtils.getLocalLanIp(),
                    config.resolvePublicTcpEndpoint(null),
                    NodeInfo.NodeStatus.ONLINE));
            target = nodeRepository.findBestAvailableNode(size)
                    .orElseThrow(() -> new StorageException(
                            "NODE_STORAGE_FULL", "Không có Storage Node đủ dung lượng."));
            String agentFingerprint = UploadAuthorizationToken.fingerprint(accessToken);
            authorization = UploadAuthorizationToken.issue(
                    config.getClusterSecret(),
                    ownerId,
                    itemId,
                    1,
                    target.nodeId(),
                    System.currentTimeMillis() + AUTHORIZATION_LIFETIME_MS,
                    agentFingerprint);
            transferUpload(stagingFile, metadata, target, accessToken, authorization);
            if (!itemRepository.ownsDirectory(ownerId, parentId)) {
                throw new NetworkNodeException("FILE_NOT_FOUND", "Thư mục đích không còn khả dụng.");
            }
            if (itemRepository.siblingNameExists(ownerId, parentId, itemName)) {
                throw new NetworkNodeException("INVALID_REQUEST", "Đã tồn tại mục cùng tên trong thư mục.");
            }
            String finalParentPath = parentId == null || parentId.isBlank()
                    ? "/"
                    : itemRepository.findItemByOwner(ownerId, parentId)
                            .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Thư mục đích không còn khả dụng."))
                            .relativePath();
            FileMetadata committedMetadata = new FileMetadata(
                    metadata.itemId(),
                    metadata.parentId(),
                    ("/".equals(finalParentPath) ? "" : finalParentPath) + "/" + itemName,
                    metadata.itemName(),
                    metadata.mimeType(),
                    false,
                    metadata.versionNumber(),
                    metadata.fileSize(),
                    metadata.fileHash(),
                    metadata.lastModified(),
                    false,
                    metadata.chunks()
            );
            itemRepository.recordSyncedFileVersion(ownerId, committedMetadata, target.nodeId(), "web");
            metadataCommitted = true;
            return committedMetadata;
        } catch (IOException e) {
            throw new NetworkNodeException("UPLOAD_NETWORK_ERROR", "Không thể đọc hoặc truyền tệp lên cụm lưu trữ.", e);
        } finally {
            if (!metadataCommitted && target != null) {
                cleanupPartialUpload(itemId, 1, target, accessToken, authorization);
            }
            itemRepository.releaseStorageReservation(reservationId);
            if (stagingFile != null) {
                try {
                    Files.deleteIfExists(stagingFile);
                } catch (IOException e) {
                    System.err.println("[Web Upload] Không thể xóa tệp tạm: " + e.getMessage());
                }
            }
        }
    }

    public FileMetadata findOwnedFile(String ownerId, String itemId) {
        if (itemRepository.findOwnerId(itemId).filter(ownerId::equals).isEmpty()) {
            throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin.");
        }
        return itemRepository.findFileLocation(itemId)
                .map(CloudItemRepository.StoredFileLocation::metadata)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin."));
    }

    public void download(
            String ownerId,
            String accessToken,
            String itemId,
            OutputStream output
    ) throws IOException {
        download(ownerId, accessToken, itemId, null, output);
    }

    public void download(
            String ownerId,
            String accessToken,
            String itemId,
            Integer versionNumber,
            OutputStream output
    ) throws IOException {
        if (itemRepository.findOwnerId(itemId).filter(ownerId::equals).isEmpty()) {
            throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin.");
        }
        CloudItemRepository.StoredFileLocation location = (versionNumber == null
                ? itemRepository.findFileLocation(itemId)
                : itemRepository.findFileVersionLocation(ownerId, itemId, versionNumber))
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy dữ liệu tệp tin."));
        FileMetadata metadata = location.metadata();
        if (metadata.directory()) {
            throw new NetworkNodeException("INVALID_REQUEST", "Không thể tải thư mục như một tệp.");
        }

        MessageDigest digest = HashUtils.newSha256Digest();
        DigestOutputStream verifiedOutput = new DigestOutputStream(output, digest);
        if (config.getNodeId().equals(location.storageNode().nodeId())) {
            Path file = localStorage.resolvePhysicalFilePath(itemId, metadata.versionNumber());
            try (InputStream input = Files.newInputStream(file)) {
                input.transferTo(verifiedOutput);
            }
        } else {
            transferDownload(ownerId, accessToken, location.storageNode(), metadata, verifiedOutput);
        }
        verifiedOutput.flush();
        String downloadedHash = HexFormat.of().formatHex(digest.digest());
        if (metadata.fileHash() != null && !metadata.fileHash().isBlank()
                && !metadata.fileHash().equalsIgnoreCase(downloadedHash)) {
            throw new StorageException("CORRUPTED_CHUNK", "Tệp tải xuống không khớp mã SHA-256 đã lưu.");
        }
    }

    public List<CloudItemRepository.FileVersionInfo> findOwnedFileVersions(String ownerId, String itemId) {
        if (itemRepository.findOwnerId(itemId).filter(ownerId::equals).isEmpty()) {
            throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin.");
        }
        return itemRepository.findFileVersions(ownerId, itemId);
    }

    public void permanentlyDeleteTrashItem(String ownerId, String itemId) {
        if (itemRepository.findTrashItems(ownerId).stream()
                .noneMatch(item -> item.metadata().itemId().equals(itemId))) {
            throw new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy mục trong thùng rác.");
        }
        deleteStoredTrashData(ownerId, itemId);
        itemRepository.permanentlyDeleteTrashItem(ownerId, itemId);
    }

    public void purgeExpiredTrash() {
        long retention = java.time.Duration.ofDays(90).toMillis();
        long cutoff = System.currentTimeMillis() - retention;
        for (CloudItemRepository.ExpiredTrashItem item : itemRepository.findExpiredTrashItems(cutoff)) {
            deleteStoredTrashData(item.ownerId(), item.itemId());
            itemRepository.permanentlyDeleteTrashItem(item.ownerId(), item.itemId());
        }
    }

    private void deleteStoredTrashData(String ownerId, String itemId) {
        for (CloudItemRepository.TrashStorageTarget target
                : itemRepository.findTrashStorageTargets(ownerId, itemId)) {
            if (config.getNodeId().equals(target.storageNode().nodeId())) {
                if (!localStorage.deleteItemStorage(target.itemId())) {
                    throw new StorageException("CHUNK_WRITE_ERROR", "Không thể xóa dữ liệu tệp trên node hiện tại.");
                }
                continue;
            }
            try (Socket socket = connect(target.storageNode());
                 OutputStream output = socket.getOutputStream();
                 InputStream input = socket.getInputStream()) {
                socket.setSoTimeout(15_000);
                performClusterHandshake(output, input);
                BinaryPacketCodec.writeFrame(
                        output,
                        PacketType.ITEM_STORAGE_DELETE,
                        BinaryPacketCodec.FLAG_NONE,
                        target.itemId().getBytes(StandardCharsets.UTF_8));
                BinaryPacketCodec.BinaryFrame response = BinaryPacketCodec.readFrame(input);
                if (response.type() != PacketType.CHUNK_ACK
                        || !BinarySerializer.decodeChunkAck(response.payload()).success()) {
                    throw new StorageException("CHUNK_WRITE_ERROR", "Storage node từ chối xóa dữ liệu tệp.");
                }
            } catch (IOException e) {
                throw new StorageException("NODE_OFFLINE", "Không thể xóa dữ liệu trên storage node.", e);
            }
        }
    }

    public FileMetadata findShareableFile(String itemId) {
        CloudItemRepository.StoredFileLocation location = itemRepository.findFileLocation(itemId)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy tệp tin."));
        if (location.metadata().directory()) {
            throw new NetworkNodeException("INVALID_REQUEST", "Không thể chia sẻ thư mục.");
        }
        return location.metadata();
    }

    public void downloadShared(String itemId, OutputStream output) throws IOException {
        CloudItemRepository.StoredFileLocation location = itemRepository.findFileLocation(itemId)
                .orElseThrow(() -> new NetworkNodeException("FILE_NOT_FOUND", "Không tìm thấy dữ liệu tệp tin."));
        FileMetadata metadata = location.metadata();
        if (metadata.directory()) {
            throw new NetworkNodeException("INVALID_REQUEST", "Không thể tải thư mục như một tệp.");
        }

        MessageDigest digest = HashUtils.newSha256Digest();
        DigestOutputStream verifiedOutput = new DigestOutputStream(output, digest);
        if (config.getNodeId().equals(location.storageNode().nodeId())) {
            Path file = localStorage.resolvePhysicalFilePath(itemId, metadata.versionNumber());
            try (InputStream input = Files.newInputStream(file)) {
                input.transferTo(verifiedOutput);
            }
        } else {
            transferSharedDownload(location.storageNode(), metadata, verifiedOutput);
        }
        verifiedOutput.flush();
        String downloadedHash = HexFormat.of().formatHex(digest.digest());
        if (metadata.fileHash() != null && !metadata.fileHash().isBlank()
                && !metadata.fileHash().equalsIgnoreCase(downloadedHash)) {
            throw new StorageException("CORRUPTED_CHUNK", "Tệp tải xuống không khớp mã SHA-256 đã lưu.");
        }
    }

    private long copyWithinQuota(InputStream input, Path destination, long quotaRemaining) throws IOException {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream output = Files.newOutputStream(destination)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read == 0) continue;
                if (total > quotaRemaining - read) {
                    throw new NetworkNodeException("QUOTA_EXCEEDED", "Tệp vượt quá dung lượng còn lại của tài khoản.");
                }
                output.write(buffer, 0, read);
                total += read;
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(destination);
            throw e;
        }
        return total;
    }

    private void transferUpload(
            Path file,
            FileMetadata metadata,
            NodeInfo target,
            String accessToken,
            String authorization
    ) throws IOException {
        if (config.getNodeId().equals(target.nodeId())) {
            for (ChunkMetadata chunk : metadata.chunks()) {
                byte[] data = FileChunker.readChunkData(file, chunk);
                localStorage.saveIncomingChunk(new BinarySerializer.ChunkPacketPayload(
                        metadata.itemId(), metadata.versionNumber(), chunk, data, authorization));
            }
            return;
        }

        try (Socket socket = connect(target);
             OutputStream output = socket.getOutputStream();
             InputStream input = socket.getInputStream()) {
            socket.setSoTimeout(60_000);
            performAgentHandshake(output, input, accessToken);
            for (ChunkMetadata chunk : metadata.chunks()) {
                byte[] data = FileChunker.readChunkData(file, chunk);
                BinarySerializer.ChunkPacketPayload payload = new BinarySerializer.ChunkPacketPayload(
                        metadata.itemId(), metadata.versionNumber(), chunk, data, authorization);
                PacketSender.sendChunkUpload(output, payload, BinaryPacketCodec.FLAG_NONE);
                BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(input);
                if (frame.type() != PacketType.CHUNK_ACK) {
                    throw new StorageException("UPLOAD_FAILED", "Storage Node không xác nhận mảnh tải lên.");
                }
                if (!BinarySerializer.decodeChunkAck(frame.payload()).success()) {
                    throw new StorageException("CHUNK_WRITE_ERROR", "Storage Node từ chối ghi mảnh dữ liệu.");
                }
            }
        }
    }

    private void transferDownload(
            String ownerId,
            String accessToken,
            NodeInfo source,
            FileMetadata metadata,
            OutputStream output
    ) throws IOException {
        String authorization = UploadAuthorizationToken.issueForDownload(
                config.getClusterSecret(),
                ownerId,
                metadata.itemId(),
                metadata.versionNumber(),
                source.nodeId(),
                System.currentTimeMillis() + AUTHORIZATION_LIFETIME_MS,
                UploadAuthorizationToken.fingerprint(accessToken));
        try (Socket socket = connect(source);
             OutputStream socketOutput = socket.getOutputStream();
             InputStream socketInput = socket.getInputStream()) {
            socket.setSoTimeout(60_000);
            performAgentHandshake(socketOutput, socketInput, accessToken);
            int index = 0;
            for (long offset = 0; offset < metadata.fileSize(); offset += CloudConstants.DEFAULT_CHUNK_SIZE) {
                int size = (int) Math.min(CloudConstants.DEFAULT_CHUNK_SIZE, metadata.fileSize() - offset);
                ChunkMetadata chunk = new ChunkMetadata(index++, offset, size, "", false);
                BinarySerializer.ChunkPacketPayload request = new BinarySerializer.ChunkPacketPayload(
                        metadata.itemId(), metadata.versionNumber(), chunk, new byte[0], authorization);
                BinaryPacketCodec.writeFrame(
                        socketOutput,
                        PacketType.CHUNK_DOWNLOAD_REQ,
                        BinaryPacketCodec.FLAG_NONE,
                        BinarySerializer.encodeChunkUpload(request));
                BinaryPacketCodec.BinaryFrame response = BinaryPacketCodec.readFrame(socketInput);
                if (response.type() != PacketType.CHUNK_DOWNLOAD_RES) {
                    throw new StorageException("CHUNK_READ_ERROR", "Storage Node không trả về mảnh dữ liệu.");
                }
                BinarySerializer.ChunkPacketPayload result = BinarySerializer.decodeChunkUpload(response.payload());
                if (!metadata.itemId().equals(result.itemId())
                        || metadata.versionNumber() != result.versionNumber()
                        || chunk.chunkIndex() != result.metadata().chunkIndex()
                        || chunk.offset() != result.metadata().offset()
                        || result.chunkData().length != size) {
                    throw new StorageException("CORRUPTED_CHUNK", "Mảnh dữ liệu nhận được không hợp lệ.");
                }
                output.write(result.chunkData());
            }
        }
    }

    private void transferSharedDownload(
            NodeInfo source,
            FileMetadata metadata,
            OutputStream output
    ) throws IOException {
            String clusterFingerprint = UploadAuthorizationToken.fingerprint(config.getClusterSecret());
            String authorization = UploadAuthorizationToken.issueForDownload(
                    config.getClusterSecret(),
                    "share",
                    metadata.itemId(),
                    metadata.versionNumber(),
                    source.nodeId(),
                    System.currentTimeMillis() + 60_000L,
                    clusterFingerprint);
            try (Socket socket = connect(source);
                 OutputStream socketOutput = socket.getOutputStream();
                 InputStream socketInput = socket.getInputStream()) {
                socket.setSoTimeout(60_000);
                performClusterHandshake(socketOutput, socketInput);
                int index = 0;
                for (long offset = 0; offset < metadata.fileSize(); offset += CloudConstants.DEFAULT_CHUNK_SIZE) {
                    int size = (int) Math.min(CloudConstants.DEFAULT_CHUNK_SIZE, metadata.fileSize() - offset);
                    ChunkMetadata chunk = new ChunkMetadata(index++, offset, size, "", false);
                    BinarySerializer.ChunkPacketPayload request = new BinarySerializer.ChunkPacketPayload(
                            metadata.itemId(), metadata.versionNumber(), chunk, new byte[0], authorization);
                    BinaryPacketCodec.writeFrame(
                            socketOutput,
                            PacketType.CHUNK_DOWNLOAD_REQ,
                            BinaryPacketCodec.FLAG_NONE,
                            BinarySerializer.encodeChunkUpload(request));
                    BinaryPacketCodec.BinaryFrame response = BinaryPacketCodec.readFrame(socketInput);
                    if (response.type() != PacketType.CHUNK_DOWNLOAD_RES) {
                        throw new StorageException("CHUNK_READ_ERROR", "Storage Node không trả về mảnh dữ liệu.");
                    }
                    BinarySerializer.ChunkPacketPayload result = BinarySerializer.decodeChunkUpload(response.payload());
                    if (!metadata.itemId().equals(result.itemId())
                            || metadata.versionNumber() != result.versionNumber()
                            || chunk.chunkIndex() != result.metadata().chunkIndex()
                            || chunk.offset() != result.metadata().offset()
                            || result.chunkData().length != size) {
                        throw new StorageException("CORRUPTED_CHUNK", "Mảnh dữ liệu nhận được không hợp lệ.");
                    }
                    output.write(result.chunkData());
                }
            }
        }

    private void performClusterHandshake(OutputStream output, InputStream input) throws IOException {
        HandshakeRequest request = new HandshakeRequest(
                CloudConstants.PROTOCOL_VERSION,
                DiscoveryPacket.SenderType.STORAGE_NODE,
                "share-" + config.getNodeId(),
                "Master Share Proxy",
                config.getClusterSecret(),
                null);
        PacketSender.sendHandshakeReq(output, request);
        BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(input);
        if (frame.type() != PacketType.HANDSHAKE_RES
                || !BinarySerializer.decodeHandshakeRes(frame.payload()).accepted()) {
            throw new NetworkNodeException("UNAUTHORIZED", "Storage Node từ chối phiên chia sẻ.");
        }
    }

    private void performAgentHandshake(OutputStream output, InputStream input, String accessToken) throws IOException {
        HandshakeRequest request = new HandshakeRequest(
                CloudConstants.PROTOCOL_VERSION,
                DiscoveryPacket.SenderType.AGENT,
                "web-" + config.getNodeId(),
                "Web File API",
                accessToken,
                null);
        PacketSender.sendHandshakeReq(output, request);
        BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(input);
        if (frame.type() != PacketType.HANDSHAKE_RES
                || !BinarySerializer.decodeHandshakeRes(frame.payload()).accepted()) {
            throw new NetworkNodeException("UNAUTHORIZED", "Storage Node không chấp nhận phiên tải tệp.");
        }
    }

    private Socket connect(NodeInfo node) throws IOException {
        String host = node.lanIpAddress();
        if (node.publicEndpoint() != null && !node.publicEndpoint().isBlank()
                && !isPrivateAddress(NetworkIpUtils.getLocalLanIp())) {
            network.tunnel.EndpointParser.HostPort endpoint =
                    network.tunnel.EndpointParser.parse(node.publicEndpoint(), node.port());
            if (endpoint != null) host = endpoint.host();
        }
        if (host == null || host.isBlank()) {
            throw new IOException("Storage Node không có địa chỉ kết nối.");
        }
        return config.createTcpClientSocket(host, node.port());
    }

    private boolean isPrivateAddress(String address) {
        return address != null && (address.startsWith("10.")
                || address.startsWith("192.168.")
                || address.startsWith("172."));
    }

    private void cleanupPartialUpload(
            String itemId,
            int version,
            NodeInfo target,
            String accessToken,
            String authorization
    ) {
        if (authorization == null) return;
        if (config.getNodeId().equals(target.nodeId())) {
            localStorage.deleteItemStorage(itemId);
            return;
        }
        try (Socket socket = connect(target);
             OutputStream output = socket.getOutputStream();
             InputStream input = socket.getInputStream()) {
            socket.setSoTimeout(10_000);
            performAgentHandshake(output, input, accessToken);
            ChunkMetadata emptyChunk = new ChunkMetadata(0, 0L, 0, "", false);
            BinarySerializer.ChunkPacketPayload abort = new BinarySerializer.ChunkPacketPayload(
                    itemId, version, emptyChunk, new byte[0], authorization);
            BinaryPacketCodec.writeFrame(
                    output,
                    PacketType.CHUNK_UPLOAD_ABORT,
                    BinaryPacketCodec.FLAG_NONE,
                    BinarySerializer.encodeChunkUpload(abort));
            BinaryPacketCodec.readFrame(input);
        } catch (Exception e) {
            System.err.println("[Web Upload] Không thể dọn dữ liệu upload dở dang: " + e.getMessage());
        }
    }
}
