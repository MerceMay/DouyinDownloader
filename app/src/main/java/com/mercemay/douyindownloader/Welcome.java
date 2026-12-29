package com.mercemay.douyindownloader;

import android.Manifest;
import android.app.NotificationManager;
import android.os.Build;
import android.view.View;
import android.widget.TextView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;

/** The card shown on first launch: what the app asks for, each granted with its own button. */
final class Welcome {
    private static final String SHOWN = "welcome_shown";

    private static BottomSheetDialog sheet;

    private Welcome() {}

    static void offer(MainActivity activity) {
        var prefs = QueuePreferences.prefs(activity);
        boolean needed = !StorageAccess.granted(activity);
        // File access is required, so the card comes back until it is granted; the rest is only offered once.
        if (!needed && (prefs.getBoolean(SHOWN, false) || notifications(activity) && Battery.unrestricted(activity))) return;
        prefs.edit().putBoolean(SHOWN, true).apply();
        sheet = new BottomSheetDialog(activity);
        View content = activity.getLayoutInflater().inflate(R.layout.sheet_welcome, null);
        content.findViewById(R.id.welcome_storage).setOnClickListener(v -> StorageAccess.request(activity));
        content.findViewById(R.id.welcome_notify).setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) {
                activity.getSharedPreferences("notifications", android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean("asked", true).apply();
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        });
        content.findViewById(R.id.welcome_battery).setOnClickListener(v -> Battery.request(activity));
        content.findViewById(R.id.welcome_done).setOnClickListener(v -> sheet.dismiss());
        sheet.setContentView(content);
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.setOnDismissListener(d -> sheet = null);
        sheet.show();
        refresh(activity);
    }

    /** Updates the buttons after returning from a system dialog or settings screen. */
    static void refresh(MainActivity activity) {
        if (sheet == null) return;
        mark(activity, sheet.findViewById(R.id.welcome_storage), StorageAccess.granted(activity));
        mark(activity, sheet.findViewById(R.id.welcome_notify), notifications(activity));
        mark(activity, sheet.findViewById(R.id.welcome_battery), Battery.unrestricted(activity));
    }

    private static boolean notifications(MainActivity activity) {
        return activity.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private static void mark(MainActivity activity, TextView button, boolean granted) {
        if (button == null) return;
        button.setText(granted ? "已允许" : "允许");
        button.setEnabled(!granted);
        button.setTextColor(activity.getColor(granted ? R.color.state_success : R.color.on_accent_soft));
        ((MaterialButton) button).setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                activity.getColor(granted ? android.R.color.transparent : R.color.accent_soft)));
    }
}
