package com.mercemay.douyindownloader;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Asks Android not to restrict the app in the background, so a long queue keeps downloading with the screen off. */
final class Battery {
    private static final String ASKED = "battery_asked";

    private Battery() {}

    static boolean unrestricted(Context context) {
        return context.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /** Opens the system prompt that lets the user remove battery restrictions for this app. */
    @SuppressLint("BatteryLife")
    static void request(MainActivity activity) {
        if (unrestricted(activity)) {
            openAppDetails(activity);
            return;
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException exception) {
            openAppDetails(activity);
        }
    }

    /** Before the first download: explain once and offer the system prompt. */
    static void offerOnce(MainActivity activity) {
        var prefs = QueuePreferences.prefs(activity);
        if (unrestricted(activity) || prefs.getBoolean(ASKED, false)) return;
        prefs.edit().putBoolean(ASKED, true).apply();
        new MaterialAlertDialogBuilder(activity).setTitle("允许后台下载")
                .setMessage("Android 可能会在锁屏后暂停后台下载。请允许「后台电量不限制」。\n\n"
                        + "一加 / OPPO 手机还需要在「设置 → 应用 → 抖音下载器 → 耗电管理」里打开「允许后台行为」。")
                .setNegativeButton("以后再说", null)
                .setPositiveButton("去设置", (dialog, which) -> request(activity)).show();
    }

    private static void openAppDetails(MainActivity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException ignored) {
            // No settings screen to open.
        }
    }
}
