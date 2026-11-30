package dto.share;


import model.SharePermission;

public record CreateShareLinkRequest(
        String itemId,
        String rawPassword,         // Mật khẩu thô (null nếu chia sẻ công khai không mật khẩu)
        SharePermission permission, // VIEW_ONLY, DOWNLOAD, EDIT
        Long expiresAt              // Unix timestamp ms (null nếu vĩnh viễn)
) {
    public CreateShareLinkRequest {
        if (permission == null) {
            permission = SharePermission.DOWNLOAD;
        }
    }
}
