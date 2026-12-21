package network.tcp;


import protocol.binary.BinaryPacketCodec;
import java.net.Socket;

@FunctionalInterface
public interface PacketDispatcher {
    /**
     * Xử lý một gói tin nhị phân nhận được từ Client/Node và trả về gói tin phản hồi (nếu có)
     */
    BinaryPacketCodec.BinaryFrame dispatch(BinaryPacketCodec.BinaryFrame requestFrame, Socket clientSocket);

    default void connectionClosed(Socket clientSocket) {
    }
}
