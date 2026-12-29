package com.mercemay.douyindownloader;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;

/** Asks Android not to restrict the app in the background, so a long queue keeps downloading with the screen off. */
final class Battery {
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

    static void openAppDetails(MainActivity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException ignored) {
            // No settings screen to open.
        }
    }
}
