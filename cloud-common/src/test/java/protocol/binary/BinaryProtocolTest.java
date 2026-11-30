package protocol.binary;



import dto.handshake.HandshakeRequest;
import dto.sync.SyncCheckRequest;
import dto.sync.SyncCheckResponse;
import exception.StorageException;
import model.ChunkMetadata;
import model.FileMetadata;
import model.NodeInfo;
import model.SyncAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import protocol.CloudConstants;
import protocol.DiscoveryPacket;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BinaryProtocolTest {

    @Test
    @DisplayName("Kiểm tra đóng gói và giải gói HandshakeRequest với tiếng Việt & giá trị null")
    void testHandshakeSerialization() {
        NodeInfo nodeInfo = new NodeInfo(
                "node-001",
                "Máy Chủ Lưu Trữ Đà Nẵng", // Kiểm tra UTF-8 tiếng Việt
                "192.168.1.100",
                null, // Kiểm tra xử lý trường null
                9999,
                500_000_000_000L,
                250_000_000_000L,
                NodeInfo.NodeStatus.ONLINE,
                NodeInfo.NodeRole.SLAVE,
                1700000000000L
        );

        HandshakeRequest original = new HandshakeRequest(
                CloudConstants.PROTOCOL_VERSION,
                DiscoveryPacket.SenderType.STORAGE_NODE,
                "node-001",
                "Slave-01",
                "secret-token-123",
                nodeInfo
        );

        byte[] encoded = BinarySerializer.encodeHandshakeReq(original);
        HandshakeRequest decoded = BinarySerializer.decodeHandshakeReq(encoded);

        assertEquals(original.protocolVersion(), decoded.protocolVersion());
        assertEquals(original.senderType(), decoded.senderType());
        assertEquals("Máy Chủ Lưu Trữ Đà Nẵng", decoded.nodeInfo().nodeName());
        assertNull(decoded.nodeInfo().publicEndpoint());
        assertEquals(original.nodeInfo().freeSpace(), decoded.nodeInfo().freeSpace());
    }

    @Test
    @DisplayName("Kiểm tra đóng gói SyncCheckRequest & SyncCheckResponse kèm danh sách Chunk")
    void testSyncCheckSerialization() {
        List<ChunkMetadata> chunks = List.of(
                new ChunkMetadata(0, 0L, 4194304, "hash_chunk_0", true),
                new ChunkMetadata(1, 4194304L, 1024, "hash_chunk_1", false)
        );
        FileMetadata fileMeta = new FileMetadata(
                "item-99", "root", "/tai-lieu/bao-cao.pdf", "bao-cao.pdf",
                "application/pdf", false, 1, 4195328L, "full_file_hash",
                System.currentTimeMillis(), false, chunks
        );

        SyncCheckRequest req = new SyncCheckRequest("device-abc", SyncAction.CREATE, null, null, fileMeta);
        SyncCheckRequest decodedReq = BinarySerializer.decodeSyncCheckReq(BinarySerializer.encodeSyncCheckReq(req));

        assertEquals(SyncAction.CREATE, decodedReq.action());
        assertEquals(2, decodedReq.fileMetadata().chunks().size());
        assertEquals("hash_chunk_1", decodedReq.fileMetadata().chunks().get(1).chunkHash());

        SyncCheckResponse res = new SyncCheckResponse(SyncAction.UPLOAD_REQUIRED, "item-99", 1, null, List.of(0, 1));
        SyncCheckResponse decodedRes = BinarySerializer.decodeSyncCheckRes(BinarySerializer.encodeSyncCheckRes(res));

        assertEquals(List.of(0, 1), decodedRes.missingChunkIndexes());
        assertNull(decodedRes.targetNode());
    }

    @Test
    @DisplayName("Kiểm tra đóng khung TCP (9-Byte Frame) và cờ Bitwise Flags")
    void testBinaryPacketFraming() throws Exception {
        byte[] rawData = "Nội dung mảnh dữ liệu nhị phân".getBytes(StandardCharsets.UTF_8);
        ChunkMetadata meta = new ChunkMetadata(2, 8388608L, rawData.length, "sha256_abc", false);
        BinarySerializer.ChunkPacketPayload payload = new BinarySerializer.ChunkPacketPayload("item-1", 3, meta, rawData);

        byte flags = (byte) (BinaryPacketCodec.FLAG_ENCRYPTED | BinaryPacketCodec.FLAG_LAST_CHUNK);
        ByteArrayOutputStream networkOut = new ByteArrayOutputStream();

        BinaryPacketCodec.writeFrame(networkOut, PacketType.CHUNK_UPLOAD, flags, BinarySerializer.encodeChunkUpload(payload));

        ByteArrayInputStream networkIn = new ByteArrayInputStream(networkOut.toByteArray());
        BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(networkIn);

        assertEquals(PacketType.CHUNK_UPLOAD, frame.type());
        assertTrue(frame.hasFlag(BinaryPacketCodec.FLAG_ENCRYPTED));
        assertTrue(frame.hasFlag(BinaryPacketCodec.FLAG_LAST_CHUNK));
        assertFalse(frame.hasFlag(BinaryPacketCodec.FLAG_COMPRESSED));

        BinarySerializer.ChunkPacketPayload decodedPayload = BinarySerializer.decodeChunkUpload(frame.payload());
        assertArrayEquals(rawData, decodedPayload.chunkData());
        assertEquals(2, decodedPayload.metadata().chunkIndex());
    }

    @Test
    @DisplayName("Kiểm tra từ chối gói tin sai Magic Number")
    void testInvalidMagicNumberThrowsException() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{0x11, 0x22, 0x01, 0x00, 0x05, 0x00, 0x00, 0x00, 0x00}); // Sai Magic 0x434C

        ByteArrayInputStream in = new ByteArrayInputStream(out.toByteArray());
        StorageException ex = assertThrows(StorageException.class, () -> BinaryPacketCodec.readFrame(in));
        assertEquals("INVALID_MAGIC", ex.getErrorCode());
    }
}
