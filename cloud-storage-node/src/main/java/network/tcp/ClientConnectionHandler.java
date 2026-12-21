package network.tcp;

import exception.CloudException;
import protocol.ErrorCode;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;

public class ClientConnectionHandler implements Runnable {

    private final Socket clientSocket;
    private final PacketDispatcher dispatcher;

    public ClientConnectionHandler(Socket clientSocket, PacketDispatcher dispatcher) {
        this.clientSocket = clientSocket;
        this.dispatcher = dispatcher;
    }

    @Override
    public void run() {
        String remoteAddress = clientSocket.getInetAddress().getHostAddress();
        try (Socket socket = this.clientSocket;
             InputStream in = socket.getInputStream();
             OutputStream out = socket.getOutputStream()) {

            socket.setSoTimeout(60_000);
            socket.setTcpNoDelay(true);

            while (!socket.isClosed()) {
                BinaryPacketCodec.BinaryFrame incomingFrame = BinaryPacketCodec.readFrame(in);

                if (incomingFrame.type() == PacketType.PING) {
                    PacketSender.sendPong(out);
                    continue;
                }

                try {
                    BinaryPacketCodec.BinaryFrame responseFrame = dispatcher.dispatch(incomingFrame, socket);
                    if (responseFrame != null) {
                        BinaryPacketCodec.writeFrame(
                                out,
                                responseFrame.type(),
                                responseFrame.flags(),
                                responseFrame.payload()
                        );
                    }
                } catch (CloudException ce) {
                    ErrorCode errCode = mapToErrorCode(ce.getErrorCode());
                    PacketSender.sendError(out, errCode, ce.getMessage());
                }
            }

        } catch (EOFException | SocketException e) {
            System.out.println("[TCP Server] Ngắt kết nối từ: " + remoteAddress);
        } catch (IOException e) {
            System.err.println("[TCP Server] Lỗi luồng dữ liệu với " + remoteAddress + ": " + e.getMessage());
        } finally {
            dispatcher.connectionClosed(clientSocket);
        }
    }

    private ErrorCode mapToErrorCode(String codeStr) {
        try {
            return ErrorCode.valueOf(codeStr);
        } catch (Exception e) {
            return ErrorCode.INTERNAL_ERROR;
        }
    }
}
