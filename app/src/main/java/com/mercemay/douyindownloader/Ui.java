package com.mercemay.douyindownloader;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.Locale;

/** Small shared helpers for the visual layer: units, haptics, insets and number formatting. */
final class Ui {
    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Light tick for selection changes (quality chips, filters). */
    static void tick(View view) {
        view.performHapticFeedback(Build.VERSION.SDK_INT >= 34
                ? HapticFeedbackConstants.SEGMENT_TICK : HapticFeedbackConstants.CLOCK_TICK);
    }

    /** Confirming feedback for committing actions (add to queue, pause, resume). */
    static void confirm(View view) {
        view.performHapticFeedback(Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** Draw behind transparent status and navigation bars, with bar icons matching the theme. */
    static void edgeToEdge(Window window) {
        WindowCompat.setDecorFitsSystemWindows(window, false);
        var bars = WindowCompat.getInsetsController(window, window.getDecorView());
        boolean dark = (window.getContext().getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bars.setAppearanceLightStatusBars(!dark);
        bars.setAppearanceLightNavigationBars(!dark);
        window.setNavigationBarContrastEnforced(false);
        window.setStatusBarContrastEnforced(false);
    }

    /**
     * Pads {@code frame} for the status bar, cutout and side insets, and pads {@code scroller} at the bottom
     * so its content scrolls under the gesture bar instead of stopping above a solid strip.
     */
    static void applyInsets(View frame, View scroller, boolean includeIme) {
        int baseBottom = scroller == null ? 0 : scroller.getPaddingBottom();
        int frameBottom = frame.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(frame, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int bottom = bars.bottom;
            if (includeIme) bottom = Math.max(bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom);
            view.setPadding(bars.left, bars.top, bars.right, scroller == null ? frameBottom + bottom : frameBottom);
            if (scroller != null) {
                scroller.setPadding(scroller.getPaddingLeft(), scroller.getPaddingTop(),
                        scroller.getPaddingRight(), baseBottom + bottom);
                if (scroller instanceof ViewGroup group) group.setClipToPadding(false);
            }
            return insets;
        });
        // Insets requested before the view is attached are dropped; ask again once it is in the window,
        // otherwise a page added later draws its toolbar under the status bar.
        if (frame.isAttachedToWindow()) ViewCompat.requestApplyInsets(frame);
        else frame.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                view.removeOnAttachStateChangeListener(this);
                ViewCompat.requestApplyInsets(view);
            }
            @Override public void onViewDetachedFromWindow(View view) {}
        });
    }

    static String bytes(long value) {
        if (value <= 0) return "0 MB";
        if (value < 1_000_000) return String.format(Locale.ROOT, "%.0f KB", value / 1000.0);
        if (value < 1_000_000_000) return String.format(Locale.ROOT, "%.1f MB", value / 1_000_000.0);
        return String.format(Locale.ROOT, "%.2f GB", value / 1_000_000_000.0);
    }

    /** Transfer pair that keeps the same unit on both sides, e.g. "64.5 / 153.6 MB". */
    static String transfer(long done, long total) {
        if (total >= 1_000_000_000) {
            return String.format(Locale.ROOT, "%.2f / %.2f GB", done / 1_000_000_000.0, total / 1_000_000_000.0);
        }
        return String.format(Locale.ROOT, "%.1f / %.1f MB", done / 1_000_000.0, total / 1_000_000.0);
    }

    static String speed(long bytesPerSecond) {
        if (bytesPerSecond < 1_000_000) return String.format(Locale.ROOT, "%.0f KB/s", bytesPerSecond / 1000.0);
        return String.format(Locale.ROOT, "%.1f MB/s", bytesPerSecond / 1_000_000.0);
    }

    static String duration(long millis) {
        long seconds = Math.max(0, Math.round(millis / 1000.0));
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}
