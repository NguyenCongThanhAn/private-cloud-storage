package service;

import config.NodeConfig;
import dto.auth.AuthResponse;
import dto.auth.LoginRequest;
import dto.auth.UserProfileResponse;
import dto.handshake.HandshakeRequest;
import dto.handshake.HandshakeResponse;
import dto.node.NodeHeartbeatRequest;
import dto.sync.ChunkAckPayload;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import dto.sync.SyncCommitRequest;
import crypto.UploadAuthorizationToken;
import exception.NetworkNodeException;
import exception.StorageException;
import model.FileMetadata;
import model.NodeInfo;
import model.SyncAction;
import network.tcp.PacketDispatcher;
import network.upnp.PortForwardingService;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;
import protocol.ErrorCode;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.BinarySerializer;
import protocol.binary.PacketType;
import protocol.binary.PacketSender;
import repository.NodeRepository;
import repository.UserRepository;
import repository.CloudItemRepository;
import util.NetworkIpUtils;

import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public class NodePacketDispatcher implements PacketDispatcher {

    private final NodeConfig config;
    private final ChunkStorageService chunkStorageService;
    private final NodeRepository nodeRepository;
    private final UserRepository userRepository;
    private final CloudItemRepository itemRepository;
    private final PortForwardingService upnpService;
    private final Consumer<String> logger;
    private final Set<Socket> authenticatedAgentConnections = ConcurrentHashMap.newKeySet();
    private final Set<Socket> authenticatedClusterConnections = ConcurrentHashMap.newKeySet();
    private final Map<Socket, UserProfileResponse> authenticatedUsers = new ConcurrentHashMap<>();
    private final Map<Socket, String> authenticatedAgentTokenFingerprints = new ConcurrentHashMap<>();

    public NodePacketDispatcher(
            NodeConfig config,
            ChunkStorageService chunkStorageService,
            NodeRepository nodeRepository,
            UserRepository userRepository,
            PortForwardingService upnpService
    ) {
        this(config, chunkStorageService, nodeRepository, userRepository, null, upnpService, System.out::println);
    }

    public NodePacketDispatcher(
            NodeConfig config,
            ChunkStorageService chunkStorageService,
            NodeRepository nodeRepository,
            UserRepository userRepository,
            CloudItemRepository itemRepository,
            PortForwardingService upnpService
    ) {
        this(config, chunkStorageService, nodeRepository, userRepository, itemRepository, upnpService, System.out::println);
    }

    public NodePacketDispatcher(
            NodeConfig config,
            ChunkStorageService chunkStorageService,
            NodeRepository nodeRepository,
            UserRepository userRepository,
            CloudItemRepository itemRepository,
            PortForwardingService upnpService,
            Consumer<String> logger
    ) {
        this.config = config;
        this.chunkStorageService = chunkStorageService;
        this.nodeRepository = nodeRepository;
        this.userRepository = userRepository;
        this.itemRepository = itemRepository;
        this.upnpService = upnpService;
        this.logger = logger;
    }

    @Override
    public BinaryPacketCodec.BinaryFrame dispatch(BinaryPacketCodec.BinaryFrame frame, Socket clientSocket) {
        String remoteIp = clientSocket.getInetAddress().getHostAddress();

        return switch (frame.type()) {
            case HANDSHAKE_REQ ->
                handleHandshake(frame.payload(), remoteIp, clientSocket);
            case NODE_AUTH_REQ ->
                handleNodeAuth(frame.payload(), remoteIp);
            case AGENT_AUTH_REQ ->
                handleAgentAuth(frame.payload(), remoteIp, clientSocket);
            case HEARTBEAT ->
                handleHeartbeat(frame.payload(), remoteIp);
            case SYNC_CHECK_REQ -> {
                UserProfileResponse user = requireAuthenticatedAgent(clientSocket, true);
                yield handleSyncCheck(frame.payload(), user, clientSocket);
            }
            case SYNC_COMMIT_REQ -> {
                UserProfileResponse user = requireAuthenticatedAgent(clientSocket, true);
                yield handleSyncCommit(frame.payload(), user, clientSocket);
            }
            case CHUNK_UPLOAD -> {
                UserProfileResponse user = requireAuthenticatedAgent(clientSocket, false);
                yield handleChunkUpload(frame.payload(), user, clientSocket);
            }
            case CHUNK_UPLOAD_ABORT -> {
                UserProfileResponse user = requireAuthenticatedAgent(clientSocket, false);
                yield handleChunkUploadAbort(frame.payload(), user, clientSocket);
            }
            case ITEM_STORAGE_DELETE -> {
                if (!authenticatedClusterConnections.contains(clientSocket)) {
                    throw new NetworkNodeException("ACCESS_DENIED", "Chỉ node trong cụm mới được xóa dữ liệu lưu trữ.");
                }
                yield handleItemStorageDelete(frame.payload());
            }
            case CHUNK_DOWNLOAD_REQ -> {
                if (!authenticatedClusterConnections.contains(clientSocket)) {
                    requireAuthenticatedAgent(clientSocket, false);
                }
                yield handleChunkDownload(frame.payload(), clientSocket);
            }
            default ->
                throw new NetworkNodeException("INVALID_REQUEST", "Gói tin không được hỗ trợ tại endpoint này: " + frame.type());
        };
    }

    // =========================================================================
    // 1. BẮT TAY XÁC THỰC (HANDSHAKE_REQ -> HANDSHAKE_RES)
    // =========================================================================
    private BinaryPacketCodec.BinaryFrame handleHandshake(byte[] payload, String remoteIp, Socket clientSocket) {
        HandshakeRequest req = BinarySerializer.decodeHandshakeReq(payload);

        if (!CloudConstants.PROTOCOL_VERSION.equals(req.protocolVersion())) {
            throw new NetworkNodeException("INVALID_REQUEST", "Sai phiên bản giao thức. Server yêu cầu v" + CloudConstants.PROTOCOL_VERSION);
        }

        if (req.senderType() == DiscoveryPacket.SenderType.STORAGE_NODE) {
            if (!config.getClusterSecret().equals(req.authToken())) {
                throw new NetworkNodeException("UNAUTHORIZED", "Sai mã bảo mật cụm (cluster.secret).");
            }
            if (config.isMaster() && req.nodeInfo() != null && nodeRepository != null) {
                boolean wasOffline = isNodeOfflineOrNew(req.nodeInfo().nodeId());
                NodeInfo updatedNode = new NodeInfo(
                        req.nodeInfo().nodeId(),
                        req.nodeInfo().nodeName(),
                        remoteIp,
                        req.nodeInfo().publicEndpoint(),
                        req.nodeInfo().port(),
                        req.nodeInfo().totalCapacity(),
                        req.nodeInfo().freeSpace(),
                        NodeInfo.NodeStatus.ONLINE,
                        req.nodeInfo().role(),
                        System.currentTimeMillis()
                );
                nodeRepository.upsertNode(updatedNode);
                if (wasOffline) {
                    logNodeConnected(updatedNode);
                }
            } else if (!config.isMaster()) {
                authenticatedClusterConnections.add(clientSocket);
                authenticatedAgentTokenFingerprints.put(
                        clientSocket,
                        UploadAuthorizationToken.fingerprint(config.getClusterSecret()));
            }
        }
        if (req.senderType() == DiscoveryPacket.SenderType.AGENT) {
            UserProfileResponse profile;
            if (config.isMaster()) {
                profile = (userRepository != null) ? userRepository.findByAccessToken(req.authToken()) : null;
                if (profile == null) {
                    throw new NetworkNodeException("UNAUTHORIZED", "Agent token không hợp lệ hoặc đã bị thu hồi.");
                }
                authenticatedUsers.put(clientSocket, profile);
            } else if (!verifyAgentTokenWithMaster(req)) {
                throw new NetworkNodeException("UNAUTHORIZED", "Master không xác nhận được token của Agent.");
            }
            authenticatedAgentTokenFingerprints.put(
                    clientSocket,
                    UploadAuthorizationToken.fingerprint(req.authToken()));
            authenticatedAgentConnections.add(clientSocket);
        }

        String lanIp = NetworkIpUtils.getLocalLanIp();
        String pubIp = upnpService != null ? upnpService.getExternalIpAddress() : null;
        NodeInfo myInfo = config.toCurrentNodeInfo(lanIp, config.resolvePublicTcpEndpoint(pubIp), NodeInfo.NodeStatus.ONLINE);

        HandshakeResponse res = new HandshakeResponse(
                true,
                CloudConstants.PROTOCOL_VERSION,
                myInfo,
                CloudConstants.DEFAULT_CHUNK_SIZE,
                false,
                UUID.randomUUID().toString()
        );

        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.HANDSHAKE_RES,
                BinarySerializer.encodeHandshakeRes(res)
        );
    }

    // =========================================================================
    // 2. XÁC THỰC SLAVE NODE GIA NHẬP CỤM (NODE_AUTH_REQ -> NODE_AUTH_RES)
    // =========================================================================
    private BinaryPacketCodec.BinaryFrame handleNodeAuth(byte[] payload, String remoteIp) {
        if (!config.isMaster() || userRepository == null || nodeRepository == null) {
            BinarySerializer.NodeAuthResponse reject = new BinarySerializer.NodeAuthResponse(
                    false, "Node này không phải là Master Node.", null, null
            );
            return new BinaryPacketCodec.BinaryFrame(
                    BinaryPacketCodec.PROTOCOL_VERSION,
                    BinaryPacketCodec.FLAG_NONE,
                    PacketType.NODE_AUTH_RES,
                    BinarySerializer.encodeNodeAuthRes(reject)
            );
        }

        BinarySerializer.NodeAuthRequest req = BinarySerializer.decodeNodeAuthReq(payload);
        boolean isValidAdmin = userRepository.verifyAdminCredentials(req.username(), req.password());
        if (!isValidAdmin) {
            System.err.printf("[Security] Từ chối liên kết Slave từ %s (Sai tài khoản hoặc không có quyền ADMIN)%n", remoteIp);
            BinarySerializer.NodeAuthResponse failRes = new BinarySerializer.NodeAuthResponse(
                    false, "Sai tên đăng nhập, mật khẩu hoặc tài khoản không có quyền ADMIN.", null, null
            );
            return new BinaryPacketCodec.BinaryFrame(
                    BinaryPacketCodec.PROTOCOL_VERSION,
                    BinaryPacketCodec.FLAG_NONE,
                    PacketType.NODE_AUTH_RES,
                    BinarySerializer.encodeNodeAuthRes(failRes)
            );
        }

        if (req.slaveNodeInfo() != null) {
            boolean wasOffline = isNodeOfflineOrNew(req.slaveNodeInfo().nodeId());
            NodeInfo slave = new NodeInfo(
                    req.slaveNodeInfo().nodeId(),
                    req.slaveNodeInfo().nodeName(),
                    remoteIp,
                    req.slaveNodeInfo().publicEndpoint(),
                    req.slaveNodeInfo().port(),
                    req.slaveNodeInfo().totalCapacity(),
                    req.slaveNodeInfo().freeSpace(),
                    NodeInfo.NodeStatus.ONLINE,
                    NodeInfo.NodeRole.SLAVE,
                    System.currentTimeMillis()
            );
            nodeRepository.upsertNode(slave);
            if (wasOffline) {
                logNodeConnected(slave);
            }
        }

        String lanIp = NetworkIpUtils.getLocalLanIp();
        String pubIp = upnpService != null ? upnpService.getExternalIpAddress() : null;
        NodeInfo masterInfo = config.toCurrentNodeInfo(lanIp, config.resolvePublicTcpEndpoint(pubIp), NodeInfo.NodeStatus.ONLINE);

        BinarySerializer.NodeAuthResponse successRes = new BinarySerializer.NodeAuthResponse(
                true,
                "Liên kết với Master Node thành công!",
                config.getClusterSecret(),
                masterInfo
        );

        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.NODE_AUTH_RES,
                BinarySerializer.encodeNodeAuthRes(successRes)
        );
    }

    // =========================================================================
    // 3. XÁC THỰC CLIENT AGENT (AGENT_AUTH_REQ -> AGENT_AUTH_RES)
    // =========================================================================
    private BinaryPacketCodec.BinaryFrame handleAgentAuth(byte[] payload, String remoteIp, Socket clientSocket) {
        if (!config.isMaster() || userRepository == null) {
            throw new NetworkNodeException("ACCESS_DENIED", "Agent chỉ có thể xác thực với Master Node.");
        }

        LoginRequest req = BinarySerializer.decodeLoginReq(payload);
        // Nếu sai thông tin hoặc bị khóa, authenticateAgent sẽ ném CloudException("UNAUTHORIZED", ...)
        AuthResponse authRes = userRepository.authenticateAgent(req, remoteIp);
        if (!authRes.twoFactorRequired()) {
            authenticatedAgentConnections.add(clientSocket);
            authenticatedUsers.put(clientSocket, authRes.profile());
            authenticatedAgentTokenFingerprints.put(
                    clientSocket,
                    UploadAuthorizationToken.fingerprint(authRes.accessToken()));
        }

        if (authRes.twoFactorRequired()) {
            System.out.printf("[Auth] Agent '%s' từ %s cần hoàn thành xác thực 2FA.%n", req.username(), remoteIp);
        } else {
            System.out.printf("[Auth] Agent '%s' (Device: %s) đăng nhập thành công từ %s%n",
                    req.username(), req.deviceId(), remoteIp);
        }

        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.AGENT_AUTH_RES,
                BinarySerializer.encodeAuthRes(authRes)
        );
    }

