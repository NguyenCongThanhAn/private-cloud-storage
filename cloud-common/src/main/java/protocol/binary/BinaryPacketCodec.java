package protocol.binary;


import exception.StorageException;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public final class BinaryPacketCodec {

    public static final short MAGIC_NUMBER = 0x434C; // "CL"
    public static final byte PROTOCOL_VERSION = 0x01;

    // Bitwise Flags (1 byte = 8 cờ trạng thái)
    public static final byte FLAG_NONE = 0x00;
    public static final byte FLAG_ENCRYPTED = 1 << 0;  // 0000_0001: Dữ liệu đã mã hóa AES
    public static final byte FLAG_COMPRESSED = 1 << 1; // 0000_0010: Dữ liệu đã nén
    public static final byte FLAG_LAST_CHUNK = 1 << 2; // 0000_0100: Mảnh dữ liệu cuối cùng

    private static final int MAX_PACKET_SIZE = 64 * 1024 * 1024; // Tối đa 64MB/gói

    private BinaryPacketCodec() {
    }

    public record BinaryFrame(
            byte version,
            byte flags,
            PacketType type,
            byte[] payload
    ) {
        public boolean hasFlag(byte flagBit) {
            return (flags & flagBit) != 0;
        }
    }

    /**
     * Đóng khung 9-byte Header và ghi toàn bộ gói tin xuống Socket OutputStream
     */
    public static void writeFrame(OutputStream out, PacketType type, byte flags, byte[] payload) throws IOException {
        DataOutputStream dos = new DataOutputStream(out);
        byte[] safePayload = (payload == null) ? new byte[0] : payload;

        dos.writeShort(MAGIC_NUMBER);      // 2 bytes
        dos.writeByte(PROTOCOL_VERSION);   // 1 byte
        dos.writeByte(flags);              // 1 byte
        dos.writeByte(type.getCode());     // 1 byte
        dos.writeInt(safePayload.length);  // 4 bytes
        dos.write(safePayload);            // N bytes
        dos.flush();
    }

    /**
     * Đọc chính xác 1 gói tin hoàn chỉnh từ Socket InputStream
     */
    public static BinaryFrame readFrame(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);

        short magic = dis.readShort();
        if (magic != MAGIC_NUMBER) {
            throw new StorageException("INVALID_MAGIC", "Gói tin không hợp lệ (Sai Magic Number)");
        }

        byte version = dis.readByte();
        byte flags = dis.readByte();
        PacketType type = PacketType.fromCode(dis.readByte());
        int length = dis.readInt();

        if (length < 0 || length > MAX_PACKET_SIZE) {
            throw new StorageException("INVALID_LENGTH", "Kích thước gói tin vượt ngưỡng cho phép: " + length);
        }

        byte[] payload = new byte[length];
        dis.readFully(payload); // Chờ gom đủ chính xác N bytes

        return new BinaryFrame(version, flags, type, payload);
    }
}
