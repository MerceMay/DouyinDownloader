package com.mercemay.douyindownloader;

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;

import androidx.appcompat.app.AppCompatDelegate;

final class QueuePreferences {
    /** When on, a Douyin link found in the clipboard is queued at once with the default settings. */
    static final String CLIPBOARD_DIRECT = "clipboard_direct";
    static final String CLIPBOARD_READ = "clipboard_read";
    /** How 实况 frames are saved by default: 0 image + video, 1 image only, 2 video only. */
    static final String LIVE_SAVE = "live_save";

    private QueuePreferences() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("queue_settings", Context.MODE_PRIVATE);
    }

    static DownloadMode defaultMode(Context context) {
        return DownloadMode.read(prefs(context).getString("download_mode", "")).visibleChoice();
    }

    /** What to take from a post mixing images, 实况 and videos: 0 all, 1 images, 2 videos. Applies to automatic downloads and preselects the card. */
    static final String MIXED = "mixed_content";

    static int mixedContent(Context context) {
        int choice = prefs(context).getInt(MIXED, 0);
        // An earlier build also offered "ask every time", stored as 3.
        return choice == 1 || choice == 2 ? choice : 0;
    }

    static int defaultExtras(Context context) {
        var current = prefs(context);
        int flags = current.getBoolean("save_cover", false) ? WorkFiles.COVER : 0;
        int text = current.getInt("save_text", 0);
        if (text != 0) flags |= WorkFiles.TEXT;
        if (text == 2) flags |= WorkFiles.MARKDOWN;
        return flags | WorkFiles.AUTO | liveFlags(current.getInt(LIVE_SAVE, 3));
    }

    /** Extras flags for a 实况 save choice (see {@link #LIVE_SAVE}). */
    static int liveFlags(int choice) {
        return switch (choice) {
            case 1 -> WorkFiles.LIVE_IMAGE_ONLY;
            case 2 -> WorkFiles.LIVE_VIDEO_ONLY;
            case 3 -> WorkFiles.LIVE_MERGE;
            default -> 0;
        };
    }

    static int liveChoice(int extras) {
        if ((extras & WorkFiles.LIVE_MERGE) != 0) return 3;
        if ((extras & WorkFiles.LIVE_IMAGE_ONLY) != 0) return 1;
        if ((extras & WorkFiles.LIVE_VIDEO_ONLY) != 0) return 2;
        return 0;
    }

    static boolean canDownload(Context context) {
        if (!prefs(context).getBoolean("wifi_only", false)) return true;
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    /**
     * Applies the chosen theme the way the Android docs recommend: {@code UiModeManager#setApplicationNightMode}
     * on API 31+ (the system also uses it for the splash screen), {@code AppCompatDelegate#setDefaultNightMode}
     * below. Either way a change recreates the activity, which saves and restores its state.
     */
    static void applyTheme(Context context) {
        int chosen = prefs(context).getInt("theme", 0);
        if (Build.VERSION.SDK_INT >= 31) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
            context.getSystemService(UiModeManager.class).setApplicationNightMode(switch (chosen) {
                case 1 -> UiModeManager.MODE_NIGHT_NO;
                case 2 -> UiModeManager.MODE_NIGHT_YES;
                default -> UiModeManager.MODE_NIGHT_AUTO;
            });
            return;
        }
        AppCompatDelegate.setDefaultNightMode(switch (chosen) {
            case 1 -> AppCompatDelegate.MODE_NIGHT_NO;
            case 2 -> AppCompatDelegate.MODE_NIGHT_YES;
            default -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        });
    }
}