// =========================================================================
// 4. NHỊP TIM TỪ SLAVE NODE (HEARTBEAT -> PONG)
// =========================================================================
    private BinaryPacketCodec.BinaryFrame handleHeartbeat(byte[] payload, String remoteIp) {
        if (!config.isMaster() || nodeRepository == null) {
            return null;
        }
        NodeHeartbeatRequest hb = BinarySerializer.decodeHeartbeat(payload);
        if (hb.nodeInfo() != null) {
            NodeInfo info = hb.nodeInfo();
            boolean wasOffline = isNodeOfflineOrNew(info.nodeId());
            NodeInfo refreshed = new NodeInfo(
                    info.nodeId(),
                    info.nodeName(),
                    remoteIp,
                    info.publicEndpoint(),
                    info.port(),
                    info.totalCapacity(),
                    info.freeSpace(),
                    NodeInfo.NodeStatus.ONLINE,
                    info.role(),
                    System.currentTimeMillis()
            );
            nodeRepository.upsertNode(refreshed);
            if (wasOffline) {
                logNodeConnected(refreshed);
            }
        }
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.PONG,
                new byte[0]
        );
    }

    private boolean isNodeOfflineOrNew(String nodeId) {
        return nodeRepository.findNodeById(nodeId)
                .map(node -> node.status() != NodeInfo.NodeStatus.ONLINE)
                .orElse(true);
    }

    private void logNodeConnected(NodeInfo node) {
        logger.accept("[Cluster] Node kết nối (ONLINE): " + node.nodeName() + " (" + node.lanIpAddress() + ")");
    }
