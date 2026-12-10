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
    /** How 实况 frames are saved by default: 0 image + video, 1 image only, 2 video only. */
    static final String LIVE_SAVE = "live_save";

    private QueuePreferences() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("queue_settings", Context.MODE_PRIVATE);
    }

    static DownloadMode defaultMode(Context context) {
        return DownloadMode.read(prefs(context).getString("download_mode", "")).visibleChoice();
    }

    static int defaultExtras(Context context) {
        var current = prefs(context);
        int flags = current.getBoolean("save_cover", false) ? WorkFiles.COVER : 0;
        int text = current.getInt("save_text", 0);
        if (text != 0) flags |= WorkFiles.TEXT;
        if (text == 2) flags |= WorkFiles.MARKDOWN;
        return flags | liveFlags(current.getInt(LIVE_SAVE, 0));
    }

    /** Extras flags for a 实况 save choice (see {@link #LIVE_SAVE}). */
    static int liveFlags(int choice) {
        return switch (choice) {
            case 1 -> WorkFiles.LIVE_IMAGE_ONLY;
            case 2 -> WorkFiles.LIVE_VIDEO_ONLY;
            default -> 0;
        };
    }

    static int liveChoice(int extras) {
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
