package dto.handshake;


import model.NodeInfo;

public record HandshakeResponse(
        boolean accepted,
        String serverProtocolVersion,
        NodeInfo targetNodeInfo,
        int negotiatedChunkSize,
        boolean encryptionRequired,
        String sessionToken
) {}
