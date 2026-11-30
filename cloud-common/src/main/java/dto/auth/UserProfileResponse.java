package dto.auth;


import model.AccountTier;
import model.UserRole;

public record UserProfileResponse(
        String userId,
        String username,
        String email,
        UserRole role,
        AccountTier tier,
        long storageQuota,
        long usedStorage,
        boolean twoFactorEnabled
) {}
