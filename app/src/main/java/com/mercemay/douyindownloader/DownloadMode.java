package com.mercemay.douyindownloader;


enum DownloadMode {
    ORIGINAL("original", R.string.mode_original),
    BEST("best", R.string.mode_best),
    COMPATIBLE("compatible", R.string.mode_compatible),
    RESOLUTION("resolution", R.string.mode_resolution),
    BITRATE("bitrate", R.string.mode_bitrate),
    SIZE("size", R.string.mode_size),
    UHD("2160p", R.string.mode_4k, 2160),
    QHD("1440p", R.string.mode_2k, 1440),
    FHD("1080p", R.string.mode_1080p, 1080),
    HD("720p", R.string.mode_720p, 720);

    static final java.util.List<DownloadMode> CHOICES = java.util.List.of(ORIGINAL, UHD, QHD, FHD, HD);

    final String key;
    final int label;
    final int target;

    DownloadMode(String key, int label) {
        this(key, label, 0);
    }

    DownloadMode(String key, int label, int target) {
        this.key = key;
        this.label = label;
        this.target = target;
    }

    static DownloadMode read(String key) {
        for (DownloadMode mode : values()) if (mode.key.equals(key)) return mode;
        return ORIGINAL;
    }

    DownloadMode visibleChoice() {
        return CHOICES.contains(this) ? this : ORIGINAL;
    }
}