// =========================================================================
// 5. ĐIỀU PHỐI ĐỒNG BỘ FILE TỪ AGENT (SYNC_CHECK_REQ -> SYNC_CHECK_RES)
// =========================================================================

    private BinaryPacketCodec.BinaryFrame handleSyncCheck(
            byte[] payload,
            UserProfileResponse user,
            Socket clientSocket
    ) {
        if (!config.isMaster() || nodeRepository == null) {
            throw new NetworkNodeException("ACCESS_DENIED", "Yêu cầu SYNC_CHECK phải gửi tới Master Node.");
        }
        SyncCheckRequest req = BinarySerializer.decodeSyncCheckReq(payload);
        FileMetadata meta = req.fileMetadata();
        if (meta == null || meta.relativePath() == null || meta.relativePath().isBlank()) {
            throw new NetworkNodeException("INVALID_PATH", "Đường dẫn đồng bộ không hợp lệ.");
        }
        if (req.action() == SyncAction.RENAME_OR_MOVE && meta.directory()) {
            if (itemRepository == null || req.oldRelativePath() == null || req.oldRelativePath().isBlank()) {
                throw new NetworkNodeException("INVALID_PATH", "Thiếu đường dẫn cũ của thư mục cần di chuyển.");
            }
            FileMetadata oldDirectory = itemRepository.findItemByOwnerAndRelativePath(
                    user.userId(), req.oldRelativePath()).orElse(null);
            if (oldDirectory == null) {
                itemRepository.ensureSyncedDirectory(user.userId(), meta.relativePath());
                return syncCheckResponse(SyncAction.NO_ACTION, null, 0, null, List.of(), null);
            }
            FileMetadata moved = itemRepository.moveSyncedDirectory(user.userId(), req.oldRelativePath(), meta);
            return syncCheckResponse(
                    SyncAction.NO_ACTION, moved.itemId(), moved.versionNumber(), null, List.of(), null);
        }
        if (meta.directory()) {
            if (itemRepository == null) {
                throw new NetworkNodeException("INTERNAL_ERROR", "Dịch vụ metadata chưa sẵn sàng.");
            }
            itemRepository.ensureSyncedDirectory(user.userId(), meta.relativePath());
            return syncCheckResponse(SyncAction.NO_ACTION, null, 0, null, List.of(), null);
        }
        if (req.action() == SyncAction.RENAME_OR_MOVE) {
            if (itemRepository == null) {
                throw new NetworkNodeException("INTERNAL_ERROR", "Dịch vụ metadata chưa sẵn sàng.");
            }
            FileMetadata oldItem = req.oldRelativePath() == null || req.oldRelativePath().isBlank()
                    ? itemRepository.findUniqueSyncedItemByDeviceAndHash(
                            user.userId(), req.deviceId(), meta.fileHash()).orElse(null)
                    : itemRepository.findItemByOwnerAndRelativePath(
                            user.userId(), req.oldRelativePath()).orElse(null);
            if (oldItem != null && !oldItem.directory()
                    && oldItem.fileHash() != null
                    && oldItem.fileHash().equalsIgnoreCase(meta.fileHash())) {
                FileMetadata moved = itemRepository.moveSyncedFile(
                        user.userId(), req.deviceId(), oldItem.relativePath(), meta);
                return syncCheckResponse(
                        SyncAction.NO_ACTION, moved.itemId(), moved.versionNumber(), null, List.of(), null);
            }
        }
        if (meta.itemId() != null && !meta.itemId().isBlank()
                && userRepository.itemExists(meta.itemId())
                && !userRepository.ownsItem(user.userId(), meta.itemId())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Không có quyền sửa tệp tin này.");
        }
        FileMetadata existing = itemRepository == null ? null
                : itemRepository.findItemByOwnerAndRelativePath(user.userId(), meta.relativePath()).orElse(null);
        if (existing != null && existing.directory()) {
            throw new NetworkNodeException("INVALID_PATH", "Đường dẫn đồng bộ đang trỏ tới thư mục.");
        }
        if (existing != null && existing.fileHash() != null && existing.fileHash().equalsIgnoreCase(meta.fileHash())) {
            return syncCheckResponse(SyncAction.NO_ACTION, existing.itemId(), existing.versionNumber(), null, List.of(), null);
        }
        if (existing != null) {
            boolean sameCloudItem = existing.itemId().equals(meta.itemId());
            boolean staleVersion = sameCloudItem && meta.versionNumber() < existing.versionNumber();
            boolean untrackedCreate = !sameCloudItem
                    && (req.action() == SyncAction.CREATE || req.action() == SyncAction.UPDATE);
            if (staleVersion || untrackedCreate) {
                return syncCheckResponse(
                        SyncAction.CONFLICT,
                        existing.itemId(),
                        existing.versionNumber(),
                        null,
                        List.of(),
                        null);
            }
        }
        String lanIp = NetworkIpUtils.getLocalLanIp();
        String pubIp = upnpService != null ? upnpService.getExternalIpAddress() : null;
        nodeRepository.upsertNode(config.toCurrentNodeInfo(lanIp, config.resolvePublicTcpEndpoint(pubIp), NodeInfo.NodeStatus.ONLINE));
        NodeInfo targetNode = nodeRepository.findBestAvailableNode(meta.fileSize())
                .orElseThrow(() -> new StorageException("NODE_STORAGE_FULL", "Toàn bộ cụm lưu trữ đã hết dung lượng trống."));
        String agentFingerprint = authenticatedAgentTokenFingerprints.get(clientSocket);
        if (agentFingerprint == null || agentFingerprint.isBlank()) {
            throw new NetworkNodeException("UNAUTHORIZED", "Phiên Agent không có thông tin xác thực hợp lệ.");
        }
        String itemId = existing != null ? existing.itemId()
                : (meta.itemId() != null && !meta.itemId().isBlank() ? meta.itemId() : UUID.randomUUID().toString());
        int nextVersion = existing != null ? existing.versionNumber() + 1 : 1;
        List missingChunks = new ArrayList<>();
        for (int i = 0; i < meta.getTotalChunks(); i++) {
            missingChunks.add(i);
        }
        SyncCheckResponse res = new SyncCheckResponse(
                SyncAction.UPLOAD_REQUIRED,
                itemId,
                nextVersion,
                targetNode,
                missingChunks,
                UploadAuthorizationToken.issue(
                        config.getClusterSecret(),
                        user.userId(),
                        itemId,
                        nextVersion,
                        targetNode.nodeId(),
                        System.currentTimeMillis() + 10 * 60 * 1000L,
                        agentFingerprint)
        );
        System.out.printf("[Sync] Điều phối file '%s' (%d bytes) -> Lưu tại Node '%s' (%s:%d)%n",
                meta.itemName(), meta.fileSize(), targetNode.nodeName(), targetNode.lanIpAddress(), targetNode.port());
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.SYNC_CHECK_RES,
                BinarySerializer.encodeSyncCheckRes(res)
        );
    }

    private BinaryPacketCodec.BinaryFrame handleSyncCommit(
            byte[] payload,
            UserProfileResponse user,
            Socket clientSocket
    ) {
        if (!config.isMaster() || itemRepository == null || nodeRepository == null) {
            throw new NetworkNodeException("ACCESS_DENIED", "Yêu cầu SYNC_COMMIT phải gửi tới Master Node.");
        }
        SyncCommitRequest req = BinarySerializer.decodeSyncCommitReq(payload);
        FileMetadata meta = req.fileMetadata();
        String tokenFingerprint = authenticatedAgentTokenFingerprints.get(clientSocket);
        if (meta == null || meta.directory()
                || !req.itemId().equals(meta.itemId())
                || req.versionNumber() != meta.versionNumber()
                || tokenFingerprint == null
                || !UploadAuthorizationToken.isValid(
                        req.uploadAuthorization(),
                        config.getClusterSecret(),
                        user.userId(),
                        req.itemId(),
                        req.versionNumber(),
                        req.targetNodeId(),
                        tokenFingerprint,
                        System.currentTimeMillis())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Hoàn tất đồng bộ không có quyền hợp lệ.");
        }
        NodeInfo target = nodeRepository.findNodeById(req.targetNodeId())
                .orElseThrow(() -> new NetworkNodeException("NODE_OFFLINE", "Không tìm thấy Node lưu trữ đích."));
        if (meta.relativePath() == null || meta.relativePath().isBlank()) {
            throw new NetworkNodeException("INVALID_PATH", "Đường dẫn đồng bộ không hợp lệ.");
        }
        int separator = meta.relativePath().replace('\\', '/').lastIndexOf('/');
        String parentPath = separator <= 0 ? "/" : meta.relativePath().substring(0, separator);
        String parentId = itemRepository.ensureSyncedDirectory(user.userId(), parentPath);
        FileMetadata committedMetadata = new FileMetadata(
                req.itemId(),
                parentId,
                meta.relativePath(),
                meta.itemName(),
                meta.mimeType(),
                false,
                req.versionNumber(),
                meta.fileSize(),
                meta.fileHash(),
                meta.lastModified(),
                false,
                meta.chunks()
        );
        itemRepository.recordSyncedFileVersion(user.userId(), committedMetadata, target.nodeId(), req.deviceId());
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.SYNC_COMMIT_RES,
                new byte[0]
        );
    }

    private BinaryPacketCodec.BinaryFrame syncCheckResponse(
            SyncAction action,
            String itemId,
            int version,
            NodeInfo targetNode,
            List<Integer> missingChunks,
            String authorization
    ) {
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.SYNC_CHECK_RES,
                BinarySerializer.encodeSyncCheckRes(
                        new SyncCheckResponse(action, itemId, version, targetNode, missingChunks, authorization))
        );
    }
