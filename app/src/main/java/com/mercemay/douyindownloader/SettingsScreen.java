package com.mercemay.douyindownloader;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.List;

/** Settings: one page of grouped cards. Each row is a name plus a value, chevron or switch. */
final class SettingsScreen {
    private static final String[] THEMES = {"跟随系统", "浅色", "深色"};
    private static final String[] TEXT_FORMATS = {"不保存", "TXT", "Markdown"};

    private final MainActivity activity;
    private final SharedPreferences prefs;
    private DownloadPage page;
    private TextView accountValue;
    private TextView folderValue;
    private TextView recordsValue;
    private TextView batteryValue;

    SettingsScreen(MainActivity activity) {
        this.activity = activity;
        prefs = QueuePreferences.prefs(activity);
    }

    static final String PAGE_SETTINGS = "settings";
    static final String PAGE_RECORDS = "records";
    static final String[] LIVE_SAVE = {"图片 + 视频", "仅图片", "仅视频"};

    void open() {
        DownloadPage opened = settingsPage();
        if (opened != null) opened.show();
    }

    /** Reopens a saved page without animation after the activity was recreated; null if the key is unknown. */
    DownloadPage restore(String key) {
        DownloadPage restored = switch (key) {
            case PAGE_SETTINGS -> settingsPage();
            case PAGE_RECORDS -> recordsPage();
            default -> null;
        };
        if (restored != null) restored.restore();
        return restored;
    }

    private DownloadPage settingsPage() {
        if (page != null) return null;
        page = new DownloadPage(activity, activity.getString(R.string.settings), body(), null);
        page.key = PAGE_SETTINGS;
        page.onReveal = this::refresh;
        page.onClose = () -> page = null;
        return page;
    }

    private View body() {
        LinearLayout content = column();

        LinearLayout account = group(content, "账号");
        accountValue = value(account, "抖音账号", "", () -> MediaScreens.browse(activity, null, true));
        toggle(account, "使用网页会话", "web_session", false);
        value(account, "清除网页会话", "", this::clearSession);
        value(account, "浏览抖音", "", () -> MediaScreens.browse(activity, null, false));

        LinearLayout download = group(content, "下载");
        TextView[] mode = new TextView[1];
        mode[0] = value(download, "默认画质", modeLabel(), () -> chooseMode(mode[0]));
        toggle(download, "质量优先解析", "quality_first", true);
        toggle(download, "读取剪贴板后直接下载", QueuePreferences.CLIPBOARD_DIRECT, true);
        options(download, "实况默认保存", QueuePreferences.LIVE_SAVE, 0, LIVE_SAVE);
        batteryValue = value(download, "后台电量不限制", "", () -> Battery.request(activity));

        LinearLayout storage = group(content, "存储与归档");
        folderValue = value(storage, "保存位置", directoryLabel(), this::chooseDirectory);
        TextView[] name = new TextView[1];
        name[0] = value(storage, "文件命名", filenameLabel(), () -> filename(name[0]));
        options(storage, "文案格式", "save_text", 0, TEXT_FORMATS);
        toggle(storage, "默认保存封面", "save_cover", false);
        toggle(storage, "按作者归档", "folder_author", false);
        toggle(storage, "按作品归档", "folder_work", false);
        toggle(storage, "跳过已保存媒体", "dedup", true);
        toggle(storage, "相册时间按发布日期", "publish_date", false);

        LinearLayout network = group(content, "网络");
        numbers(network, "请求超时", "request_timeout", 20, new int[]{10, 20, 30, 45, 60}, " 秒");
        numbers(network, "请求重试", "request_retries", 1, new int[]{0, 1, 2, 3}, " 次");
        TextView[] proxy = new TextView[1];
        proxy[0] = value(network, "代理", proxyLabel(), () -> proxy(proxy[0]));
        toggle(network, "媒体下载使用代理", "proxy_media", false);
        toggle(network, "仅通过 Wi-Fi 下载", "wifi_only", false);

        LinearLayout look = group(content, "外观与通知");
        TextView[] theme = new TextView[1];
        theme[0] = value(look, "主题", THEMES[prefs.getInt("theme", 0)], () -> chooseTheme(theme[0]));
        toggle(look, "保持屏幕常亮", "keep_awake", false);
        toggle(look, "下载结果通知", "notify_results", true);
        value(look, "通知权限", "", () -> activity.startActivity(
                new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName())));

        LinearLayout records = group(content, "记录");
        recordsValue = value(records, "下载记录", "", this::records);
        value(records, "导出记录", "", () -> HistoryExport.choose(activity));
        value(records, "导出日志", "", () -> HistoryExport.chooseLog(activity));

