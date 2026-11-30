package model;


public enum AccountTier {
    FREE(5L * 1024 * 1024 * 1024, 2, 3),        // 5GB, tối đa 2 thiết bị sync, lưu 3 version cũ
    PREMIUM(100L * 1024 * 1024 * 1024, 10, 30); // 100GB, tối đa 10 thiết bị sync, lưu 30 version cũ

    private final long defaultQuotaBytes;
    private final int maxSyncDevices;
    private final int maxFileVersions;

    AccountTier(long defaultQuotaBytes, int maxSyncDevices, int maxFileVersions) {
        this.defaultQuotaBytes = defaultQuotaBytes;
        this.maxSyncDevices = maxSyncDevices;
        this.maxFileVersions = maxFileVersions;
    }

    public long getDefaultQuotaBytes() {
        return defaultQuotaBytes;
    }

    public int getMaxSyncDevices() {
        return maxSyncDevices;
    }

    public int getMaxFileVersions() {
        return maxFileVersions;
    }
}
