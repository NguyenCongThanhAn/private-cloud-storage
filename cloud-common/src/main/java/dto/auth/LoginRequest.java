package dto.auth;


public record LoginRequest(
        String username,
        String password,
        String deviceId,
        String deviceName,
        String twoFactorCode // Mã 6 số OTP nếu user đã bật 2FA
) {}