// =========================================================================
// 6. NHẬN & GHI MẢNH DỮ LIỆU XUỐNG Ổ ĐĨA (CHUNK_UPLOAD -> CHUNK_ACK)
// =========================================================================

    private BinaryPacketCodec.BinaryFrame handleChunkUpload(
            byte[] payload,
            UserProfileResponse user,
            Socket clientSocket
    ) {
        BinarySerializer.ChunkPacketPayload chunkPacket = BinarySerializer.decodeChunkUpload(payload);
        if (!UploadAuthorizationToken.isValid(
                chunkPacket.storageAuthorization(),
                config.getClusterSecret(),
                user != null ? user.userId() : null,
                chunkPacket.itemId(),
                chunkPacket.versionNumber(),
                config.getNodeId(),
                authenticatedAgentTokenFingerprints.get(clientSocket),
                System.currentTimeMillis())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Yêu cầu tải lên không có quyền hợp lệ hoặc đã hết hạn.");
        }
        ChunkAckPayload ack;
        try {
            chunkStorageService.saveIncomingChunk(chunkPacket);
            ack = ChunkAckPayload.ok(chunkPacket.itemId(), chunkPacket.metadata().chunkIndex());
            System.out.printf("[Storage] Đã lưu Chunk #%d của item %s (v%d)%n",
                    chunkPacket.metadata().chunkIndex(), chunkPacket.itemId(), chunkPacket.versionNumber());
        } catch (StorageException se) {
            ErrorCode err = mapStorageError(se.getErrorCode());
            ack = ChunkAckPayload.fail(chunkPacket.itemId(), chunkPacket.metadata().chunkIndex(), err);
            System.err.printf("[Storage] Lỗi lưu Chunk #%d: %s%n",
                    chunkPacket.metadata().chunkIndex(), se.getMessage());
        }
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.CHUNK_ACK,
                BinarySerializer.encodeChunkAck(ack)
        );
    }

    private BinaryPacketCodec.BinaryFrame handleChunkUploadAbort(
            byte[] payload,
            UserProfileResponse user,
            Socket clientSocket
    ) {
        BinarySerializer.ChunkPacketPayload upload = BinarySerializer.decodeChunkUpload(payload);
        if (!UploadAuthorizationToken.isValidForUploadAbort(
                upload.storageAuthorization(),
                config.getClusterSecret(),
                user != null ? user.userId() : null,
                upload.itemId(),
                upload.versionNumber(),
                config.getNodeId(),
                authenticatedAgentTokenFingerprints.get(clientSocket),
                System.currentTimeMillis())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Yêu cầu hủy upload không có quyền hợp lệ.");
        }

        ChunkAckPayload ack = chunkStorageService.deleteItemStorage(upload.itemId())
                ? ChunkAckPayload.ok(upload.itemId(), -1)
                : ChunkAckPayload.fail(upload.itemId(), -1, ErrorCode.CHUNK_WRITE_ERROR);
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.CHUNK_ACK,
                BinarySerializer.encodeChunkAck(ack)
        );
    }

    private BinaryPacketCodec.BinaryFrame handleItemStorageDelete(byte[] payload) {
        String itemId = new String(payload, java.nio.charset.StandardCharsets.UTF_8);
        if (itemId.isBlank() || itemId.length() > 256) {
            throw new NetworkNodeException("INVALID_REQUEST", "Mã mục cần xóa không hợp lệ.");
        }
        ChunkAckPayload ack = chunkStorageService.deleteItemStorage(itemId)
                ? ChunkAckPayload.ok(itemId, -1)
                : ChunkAckPayload.fail(itemId, -1, ErrorCode.CHUNK_WRITE_ERROR);
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.CHUNK_ACK,
                BinarySerializer.encodeChunkAck(ack));
    }

