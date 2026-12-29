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
    private TextView folderValue;
    private MaterialSwitch notifySwitch;

    SettingsScreen(MainActivity activity) {
        this.activity = activity;
        prefs = QueuePreferences.prefs(activity);
    }

    static final String PAGE_SETTINGS = "settings";
    static final String PAGE_ARCHIVE = "archive";
    static final String PAGE_MEDIA = "media";
    static final String PAGE_NETWORK = "network";
    static final String PAGE_ACCOUNT = "account";
    static final String PAGE_ABOUT = "about";
    /** Same order as {@link LivePhotoFormat}. */
    private static final String[] LIVE_FORMATS = {"自动", "标准格式", "小米", "OPPO / 一加", "三星", "vivo", "华为"};
    static final String[] LIVE_SAVE = {"图片 + 视频", "仅图片", "仅视频", "实况图"};
    /** The order the 实况 choices are shown in; the values are their positions in {@link #LIVE_SAVE}. */
    private static final int[] LIVE_ORDER = {3, 0, 1, 2};
    private static final String[] MIXED = {"全部", "仅图片", "仅视频"};
    private static final String[] FOLDER_NAMES = {"仅 ID", "名称 + ID"};

    void open() {
        DownloadPage opened = settingsPage();
        if (opened != null) opened.show();
    }

    /** Reopens a saved page without animation after the activity was recreated; null if the key is unknown. */
    DownloadPage restore(String key) {
        DownloadPage restored = switch (key) {
            case PAGE_SETTINGS -> settingsPage();
            case PAGE_ARCHIVE, PAGE_MEDIA, PAGE_NETWORK, PAGE_ACCOUNT, PAGE_ABOUT -> sub(key);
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
        accountCard(group(content, null), () -> sub(PAGE_ACCOUNT).show());

        LinearLayout download = group(content, "下载");
        value(download, "媒体与格式", "", () -> sub(PAGE_MEDIA).show());
        value(download, "保存与记录", "", () -> sub(PAGE_ARCHIVE).show());
        value(download, "网络与下载", "", () -> sub(PAGE_NETWORK).show());

        LinearLayout clipboard = group(content, "剪贴板");
        MaterialSwitch read = toggle(clipboard, "自动读取剪贴板", QueuePreferences.CLIPBOARD_READ, true);
        // What happens after reading only matters while reading is on.
        var direct = new LinearLayout(activity);
        direct.setOrientation(LinearLayout.VERTICAL);
        clipboard.addView(direct, new LinearLayout.LayoutParams(-1, -2));
        direct.addView(new View(activity), new LinearLayout.LayoutParams(0, 0));
        toggle(direct, "读取后直接下载", QueuePreferences.CLIPBOARD_DIRECT, true);
        direct.setVisibility(read.isChecked() ? View.VISIBLE : View.GONE);
        read.setOnCheckedChangeListener((view, on) -> {
            prefs.edit().putBoolean(QueuePreferences.CLIPBOARD_READ, on).apply();
            Ui.tick(view);
            android.transition.TransitionManager.beginDelayedTransition(content);
            direct.setVisibility(on ? View.VISIBLE : View.GONE);
        });

        LinearLayout look = group(content, "通用");
        TextView[] theme = new TextView[1];
        theme[0] = picker(value(look, "主题", THEMES[prefs.getInt("theme", 0)],
                () -> choose("主题", THEMES, prefs.getInt("theme", 0), which -> {
                    if (which == prefs.getInt("theme", 0)) return;
                    prefs.edit().putInt("theme", which).apply();
                    theme[0].setText(THEMES[which]);
                    // The system recreates the activity with the new theme; MainActivity restores the open pages.
                    QueuePreferences.applyTheme(activity);
                })));
        notifySwitch = system(look, "下载结果通知", notificationsOn(), this::setNotifications);
        value(look, "后台电量不限制", "", () -> Battery.openAppDetails(activity));
        toggle(look, "保持屏幕常亮", "keep_awake", false);

        LinearLayout about = group(content, null);
        ((LinearLayout.LayoutParams) about.getLayoutParams()).topMargin = dp(22);
        value(about, "关于", Updates.current(activity), () -> sub(PAGE_ABOUT).show());
        return scroll(content);
    }

    /** A second-level page; it is rebuilt each time it is opened. */
    private DownloadPage sub(String key) {
        LinearLayout content = column();
        String title = switch (key) {
            case PAGE_MEDIA -> media(content);
            case PAGE_ARCHIVE -> archive(content);
            case PAGE_NETWORK -> network(content);
            case PAGE_ABOUT -> about(content);
            default -> account(content);
        };
        var opened = new DownloadPage(activity, title, scroll(content), null);
        opened.key = key;
        opened.onReveal = key.equals(PAGE_ACCOUNT) ? () -> {
            refresh();
            if (MediaScreens.hasSession() && AccountCheck.state(prefs) != AccountCheck.State.VALID) verifyAccount(false);
        } : this::refresh;
        opened.onClose = () -> {
            refresh();
            // Leaving the page applies what was changed there to the saved files, all at once.
            if (key.equals(PAGE_ARCHIVE) && Migration.pending(activity)) {
                long saved = QueueDb.get(activity).tasks().stream()
                        .filter(task -> !task.resultUri().isEmpty()).count();
                if (saved > 0) toast("正在迁移 " + saved + " 条记录的文件");
                Migration.start(activity);
            }
        };
        refresh();
        return opened;
    }

    /** Puts a second, smaller line under a switch row's title. */
    private void describe(MaterialSwitch control, String text) {
        describeRow((LinearLayout) control.getParent(), text);
    }

    private void describeRow(LinearLayout row, String text) {
        TextView title = (TextView) row.getChildAt(0);
        var column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        row.removeViewAt(0);
        column.addView(title, new LinearLayout.LayoutParams(-2, -2));
        var detail = new TextView(activity);
        detail.setText(text);
        detail.setTextSize(12);
        detail.setTextColor(activity.getColor(R.color.on_surface_variant));
        column.addView(detail);
        var params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginEnd(dp(12));
        row.addView(column, 0, params);
        row.setPadding(dp(16), dp(10), dp(12), dp(10));
        row.getLayoutParams().height = -2;
    }

    private MaterialSwitch hideSwitch;

    /** The switch mirrors the ".nomedia" file in the save folder rather than a stored preference. */
    private void hiddenSwitch(LinearLayout group) {
        LinearLayout row = row(group, "从相册中隐藏");
        hideSwitch = new MaterialSwitch(activity);
        hideSwitch.setContentDescription("从相册中隐藏");
        hideSwitch.setChecked(StorageTarget.hidden(activity));
        hideSwitch.setOnCheckedChangeListener((view, hidden) -> {
            if (!view.isEnabled() || hidden == StorageTarget.hidden(activity)) return;
            Ui.tick(view);
            // Creating or deleting .nomedia makes the media library go through the folder before the call returns,
            // which takes seconds with many files, so it runs off the main thread.
            view.setEnabled(false);
            var context = activity.getApplicationContext();
            new Thread(() -> {
                boolean done = StorageTarget.setHidden(context, hidden);
                activity.runOnUiThread(() -> {
                    view.setEnabled(true);
                    if (done) toast("相册正在更新，可能需要几秒");
                    else {
                        view.setChecked(!hidden);
                        toast("无法修改保存文件夹，请检查文件访问权限");
                    }
                });
            }, "nomedia").start();
        });
        row.addView(hideSwitch);
        row.setBackgroundResource(selectable());
        row.setOnClickListener(view -> {
            if (hideSwitch.isEnabled()) hideSwitch.toggle();
        });
        describe(hideSwitch, "隐藏后实况图无法在相册中播放");
    }

    private String media(LinearLayout content) {
        LinearLayout quality = group(content, "视频");
        TextView[] mode = new TextView[1];
        // Only the original has choices of its own; they are not there at all for a fixed resolution.
        var originalRows = new LinearLayout(activity);
        originalRows.setOrientation(LinearLayout.VERTICAL);
        Runnable originalOnly = () -> {
            DownloadMode chosen = QueuePreferences.defaultMode(activity);
            android.transition.TransitionManager.beginDelayedTransition(content);
            originalRows.setVisibility(chosen == DownloadMode.ORIGINAL ? View.VISIBLE : View.GONE);
        };
        mode[0] = picker(value(quality, "画质偏好", modeLabel(), () -> chooseMode(mode[0], originalOnly)));
        quality.addView(originalRows, new LinearLayout.LayoutParams(-1, -2));
        originalRows.addView(new View(activity), new LinearLayout.LayoutParams(0, 0));
        describe(toggle(originalRows, "超清替代", "prefer_sharper", true), "有比原画分辨率更高的版本时，下载它");
        describe(toggle(originalRows, "原画回退", "original_fallback", true), "取不到原画时，下载最高可用画质");
        originalOnly.run();

        LinearLayout live = group(content, "实况");
        // The motion photo format only exists for a merged 实况图.
        var mergedRows = new LinearLayout(activity);
        mergedRows.setOrientation(LinearLayout.VERTICAL);
        Runnable mergedOnly = () -> {
            android.transition.TransitionManager.beginDelayedTransition(content);
            mergedRows.setVisibility(prefs.getInt(QueuePreferences.LIVE_SAVE, 3) == 3 ? View.VISIBLE : View.GONE);
        };
        TextView[] save = new TextView[1];
        save[0] = picker(value(live, "保存方式", LIVE_SAVE[prefs.getInt(QueuePreferences.LIVE_SAVE, 3)], () -> {
            String[] labels = new String[LIVE_ORDER.length];
            int current = 0;
            for (int i = 0; i < labels.length; i++) {
                labels[i] = LIVE_SAVE[LIVE_ORDER[i]];
                if (LIVE_ORDER[i] == prefs.getInt(QueuePreferences.LIVE_SAVE, 3)) current = i;
            }
            choose("实况保存方式", labels, current, which -> {
                prefs.edit().putInt(QueuePreferences.LIVE_SAVE, LIVE_ORDER[which]).apply();
                save[0].setText(labels[which]);
                mergedOnly.run();
            });
        }));
        live.addView(mergedRows, new LinearLayout.LayoutParams(-1, -2));
        mergedRows.addView(new View(activity), new LinearLayout.LayoutParams(0, 0));
        options(mergedRows, "实况图格式", "live_format", 0, LIVE_FORMATS);
        mergedOnly.run();

        LinearLayout gallery = group(content, "图文");
        TextView[] range = new TextView[1];
        range[0] = picker(value(gallery, "下载范围", MIXED[QueuePreferences.mixedContent(activity)],
                () -> choose("下载范围", MIXED, QueuePreferences.mixedContent(activity), which -> {
                    prefs.edit().putInt(QueuePreferences.MIXED, which).apply();
                    range[0].setText(MIXED[which]);
                })));

        LinearLayout extra = group(content, "附加内容");
        describe(toggle(extra, "视频封面", "save_cover", false), "另存一张封面图");
        options(extra, "作品文案", "save_text", 0, TEXT_FORMATS);
        describeRow((LinearLayout) extra.getChildAt(extra.getChildCount() - 1), "另存文字描述和链接");
        return "媒体与格式";
    }

    /** Android's settings pattern for one choice of several: radio buttons in a dialog. */
    private void choose(String title, String[] labels, int current, java.util.function.IntConsumer picked) {
        new MaterialAlertDialogBuilder(activity).setTitle(title)
                .setSingleChoiceItems(labels, current, (dialog, which) -> {
                    dialog.dismiss();
                    picked.accept(which);
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static final String[] GROUPINGS = {"作者 + 作品", "仅作者", "仅作品"};

    private String archive(LinearLayout content) {
        LinearLayout privacy = group(content, "隐私");
        hiddenSwitch(privacy);

        LinearLayout place = group(content, "保存");
        folderValue = picker(value(place, "保存位置", directoryLabel(), this::chooseDirectory));

        // Everything that decides where a file goes and what it is called, then whether saved files follow.
        LinearLayout folders = group(content, "文件整理");
        MaterialSwitch split = toggle(folders, "分文件夹", "folder_split", grouping() >= 0);
        // The choices only exist while folders are on.
        var choices = new LinearLayout(activity);
        choices.setOrientation(LinearLayout.VERTICAL);
        folders.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        choices.addView(new View(activity), new LinearLayout.LayoutParams(0, 0));
        TextView[] by = new TextView[1];
        by[0] = picker(value(choices, "分类方式", GROUPINGS[Math.max(0, grouping())],
                () -> choose("分类方式", GROUPINGS, Math.max(0, grouping()), which -> {
                    prefs.edit().putBoolean("folder_author", which != 2).putBoolean("folder_work", which != 1).apply();
                    by[0].setText(GROUPINGS[which]);
                })));
        options(choices, "文件夹名称", WorkFiles.FOLDER_NAMING, 0, FOLDER_NAMES);
        choices.setVisibility(split.isChecked() ? View.VISIBLE : View.GONE);
        split.setOnCheckedChangeListener((view, on) -> {
            var edit = prefs.edit().putBoolean("folder_split", on);
            // Switching on with nothing chosen means both levels.
            if (on && !prefs.getBoolean("folder_author", true) && !prefs.getBoolean("folder_work", true)) {
                edit.putBoolean("folder_author", true).putBoolean("folder_work", true);
                by[0].setText(GROUPINGS[0]);
            }
            edit.apply();
            Ui.tick(view);
            android.transition.TransitionManager.beginDelayedTransition(content);
            choices.setVisibility(on ? View.VISIBLE : View.GONE);
        });

        LinearLayout names = folders;
        TextView[] name = new TextView[1];
        name[0] = picker(value(names, "命名规则", filenameLabel(), () -> filename(name[0])));
        describe(toggle(names, "精简文件名", "simple_names", true), "去掉表情和标点，只留文字与数字");

        describe(toggle(folders, "自动迁移", Migration.ENABLED, true), "修改保存位置、文件夹或文件名后，已下载的文件自动迁移");
        // Remembers the layout as it is before anything here is changed.
        Migration.pending(activity);

        LinearLayout download = group(content, "下载");
        toggle(download, "跳过已下载", "dedup", true);
        describe(toggle(download, "沿用发布时间", "publish_date", false), "文件日期记为作品发布那天");

        LinearLayout records = group(content, "记录");
        picker(value(records, "导入记录", "", () -> HistoryExport.pickImport(activity)));
        picker(value(records, "导出记录", "", () -> choose("导出下载记录", new String[]{"CSV 表格", "JSON 文件"}, -1,
                which -> HistoryExport.pick(activity, which == 0))));

        LinearLayout log = group(content, "日志");
        picker(value(log, "导出日志", "", () -> HistoryExport.chooseLog(activity)));
        return "保存与记录";
    }

    /** Index into {@link #GROUPINGS}, or -1 when files are not split into folders. */
    private int grouping() {
        boolean author = prefs.getBoolean("folder_author", true);
        boolean work = prefs.getBoolean("folder_work", true);
        if (!prefs.getBoolean("folder_split", true) || !author && !work) return -1;
        return author && work ? 0 : author ? 1 : 2;
    }

    private String about(LinearLayout content) {
        var icon = new ImageView(activity);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var iconParams = new LinearLayout.LayoutParams(dp(76), dp(76));
        iconParams.gravity = Gravity.CENTER_HORIZONTAL;
        iconParams.topMargin = dp(16);
        content.addView(icon, iconParams);
        content.addView(centered(activity.getString(R.string.queue_title), 18, R.color.on_surface, dp(12)));
        content.addView(centered("版本 " + Updates.current(activity), 13, R.color.on_surface_variant, dp(4)));
        var check = action("检查更新", R.color.accent_soft, R.color.on_accent_soft, () -> Updates.check(activity, true));
        var checkParams = new LinearLayout.LayoutParams(-2, dp(38));
        checkParams.gravity = Gravity.CENTER_HORIZONTAL;
        checkParams.topMargin = dp(14);
        content.addView(check, checkParams);

        LinearLayout project = group(content, null);
        ((LinearLayout.LayoutParams) project.getLayoutParams()).topMargin = dp(24);
        value(project, "源代码", "GitHub", () -> activity.openBrowser(Updates.SOURCE));
        value(project, "反馈问题", "", () -> activity.openBrowser(Updates.SOURCE + "/issues"));

        LinearLayout legal = group(content, null);
        ((LinearLayout.LayoutParams) legal.getLayoutParams()).topMargin = dp(12);
        value(legal, "作者", "MerceMay", () -> activity.openBrowser(Updates.AUTHOR));
        value(legal, "开源许可", "AGPL-3.0", () -> activity.openBrowser(Updates.SOURCE + "/blob/main/LICENSE"));
        content.addView(centered("仅供个人使用，请尊重创作者版权", 12, R.color.on_surface_variant, dp(16)));
        return "关于";
    }

    private TextView centered(String text, int size, int color, int top) {
        var view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(activity.getColor(color));
        view.setGravity(Gravity.CENTER);
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = top;
        view.setLayoutParams(params);
        return view;
    }

    private String network(LinearLayout content) {
        LinearLayout download = group(content, "下载");
        toggle(download, "仅通过 Wi-Fi 下载", "wifi_only", false);

        LinearLayout retry = group(content, "重试");
        numbers(retry, "失败后自动重试", "task_retries", 3, new int[]{0, 1, 2, 3, 4, 5}, " 次");
        numbers(retry, "连接重试", "request_retries", 5, new int[]{0, 1, 2, 3, 4, 5}, " 次");
        numbers(retry, "连接超时", "request_timeout", 20, new int[]{10, 20, 30, 45, 60}, " 秒");

        LinearLayout proxies = group(content, "代理");
        MaterialSwitch use = toggle(proxies, "使用代理", "proxy_on", DownloadNetwork.proxyEnabled(prefs));
        // The address and scope only exist while the proxy is on.
        var rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        proxies.addView(rows, new LinearLayout.LayoutParams(-1, -2));
        rows.addView(new View(activity), new LinearLayout.LayoutParams(0, 0));
        TextView[] proxy = new TextView[1];
        proxy[0] = picker(value(rows, "代理地址", proxyLabel(), () -> proxy(proxy[0])));
        String[] scopes = {"仅解析链接", "解析和下载"};
        TextView[] scope = new TextView[1];
        scope[0] = picker(value(rows, "代理范围", scopes[prefs.getBoolean("proxy_media", false) ? 1 : 0],
                () -> choose("代理范围", scopes, prefs.getBoolean("proxy_media", false) ? 1 : 0, which -> {
                    prefs.edit().putBoolean("proxy_media", which == 1).apply();
                    scope[0].setText(scopes[which]);
                })));
        rows.setVisibility(use.isChecked() ? View.VISIBLE : View.GONE);
        use.setOnCheckedChangeListener((view, on) -> {
            prefs.edit().putBoolean("proxy_on", on).apply();
            Ui.tick(view);
            android.transition.TransitionManager.beginDelayedTransition(content);
            rows.setVisibility(on ? View.VISIBLE : View.GONE);
        });
        return "网络与下载";
    }

    static final int COOKIE_FILE = 64;

    private String account(LinearLayout content) {
        profileCard(group(content, null));

        LinearLayout web = group(content, "网页登录");
        value(web, "打开登录页", "", () -> MediaScreens.login(activity));
        note(content, "可以用验证码、密码或扫码登录。如果抖音要求扫码，需要第二台设备配合；"
                + "只有一台手机时，改用下面的导入 Cookie。");

        LinearLayout cookies = group(content, "导入 Cookie");
        picker(value(cookies, "从文件导入", "", this::pickCookieFile));
        picker(value(cookies, "粘贴导入", "", this::importCookie));
        note(content, "在电脑浏览器登录 douyin.com 后，任选一种方式取出 Cookie：\n"
                + "• Cookie-Editor 扩展：Export → JSON\n"
                + "• Get cookies.txt LOCALLY 扩展：导出 cookies.txt\n"
                + "• F12 → 网络，任意 www.douyin.com 请求：复制请求标头里的 Cookie，或“复制为 cURL”\n"
                + "Cookie 等于登录凭证，不要发给别人。");
        if (MediaScreens.hasSession()) verifyAccount(false);
        return "抖音账号";
    }

    private void note(LinearLayout content, String text) {
        var note = new TextView(activity);
        note.setText(text);
        note.setTextSize(12);
        note.setLineSpacing(dp(3), 1);
        note.setTextColor(activity.getColor(R.color.on_surface_variant));
        note.setPadding(dp(16), dp(8), dp(16), 0);
        content.addView(note);
    }

    private void verifyAccount() {
        toast("正在校验账号");
        verifyAccount(true);
    }

    private void verifyAccount(boolean report) {
        AccountCheck.verify(activity, state -> {
            refresh();
            if (!report) return;
            toast(switch (state) {
                case NONE -> "还没有登录 Cookie";
                case VALID -> "Cookie 有效：" + prefs.getString("account_name", "");
                case EXPIRED -> "Cookie 已失效，请重新导出";
                case UNKNOWN -> "暂时无法校验，请检查网络后重试";
            });
        });
    }

    private void applyCookies(java.util.Map<String, String> cookies) {
        CookieImport.apply(cookies, () -> {
            AccountCheck.forget(activity);
            refresh();
            verifyAccount();
        });
    }

    private void pickCookieFile() {
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), COOKIE_FILE);
        } catch (android.content.ActivityNotFoundException exception) {
            toast("系统没有可用的文件选择器");
        }
    }

    void importCookieFile(android.net.Uri uri) {
        try (var input = activity.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new java.io.IOException();
            var cookies = CookieImport.parse(new String(input.readNBytes(1024 * 1024),
                    java.nio.charset.StandardCharsets.UTF_8));
            if (CookieImport.signedIn(cookies)) applyCookies(cookies);
            else toast("文件里没有找到登录后的 Cookie（缺少 sessionid）");
        } catch (java.io.IOException | SecurityException exception) {
            toast("无法读取这个文件");
        }
    }

    private final java.util.List<TextView> accountStates = new java.util.ArrayList<>();
    private final java.util.List<ImageView> accountAvatars = new java.util.ArrayList<>();

    private void showAvatar(ImageView view) {
        String url = prefs.getString("account_avatar", "");
        if (!MediaScreens.hasSession() || !url.startsWith("https://")) {
            // Signed out, or the new account has no picture: the previous one must not stay on screen.
            view.setTag(null);
            view.setImageResource(R.drawable.ic_person);
            view.setImageTintList(ColorStateList.valueOf(activity.getColor(R.color.on_surface_faint)));
            int inset = dp(view.getLayoutParams() != null && view.getLayoutParams().width > dp(60) ? 16 : 11);
            view.setPadding(inset, inset, inset, inset);
            return;
        }
        if (url.equals(view.getTag())) return;
        view.setTag(url);
        new Thread(() -> {
            try (var input = new java.net.URL(url).openStream()) {
                var bitmap = android.graphics.BitmapFactory.decodeStream(input);
                if (bitmap != null) activity.runOnUiThread(() -> {
                    if (!url.equals(view.getTag())) return;
                    view.setImageTintList(null);
                    view.setPadding(0, 0, 0, 0);
                    view.setClipToOutline(true);
                    view.setImageBitmap(bitmap);
                });
            } catch (java.io.IOException unavailable) {
                view.setTag(null);
            }
        }, "account-avatar").start();
    }
    private void accountCard(LinearLayout group, Runnable open) {
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(12), dp(14));
        var avatar = new ImageView(activity);
        avatar.setImageResource(R.drawable.ic_person);
        avatar.setBackgroundResource(R.drawable.bg_empty_icon);
        avatar.setPadding(dp(11), dp(11), dp(11), dp(11));
        avatar.setImageTintList(ColorStateList.valueOf(activity.getColor(R.color.on_surface_faint)));
        row.addView(avatar, new LinearLayout.LayoutParams(dp(48), dp(48)));
        var texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        var name = new TextView(activity);
        name.setText("抖音账号");
        name.setTextAppearance(R.style.Text_App_Body);
        texts.addView(name);
        var state = new TextView(activity);
        state.setTextSize(13);
        state.setTextColor(activity.getColor(R.color.on_surface_variant));
        texts.addView(state);
        accountStates.add(state);
        accountAvatars.add(avatar);
        var params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(14));
        row.addView(texts, params);
        var chevron = new ImageView(activity);
        chevron.setImageResource(R.drawable.ic_chevron_right);
        chevron.setImageTintList(ColorStateList.valueOf(activity.getColor(R.color.on_surface_faint)));
        row.addView(chevron, new LinearLayout.LayoutParams(dp(20), dp(20)));
        row.setBackgroundResource(selectable());
        row.setOnClickListener(view -> open.run());
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
        refresh();
    }

    /** The account page's card: who is signed in, with the actions that only exist while someone is. */
    private void profileCard(LinearLayout group) {
        group.setGravity(Gravity.CENTER_HORIZONTAL);
        group.setPadding(dp(16), dp(20), dp(16), dp(16));
        var avatar = new ImageView(activity);
        avatar.setImageResource(R.drawable.ic_person);
        avatar.setBackgroundResource(R.drawable.bg_empty_icon);
        avatar.setPadding(dp(16), dp(16), dp(16), dp(16));
        avatar.setImageTintList(ColorStateList.valueOf(activity.getColor(R.color.on_surface_faint)));
        group.addView(avatar, new LinearLayout.LayoutParams(dp(68), dp(68)));
        accountAvatars.add(avatar);

        profileName = new TextView(activity);
        profileName.setTextSize(17);
        profileName.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        profileName.setTextColor(activity.getColor(R.color.on_surface));
        profileName.setGravity(Gravity.CENTER);
        var nameParams = new LinearLayout.LayoutParams(-1, -2);
        nameParams.topMargin = dp(12);
        group.addView(profileName, nameParams);
        profileState = new TextView(activity);
        profileState.setTextSize(12);
        profileState.setGravity(Gravity.CENTER);
        var stateParams = new LinearLayout.LayoutParams(-1, -2);
        stateParams.topMargin = dp(4);
        group.addView(profileState, stateParams);

        profileActions = new LinearLayout(activity);
        var verify = action("校验账号", R.color.divider, R.color.on_surface, this::verifyAccount);
        profileActions.addView(verify, new LinearLayout.LayoutParams(0, dp(44), 1));
        var leave = action("退出登录", R.color.accent_soft, R.color.on_accent_soft, this::clearSession);
        var leaveParams = new LinearLayout.LayoutParams(0, dp(44), 1);
        leaveParams.setMarginStart(dp(10));
        profileActions.addView(leave, leaveParams);
        var actionParams = new LinearLayout.LayoutParams(-1, -2);
        actionParams.topMargin = dp(18);
        group.addView(profileActions, actionParams);
        refresh();
    }

    private View action(String label, int fill, int color, Runnable run) {
        var button = new com.google.android.material.button.MaterialButton(activity);
        button.setText(label);
        button.setTextSize(14);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setCornerRadius(dp(12));
        button.setBackgroundTintList(ColorStateList.valueOf(activity.getColor(fill)));
        button.setTextColor(activity.getColor(color));
        button.setOnClickListener(view -> run.run());
        return button;
    }

    private void refreshProfile() {
        if (profileName == null) return;
        boolean signedIn = MediaScreens.hasSession();
        AccountCheck.State state = signedIn ? AccountCheck.state(prefs) : AccountCheck.State.NONE;
        String name = prefs.getString("account_name", "");
        profileName.setText(!signedIn ? "未登录" : name.isEmpty() ? "抖音账号" : name);
        profileState.setText(!signedIn ? "用下面任一种方式登录" : switch (state) {
            case VALID -> "已登录";
            case EXPIRED -> "登录已失效，请重新登录或导入";
            default -> "还没校验成功";
        });
        profileState.setTextColor(activity.getColor(state == AccountCheck.State.VALID ? R.color.state_success
                : state == AccountCheck.State.EXPIRED ? R.color.state_danger : R.color.on_surface_variant));
        profileActions.setVisibility(signedIn ? View.VISIBLE : View.GONE);
    }

    private TextView profileName;
    private TextView profileState;
    private LinearLayout profileActions;

    static final int NOTIFY_REQUEST = 2;

    /** Android has to agree as well as the setting. */
    private boolean notificationsOn() {
        return prefs.getBoolean("notify_results", true)
                && activity.getSystemService(android.app.NotificationManager.class).areNotificationsEnabled();
    }

    private void setNotifications(boolean on) {
        prefs.edit().putBoolean("notify_results", on).apply();
        if (!on || notificationsOn()) return;
        var asked = activity.getSharedPreferences("notifications", android.content.Context.MODE_PRIVATE);
        // Android shows its dialog at most twice; after that only the system settings page can change it.
        if (android.os.Build.VERSION.SDK_INT >= 33 && (!asked.getBoolean("asked", false)
                || activity.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS))) {
            asked.edit().putBoolean("asked", true).apply();
            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_REQUEST);
        } else {
            activity.startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
        }
    }

    /** Called when the permission dialog closes, so the switch shows what Android decided. */
    void permissionChanged() {
        refresh();
    }

    /**
     * A switch showing a state Android owns. Tapping asks Android for the change; the switch moves only once the
     * state really changed.
     */
    private MaterialSwitch system(LinearLayout group, String title, boolean on, java.util.function.Consumer<Boolean> change) {
        LinearLayout row = row(group, title);
        var control = new MaterialSwitch(activity);
        control.setContentDescription(title);
        control.setChecked(on);
        control.setClickable(false);
        control.setFocusable(false);
        row.addView(control);
        row.setBackgroundResource(selectable());
        row.setOnClickListener(view -> {
            boolean wanted = !control.isChecked();
            Ui.tick(view);
            change.accept(wanted);
            refresh();
        });
        return control;
    }

    private void refresh() {
        if (folderValue != null) folderValue.setText(directoryLabel());
        if (hideSwitch != null) hideSwitch.setChecked(StorageTarget.hidden(activity));
        refreshProfile();
        for (TextView state : accountStates) state.setText(AccountCheck.summary(activity));
        for (ImageView avatar : accountAvatars) showAvatar(avatar);
        if (notifySwitch != null) notifySwitch.setChecked(notificationsOn());
    }

    // ----- Actions -------------------------------------------------------------------------

    private void importCookie() {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_cookie, null);
        android.widget.EditText input = content.findViewById(R.id.cookie_input);
        TextView error = content.findViewById(R.id.cookie_error);
        var dialog = new MaterialAlertDialogBuilder(activity).setTitle("粘贴导入 Cookie").setView(content)
                .setPositiveButton("导入", null).setNeutralButton("读取剪贴板", null)
                .setNegativeButton(android.R.string.cancel, null).show();
        // Set after showing so that neither button closes the dialog by itself.
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(view -> {
            var clipboard = activity.getSystemService(android.content.ClipboardManager.class);
            var clip = clipboard.getPrimaryClip();
            CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(activity);
            if (text == null || text.length() == 0) toast("剪贴板是空的");
            else input.setText(text);
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            var cookies = CookieImport.parse(input.getText().toString());
            if (!CookieImport.signedIn(cookies)) {
                error.setText("没有找到 sessionid，请复制登录后的 Cookie");
                error.setVisibility(View.VISIBLE);
                return;
            }
            applyCookies(cookies);
            dialog.dismiss();
        });
    }

    private void clearSession() {
        new MaterialAlertDialogBuilder(activity).setTitle("退出登录？")
                .setMessage("会清除手机上保存的 Cookie，之后需要重新登录或导入")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("退出登录", (dialog, which) -> {
                    var cookies = android.webkit.CookieManager.getInstance();
                    // Signing out also drops what the built-in sign-in page stored.
                    android.webkit.WebStorage.getInstance().deleteAllData();
                    var web = new android.webkit.WebView(activity);
                    web.clearCache(true);
                    web.destroy();
                    cookies.removeAllCookies(removed -> {
                        AccountCheck.forget(activity);
                        cookies.flush();
                        refresh();
                    });
                }).show();
    }

    private String modeLabel() {
        return activity.getString(QueuePreferences.defaultMode(activity).label);
    }

    private void chooseMode(TextView summary, Runnable after) {
        List<DownloadMode> choices = DownloadMode.CHOICES;
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = activity.getString(choices.get(i).label);
        choose("画质偏好", labels, choices.indexOf(QueuePreferences.defaultMode(activity)), which -> {
            prefs.edit().putString("download_mode", choices.get(which).key).apply();
            summary.setText(labels[which]);
            after.run();
        });
    }

    static final int FOLDER = 45;

    private void chooseDirectory() {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_folder, null);
        ((TextView) content.findViewById(R.id.folder_name)).setText(directoryLabel());
        ((TextView) content.findViewById(R.id.folder_path)).setText(StorageTarget.root(activity).getPath());
        new MaterialAlertDialogBuilder(activity).setTitle("保存位置").setView(content)
                .setPositiveButton("选择文件夹", (dialog, which) -> pickFolder())
                .setNeutralButton("恢复默认", (dialog, which) -> saveFolder(null))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void pickFolder() {
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        String path = StorageTarget.root(activity).getPath();
        String shared = android.os.Environment.getExternalStorageDirectory().getPath() + "/";
        if (path.startsWith(shared)) {
            intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                            "primary:" + path.substring(shared.length())));
        }
        try {
            activity.startActivityForResult(intent, FOLDER);
        } catch (android.content.ActivityNotFoundException exception) {
            toast("系统没有可用的文件选择器");
        }
    }

    /** Files are written by path, so the picked tree is turned into the folder it stands for. */
    void useFolder(android.net.Uri tree) {
        java.io.File folder = folderOf(tree);
        if (folder == null) {
            toast("请选择手机存储或存储卡里的文件夹");
            return;
        }
        saveFolder(folder.getPath());
        StorageAccess.offer(activity);
    }

    private static java.io.File folderOf(android.net.Uri tree) {
        String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
        if (id.startsWith("raw:")) return new java.io.File(id.substring(4));
        int split = id.indexOf(':');
        if (split < 0 || !"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        String volume = id.substring(0, split);
        java.io.File base = volume.equals("primary") ? android.os.Environment.getExternalStorageDirectory()
                : volume.equals("home") ? android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOCUMENTS)
                : new java.io.File("/storage/" + volume);
        String rest = id.substring(split + 1);
        return rest.isEmpty() ? base : new java.io.File(base, rest);
    }

    private void saveFolder(String path) {
        if (path == null) prefs.edit().remove("save_dir").apply();
        else prefs.edit().putString("save_dir", path).apply();
        refresh();
    }

    private String directoryLabel() {
        String path = StorageTarget.root(activity).getPath();
        String prefix = "/storage/emulated/0/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static final String[][] NAME_PARTS = {{"作者", "{author}"}, {"作者 ID", "{author_id}"},
            {"标题", "{title}"}, {"作品 ID", "{id}"}};

    private String template() {
        return WorkFiles.template(prefs);
    }

    /** The template in words, e.g. "作者_标题". */
    private static String describe(String template) {
        String text = template;
        for (String[] part : NAME_PARTS) text = text.replace(part[1], part[0]);
        return text;
    }

    private String filenameLabel() {
        return describe(template());
    }

    private void filename(TextView summary) {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_name, null);
        android.widget.EditText input = content.findViewById(R.id.name_input);
        input.setText(template());
        // Four equal tokens on one row; tapping one inserts it at the cursor, joined with "_".
        LinearLayout row = content.findViewById(R.id.name_tokens);
        for (String[] part : NAME_PARTS) {
            var token = new TextView(activity);
            token.setText(part[0]);
            token.setTextSize(13);
            token.setGravity(Gravity.CENTER);
            token.setMaxLines(1);
            token.setTextColor(activity.getColor(R.color.on_accent_soft));
            token.setBackgroundResource(R.drawable.bg_token);
            token.setOnClickListener(view -> {
                Ui.tick(view);
                int at = Math.max(0, input.getSelectionStart());
                String before = input.getText().subSequence(0, at).toString();
                input.getText().insert(at, (before.isEmpty() || before.endsWith("_") ? "" : "_") + part[1]);
            });
            var params = new LinearLayout.LayoutParams(0, dp(40), 1);
            if (row.getChildCount() > 0) params.setMarginStart(dp(8));
            row.addView(token, params);
        }
        TextView example = content.findViewById(R.id.name_example);
        Runnable preview = () -> {
            String pattern = input.getText().toString().trim();
            if (pattern.isEmpty()) pattern = WorkFiles.DEFAULT_TEMPLATE;
            example.setText("示例：" + pattern.replace("{author_id}", "100677441270").replace("{author}", "作者")
                    .replace("{title}", "作品标题").replace("{id}", "7708782230042104804") + ".mp4");
        };
        preview.run();
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable editable) { preview.run(); }
        });
        var dialog = new MaterialAlertDialogBuilder(activity).setTitle("命名规则").setView(content)
                .setPositiveButton("保存", (closed, which) -> {
                    String pattern = input.getText().toString().trim();
                    if (pattern.isEmpty() || pattern.equals(WorkFiles.DEFAULT_TEMPLATE)) {
                        prefs.edit().remove("file_template").apply();
                    } else prefs.edit().putString("file_template", pattern).apply();
                    summary.setText(filenameLabel());
                })
                .setNeutralButton("恢复默认", (closed, which) -> {
                    prefs.edit().remove("file_template").apply();
                    summary.setText(filenameLabel());
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private String proxyLabel() { return prefs.getString("network_proxy", "").isEmpty() ? "未填写" : "已设置"; }

    private void proxy(TextView summary) {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_proxy, null);
        android.widget.EditText address = content.findViewById(R.id.proxy_input);
        TextView error = content.findViewById(R.id.proxy_error);
        address.setText(prefs.getString("network_proxy", ""));
        var dialog = new MaterialAlertDialogBuilder(activity).setTitle("代理地址").setView(content)
                .setPositiveButton("保存", null).setNegativeButton(android.R.string.cancel, null).show();
        // Set after showing so that an invalid address keeps the dialog open.
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = address.getText().toString().trim();
            try {
                DownloadNetwork.parseProxy(value);
            } catch (IllegalArgumentException exception) {
                error.setText("请输入有效的代理地址和端口");
                error.setVisibility(View.VISIBLE);
                return;
            }
            prefs.edit().putString("network_proxy", value).apply();
            summary.setText(proxyLabel());
            dialog.dismiss();
        });
    }

    // ----- Rows ----------------------------------------------------------------------------

    private void options(LinearLayout group, String title, String key, int fallback, String[] labels) {
        TextView[] summary = new TextView[1];
        summary[0] = picker(value(group, title, labels[prefs.getInt(key, fallback)],
                () -> choose(title, labels, prefs.getInt(key, fallback), which -> {
                    prefs.edit().putInt(key, which).apply();
                    summary[0].setText(labels[which]);
                })));
    }

    private void numbers(LinearLayout group, String title, String key, int fallback, int[] values, String suffix) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] + suffix;
        TextView[] summary = new TextView[1];
        summary[0] = picker(value(group, title, prefs.getInt(key, fallback) + suffix, () -> {
            int current = -1;
            int stored = prefs.getInt(key, fallback);
            for (int i = 0; i < values.length; i++) if (values[i] == stored) current = i;
            choose(title, labels, current, which -> {
                prefs.edit().putInt(key, values[which]).apply();
                summary[0].setText(labels[which]);
            });
        }));
    }

    /** A row whose value is picked in a dialog: no arrow, since it does not lead to another page. */
    private TextView picker(TextView value) {
        var row = (LinearLayout) value.getParent();
        row.removeViewAt(row.getChildCount() - 1);
        return value;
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

    private MaterialSwitch toggle(LinearLayout group, String title, String key, boolean initial) {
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
        return control;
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
