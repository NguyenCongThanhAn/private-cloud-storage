package dto.auth;


public record TwoFactorSetupResponse(
        String secretKey,
        String qrCodeUri
) {}
