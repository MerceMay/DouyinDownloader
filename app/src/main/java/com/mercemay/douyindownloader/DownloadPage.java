package com.mercemay.douyindownloader;

import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;

/** A full-screen secondary page (settings, records, web login) stacked over the home screen. */
final class DownloadPage {
    final LinearLayout root;
    final MaterialToolbar toolbar;
    private final MainActivity activity;
    private final View body;
    /** Set for pages that can be reopened after the activity is recreated (theme switch, rotation). */
    String key;
    Runnable onClose;
    Runnable onPause;
    Runnable onReveal;

    DownloadPage(MainActivity activity, String title, View body, View footer) {
        this.activity = activity;
        this.body = body;
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(activity.getColor(R.color.canvas));
        toolbar = new MaterialToolbar(activity);
        toolbar.setTitle(title);
        toolbar.setTitleTextAppearance(activity, R.style.Text_App_PageTitle);
        toolbar.setTitleTextColor(activity.getColor(R.color.on_surface));
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(activity.getColor(R.color.on_surface));
        toolbar.setNavigationContentDescription(R.string.settings_back);
        toolbar.setNavigationOnClickListener(view -> dismiss());
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(activity, 60)));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        if (footer != null) root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        root.setClickable(true);
        root.setFocusableInTouchMode(true);
        Ui.applyInsets(root, footer != null ? footer : body, true);
    }

    int scrollY() { return body.getScrollY(); }

    /** Scrolls back to a saved position once the body has been measured (before that a ScrollView clamps to 0). */
    void restoreScroll(int y) {
        if (y <= 0) return;
        body.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                body.getViewTreeObserver().removeOnPreDrawListener(this);
                body.scrollTo(0, y);
                return true;
            }
        });
    }

    void show() { activity.pushPage(this, true); }
    /** Shows the page at once, without the slide-in: used when restoring the screen the user was on. */
    void restore() { activity.pushPage(this, false); }
    void dismiss() { activity.closePage(this); }

    static int dp(AppCompatActivity activity, int size) {
        return Ui.dp(activity, size);
    }
}