        LinearLayout about = group(content, "关于");
        value(about, "检查更新", Updates.current(activity), () -> Updates.check(activity, true));
        value(about, "源代码", "GitHub", () -> openLink(Updates.SOURCE));
        value(about, "作者", "MerceMay", () -> openLink(Updates.AUTHOR));
        return scroll(content);
    }

    private void openLink(String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException exception) {
            toast("手机上没有浏览器");
        }
    }

    private void refresh() {
        if (accountValue != null) accountValue.setText(MediaScreens.hasSession() ? "已登录" : "未登录");
        if (recordsValue != null) {
            long count = QueueDb.get(activity).tasks().stream().filter(task -> QueueDb.FINISHED.equals(task.state())).count();
            recordsValue.setText(count + " 条");
        }
        if (batteryValue != null) batteryValue.setText(Battery.unrestricted(activity) ? "已允许" : "未允许");
    }

    // ----- Actions -------------------------------------------------------------------------

    private void clearSession() {
        new MaterialAlertDialogBuilder(activity).setTitle("清除网页会话？")
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton("清除", (dialog, which) -> {
                    var cookies = android.webkit.CookieManager.getInstance();
                    cookies.removeAllCookies(removed -> {
                        cookies.flush();
                        refresh();
                    });
                }).show();
    }

    private String modeLabel() {
        return activity.getString(QueuePreferences.defaultMode(activity).label);
    }

    private void chooseMode(TextView summary) {
        List<DownloadMode> choices = DownloadMode.CHOICES;
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = activity.getString(choices.get(i).label);
        int current = choices.indexOf(QueuePreferences.defaultMode(activity));
        new MaterialAlertDialogBuilder(activity).setTitle("默认画质")
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    prefs.edit().putString("download_mode", choices.get(which).key).apply();
                    summary.setText(labels[which]);
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseTheme(TextView summary) {
        new MaterialAlertDialogBuilder(activity).setTitle("主题")
                .setSingleChoiceItems(THEMES, prefs.getInt("theme", 0), (dialog, which) -> {
                    dialog.dismiss();
                    if (which == prefs.getInt("theme", 0)) return;
                    prefs.edit().putInt("theme", which).apply();
                    summary.setText(THEMES[which]);
                    // The system recreates the activity with the new theme; the open pages and their
                    // scroll positions are saved and restored by MainActivity.
                    QueuePreferences.applyTheme(activity);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseDirectory() {
        var input = new android.widget.EditText(activity);
        input.setSingleLine();
        input.setText(StorageTarget.root(activity).getPath());
        input.setSelection(input.getText().length());
        int pad = Ui.dp(activity, 24);
        var frame = new android.widget.FrameLayout(activity);
        frame.setPadding(pad, Ui.dp(activity, 8), pad, 0);
        frame.addView(input);
        new MaterialAlertDialogBuilder(activity).setTitle("保存位置").setView(frame)
                .setPositiveButton("保存", (dialog, which) -> {
                    String path = input.getText().toString().trim();
                    if (!path.startsWith("/")) {
                        toast("请输入以 / 开头的完整路径");
                        return;
                    }
                    prefs.edit().putString("save_dir", path).apply();
                    if (folderValue != null) folderValue.setText(directoryLabel());
                })
                .setNeutralButton("恢复默认", (dialog, which) -> {
                    prefs.edit().remove("save_dir").apply();
                    if (folderValue != null) folderValue.setText(directoryLabel());
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private String directoryLabel() {
        String path = StorageTarget.root(activity).getPath();
        String prefix = "/storage/emulated/0/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static final String[][] NAME_PARTS = {{"日期", "{date}"}, {"作者", "{author}"}, {"标题", "{title}"},
            {"作品 ID", "{id}"}};

    private String template() {
        return prefs.getString("file_template", WorkFiles.DEFAULT_TEMPLATE);
    }

    /** The template in words, e.g. "日期_作者_标题". */
    private static String describe(String template) {
        String text = template;
        for (String[] part : NAME_PARTS) text = text.replace(part[1], part[0]);
        return text;
    }

    private String filenameLabel() {
        return describe(template());
    }

    private void filename(TextView summary) {
        var layout = inputLayout("文件名");
        TextInputEditText input = (TextInputEditText) layout.getEditText();
        input.setText(template());
        // Four equal tokens on one row; tapping one inserts it at the cursor, joined with "_".
        var row = new LinearLayout(activity);
        for (String[] part : NAME_PARTS) {
            var token = new TextView(activity);
            token.setText(part[0]);
            token.setTextSize(14);
            token.setGravity(Gravity.CENTER);
            token.setMaxLines(1);
            token.setTextColor(activity.getColor(R.color.on_accent_soft));
            token.setBackgroundResource(R.drawable.bg_token);
            token.setOnClickListener(view -> {
                if (input.getText() == null) return;
                Ui.tick(view);
                int at = Math.max(0, input.getSelectionStart());
                String before = input.getText().subSequence(0, at).toString();
                input.getText().insert(at, (before.isEmpty() || before.endsWith("_") ? "" : "_") + part[1]);
            });
            var params = new LinearLayout.LayoutParams(0, dp(40), 1);
            if (row.getChildCount() > 0) params.setMarginStart(dp(8));
            row.addView(token, params);
        }
        var example = new TextView(activity);
        example.setTextSize(13);
        example.setTextColor(activity.getColor(R.color.on_surface_variant));
        example.setPadding(dp(4), dp(10), dp(4), 0);
        Runnable preview = () -> {
            String pattern = input.getText() == null ? "" : input.getText().toString().trim();
            if (pattern.isEmpty()) pattern = WorkFiles.DEFAULT_TEMPLATE;
            example.setText(pattern.replace("{date}", "2026-12-07").replace("{author}", "作者")
                    .replace("{title}", "作品标题").replace("{id}", "7708782230042104804") + ".mp4");
        };
        preview.run();
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable editable) { preview.run(); }
        });
        var box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(layout);
        var rowParams = new LinearLayout.LayoutParams(-1, -2);
        rowParams.topMargin = dp(10);
        box.addView(row, rowParams);
        box.addView(example);
        new MaterialAlertDialogBuilder(activity).setTitle("文件命名").setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("恢复默认", (dialog, which) -> {
                    prefs.edit().remove("file_template").apply();
                    summary.setText(filenameLabel());
                })
                .setPositiveButton("保存", (dialog, which) -> {
                    String pattern = input.getText() == null ? "" : input.getText().toString().trim();
                    if (pattern.isEmpty() || pattern.equals(WorkFiles.DEFAULT_TEMPLATE)) {
                        prefs.edit().remove("file_template").apply();
                    } else prefs.edit().putString("file_template", pattern).apply();
                    summary.setText(filenameLabel());
                }).show();
    }

    private String proxyLabel() { return prefs.getString("network_proxy", "").isEmpty() ? "关闭" : "已设置"; }

    private void proxy(TextView summary) {
        var layout = inputLayout("http:// 或 socks5://");
        TextInputEditText address = (TextInputEditText) layout.getEditText();
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(prefs.getString("network_proxy", ""));
        var box = new LinearLayout(activity);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(layout, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity).setTitle("代理").setView(box)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton("保存", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = address.getText() == null ? "" : address.getText().toString().trim();
            try {
                DownloadNetwork.parseProxy(value);
                prefs.edit().putString("network_proxy", value).apply();
                summary.setText(proxyLabel());
                dialog.dismiss();
            } catch (IllegalArgumentException exception) {
                layout.setError("请输入有效的代理地址和端口");
            }
        });
    }

    private void records() {
        recordsPage().show();
    }

    private DownloadPage recordsPage() {
        var records = new DownloadPage(activity, "下载记录", recordsBody(), null);
        records.key = PAGE_RECORDS;
        return records;
    }

    private View recordsBody() {
        LinearLayout content = column();
        LinearLayout history = group(content, null);
        int shown = 0;
        for (QueueDb.Task task : QueueDb.get(activity).tasks()) {
            if (!QueueDb.FINISHED.equals(task.state())) continue;
            if (++shown > 300) break;
            value(history, task.title().isEmpty() ? task.url() : task.title(), "", () -> activity.openSaved(task.resultUri()));
        }
        if (shown == 0) {
            TextView empty = new TextView(activity);
            empty.setText("暂无下载记录");
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(activity.getColor(R.color.on_surface_variant));
            history.addView(empty, new LinearLayout.LayoutParams(-1, dp(96)));
        }
        return scroll(content);
    }

    // ----- Rows ----------------------------------------------------------------------------

    private void options(LinearLayout group, String title, String key, int fallback, String[] labels) {
        TextView[] summary = new TextView[1];
        summary[0] = value(group, title, labels[prefs.getInt(key, fallback)], () -> new MaterialAlertDialogBuilder(activity)
                .setTitle(title).setSingleChoiceItems(labels, prefs.getInt(key, fallback), (dialog, which) -> {
                    prefs.edit().putInt(key, which).apply();
                    summary[0].setText(labels[which]);
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show());
    }

    private void numbers(LinearLayout group, String title, String key, int fallback, int[] values, String suffix) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] + suffix;
        TextView[] summary = new TextView[1];
        summary[0] = value(group, title, prefs.getInt(key, fallback) + suffix, () -> {
            int index = 0;
            int stored = prefs.getInt(key, fallback);
            for (int i = 0; i < values.length; i++) if (values[i] == stored) index = i;
            new MaterialAlertDialogBuilder(activity).setTitle(title)
                    .setSingleChoiceItems(labels, index, (dialog, which) -> {
                        prefs.edit().putInt(key, values[which]).apply();
                        summary[0].setText(labels[which]);
                        dialog.dismiss();
                    }).setNegativeButton(android.R.string.cancel, null).show();
        });
    }

    private TextView value(LinearLayout group, String title, String summary, Runnable open) {
        LinearLayout row = row(group, title);
        TextView value = new TextView(activity);
        value.setText(summary);
        value.setTextSize(14);
        value.setMaxLines(1);
        value.setFontFeatureSettings("tnum");
        value.setTextColor(activity.getColor(R.color.on_surface_variant));
        row.addView(value);
        if (open != null) {
            var chevron = new ImageView(activity);
            chevron.setImageResource(R.drawable.ic_chevron_right);
            chevron.setImageTintList(ColorStateList.valueOf(activity.getColor(R.color.on_surface_faint)));
            chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var params = new LinearLayout.LayoutParams(dp(20), dp(20));
            params.setMarginStart(dp(4));
            row.addView(chevron, params);
            row.setBackgroundResource(selectable());
            row.setOnClickListener(view -> open.run());
        }
        return value;
    }

    private void toggle(LinearLayout group, String title, String key, boolean initial) {
        LinearLayout row = row(group, title);
        var control = new MaterialSwitch(activity);
        control.setContentDescription(title);
        control.setChecked(prefs.getBoolean(key, initial));
        control.setOnCheckedChangeListener((view, enabled) -> {
            prefs.edit().putBoolean(key, enabled).apply();
            Ui.tick(view);
        });
        row.addView(control);
        row.setBackgroundResource(selectable());
        row.setOnClickListener(view -> control.toggle());
    }

    private LinearLayout row(LinearLayout group, String title) {
        if (group.getChildCount() > 0) {
            var divider = new View(activity);
            divider.setBackgroundColor(activity.getColor(R.color.divider));
            var line = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.5f)));
            line.setMarginStart(dp(16));
            group.addView(divider, line);
        }
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(12), 0);
        var name = new TextView(activity);
        name.setText(title);
        name.setTextAppearance(R.style.Text_App_Body);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginEnd(dp(12));
        row.addView(name, params);
        group.addView(row, new LinearLayout.LayoutParams(-1, activity.getResources().getDimensionPixelSize(R.dimen.row_height)));
        return row;
    }

    private LinearLayout group(LinearLayout parent, String label) {
        if (label != null) {
            var title = new TextView(activity);
            title.setText(label);
            title.setTextAppearance(R.style.Text_App_GroupLabel);
            title.setAccessibilityHeading(true);
            title.setPadding(dp(16), parent.getChildCount() == 0 ? dp(4) : dp(22), dp(16), dp(8));
            parent.addView(title);
        }
        var group = new LinearLayout(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setBackgroundResource(R.drawable.bg_group);
        group.setClipToOutline(true);
        parent.addView(group, new LinearLayout.LayoutParams(-1, -2));
        return group;
    }

    private LinearLayout column() {
        var body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int margin = activity.getResources().getDimensionPixelSize(R.dimen.page_margin);
        body.setPadding(margin, dp(4), margin, dp(16));
        return body;
    }

    private TextInputLayout inputLayout(String hint) {
        var layout = new TextInputLayout(activity, null,
                com.google.android.material.R.attr.textInputOutlinedStyle);
        layout.setHint(hint);
        float radius = dp(14);
        layout.setBoxCornerRadii(radius, radius, radius, radius);
        var input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        layout.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return layout;
    }

    private int selectable() {
        var value = new android.util.TypedValue();
        activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private ScrollView scroll(View content) {
        var scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.addView(content);
        return scroll;
    }

    private int dp(float amount) { return Ui.dp(activity, amount); }

    private void toast(String message) {
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_SHORT).show();
    }
}
