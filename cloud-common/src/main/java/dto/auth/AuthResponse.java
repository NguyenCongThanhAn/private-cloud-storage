package dto.auth;


public record AuthResponse(
        String accessToken,
        String refreshToken,
        boolean twoFactorRequired,
        UserProfileResponse profile
) {}
