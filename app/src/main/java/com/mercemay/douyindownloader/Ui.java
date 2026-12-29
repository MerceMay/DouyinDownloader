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

    /** The state line at the top of a card: a white glyph in a filled circle, then the words. */
    static void heading(android.widget.TextView view, String text, int glyphRes, int colorRes) {
        stopLoading(view);
        Context context = view.getContext();
        var circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(context.getColor(colorRes));
        var glyph = context.getDrawable(glyphRes).mutate();
        glyph.setTint(context.getColor(R.color.on_accent));
        var icon = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{circle, glyph});
        int inset = dp(context, 6);
        icon.setLayerInset(1, inset, inset, inset, inset);
        icon.setBounds(0, 0, dp(context, 28), dp(context, 28));
        view.setCompoundDrawablesRelative(icon, null, null, null);
        view.setCompoundDrawablePadding(dp(context, 8));
        view.setText(text);
    }

    /**
     * {@link #heading} for a running download, with a ring around the icon that fills clockwise from 12 o'clock to
     * {@code fraction}; below zero the progress is unknown and a short arc turns instead.
     */
    static void loadingHeading(android.widget.TextView view, String text, int glyphRes, int colorRes, float fraction) {
        view.setText(text);
        if (!(view.getTag() instanceof ProgressRing)) {
            heading(view, text, glyphRes, colorRes);
            Context context = view.getContext();
            var ring = new ProgressRing(context.getColor(colorRes), dp(context, 2.5f));
            var still = (android.graphics.drawable.LayerDrawable) view.getCompoundDrawablesRelative()[0];
            var icon = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                    still.getDrawable(0), still.getDrawable(1), ring});
            int circle = dp(context, 5);
            int glyph = dp(context, 8);
            icon.setLayerInset(0, circle, circle, circle, circle);
            icon.setLayerInset(1, glyph, glyph, glyph, glyph);
            icon.setBounds(0, 0, dp(context, 28), dp(context, 28));
            view.setCompoundDrawablesRelative(icon, null, null, null);
            view.setTag(ring);
        }
        ((ProgressRing) view.getTag()).show(fraction);
    }

    /** Puts a turning arc in place of a button's icon until {@link #stopLoading} and a new icon replace it. */
    static void spin(android.widget.ImageView view, int colorRes) {
        stopLoading(view);
        var ring = new ProgressRing(view.getContext().getColor(colorRes), dp(view.getContext(), 2.5f));
        view.setImageDrawable(ring);
        view.setTag(ring);
        ring.show(-1);
    }

    /** Stops the ring of {@link #loadingHeading}, if the view shows one. */
    static void stopLoading(View view) {
        if (view != null && view.getTag() instanceof ProgressRing ring) {
            ring.stop();
            view.setTag(null);
        }
    }

    private static final class ProgressRing extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final int color;
        private final float width;
        private android.animation.ValueAnimator animator;
        private boolean turning;
        private float angle;
        private float filled;

        ProgressRing(int color, float width) {
            this.color = color;
            this.width = width;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeWidth(width);
        }

        void show(float fraction) {
            if (fraction < 0) {
                if (turning) return;
                stop();
                turning = true;
                animator = android.animation.ValueAnimator.ofFloat(0, 360);
                animator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                animator.addUpdateListener(value -> {
                    angle = (float) value.getAnimatedValue();
                    invalidateSelf();
                });
                animator.setDuration(900);
            } else {
                stop();
                turning = false;
                animator = android.animation.ValueAnimator.ofFloat(filled, Math.min(1f, fraction));
                animator.addUpdateListener(value -> {
                    filled = (float) value.getAnimatedValue();
                    invalidateSelf();
                });
                animator.setDuration(400);
            }
            animator.setInterpolator(new android.view.animation.LinearInterpolator());
            animator.start();
        }

        void stop() {
            if (animator != null) animator.cancel();
            animator = null;
            turning = false;
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            var box = new android.graphics.RectF(getBounds());
            box.inset(width / 2, width / 2);
            paint.setColor(color);
            paint.setAlpha(60);
            canvas.drawOval(box, paint);
            paint.setAlpha(255);
            // -90 degrees is 12 o'clock.
            if (turning) canvas.drawArc(box, angle - 90, 90, false, paint);
            else if (filled > 0) canvas.drawArc(box, -90, 360 * filled, false, paint);
        }

        @Override public void setAlpha(int alpha) {}

        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** Sets a text, fading it in when it replaces a different one. */
    static void fadeText(android.widget.TextView view, CharSequence text) {
        CharSequence old = view.getText();
        if (android.text.TextUtils.equals(old, text)) return;
        view.setText(text);
        if (old.length() == 0) return;
        view.setAlpha(0f);
        view.animate().alpha(1f).setDuration(300);
    }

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
