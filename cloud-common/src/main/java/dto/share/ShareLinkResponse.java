package dto.share;


import model.SharePermission;

public record ShareLinkResponse(
        String linkId,
        String shareToken,
        String shareUrl,
        SharePermission permission,
        boolean passwordProtected,
        Long expiresAt
) {}
