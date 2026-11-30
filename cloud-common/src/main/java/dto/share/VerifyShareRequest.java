package dto.share;


public record VerifyShareRequest(
        String shareToken,
        String password
) {}