// =========================================================================
// 7. ĐỌC MẢNH DỮ LIỆU TRẢ VỀ (CHUNK_DOWNLOAD_REQ -> CHUNK_DOWNLOAD_RES)
// =========================================================================

    private BinaryPacketCodec.BinaryFrame handleChunkDownload(byte[] payload, Socket clientSocket) {
// Dùng chung định dạng ChunkPacketPayload của BinarySerializer (chunkData rỗng ở phía Request)
        BinarySerializer.ChunkPacketPayload req = BinarySerializer.decodeChunkUpload(payload);
        UserProfileResponse user = authenticatedUsers.get(clientSocket);
        if (!UploadAuthorizationToken.isValidForDownload(
                req.storageAuthorization(),
                config.getClusterSecret(),
                user != null ? user.userId() : null,
                req.itemId(),
                req.versionNumber(),
                config.getNodeId(),
                authenticatedAgentTokenFingerprints.get(clientSocket),
                System.currentTimeMillis())) {
            throw new NetworkNodeException("ACCESS_DENIED", "Yêu cầu tải xuống không có quyền hợp lệ hoặc đã hết hạn.");
        }
        byte[] chunkData = chunkStorageService.readChunk(req.itemId(), req.versionNumber(), req.metadata());
        BinarySerializer.ChunkPacketPayload resPayload = new BinarySerializer.ChunkPacketPayload(
                req.itemId(),
                req.versionNumber(),
                req.metadata(),
                chunkData,
                null
        );
        return new BinaryPacketCodec.BinaryFrame(
                BinaryPacketCodec.PROTOCOL_VERSION,
                BinaryPacketCodec.FLAG_NONE,
                PacketType.CHUNK_DOWNLOAD_RES,
                BinarySerializer.encodeChunkUpload(resPayload)
        );
    }

    private UserProfileResponse requireAuthenticatedAgent(Socket clientSocket, boolean masterOnly) {
        if (!authenticatedAgentConnections.contains(clientSocket)) {
            throw new NetworkNodeException("UNAUTHORIZED", "Cần xác thực Agent trước khi truy cập dữ liệu.");
        }
        UserProfileResponse user = authenticatedUsers.get(clientSocket);
        if (masterOnly && authenticatedUsers.get(clientSocket) == null) {
            throw new NetworkNodeException("ACCESS_DENIED", "Thao tác này chỉ được xử lý bởi Master đã xác thực Agent.");
        }
        if (user != null && userRepository != null && !userRepository.isUserEnabled(user.userId())) {
            authenticatedAgentConnections.remove(clientSocket);
            authenticatedUsers.remove(clientSocket);
            throw new NetworkNodeException("UNAUTHORIZED", "Tài khoản đã bị vô hiệu hóa.");
        }
        return user;
    }

    private boolean verifyAgentTokenWithMaster(HandshakeRequest agentHandshake) {
        String masterHost = config.getMasterHost();
        if (masterHost == null || masterHost.isBlank()) {
            return false;
        }
        try (Socket socket = config.createTcpClientSocket(masterHost, config.getMasterTcpPort());
             var out = socket.getOutputStream();
             var in = socket.getInputStream()) {
            socket.setSoTimeout(10_000);
            PacketSender.sendHandshakeReq(out, agentHandshake);
            BinaryPacketCodec.BinaryFrame response = BinaryPacketCodec.readFrame(in);
            return response.type() == PacketType.HANDSHAKE_RES
                    && BinarySerializer.decodeHandshakeRes(response.payload()).accepted();
        } catch (Exception e) {
            System.err.println("[Auth] Không thể xác minh Agent với Master: " + e.getMessage());
            return false;
        }
    }

    @Override
    public void connectionClosed(Socket clientSocket) {
        authenticatedAgentConnections.remove(clientSocket);
        authenticatedClusterConnections.remove(clientSocket);
        authenticatedUsers.remove(clientSocket);
        authenticatedAgentTokenFingerprints.remove(clientSocket);
    }

    private ErrorCode mapStorageError(String code) {
        try {
            return ErrorCode.valueOf(code);
        } catch (Exception e) {
            return ErrorCode.CHUNK_WRITE_ERROR;
        }
    }
}
