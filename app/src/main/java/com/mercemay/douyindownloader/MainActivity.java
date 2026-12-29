package com.mercemay.douyindownloader;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.RelativeSizeSpan;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class MainActivity extends AppCompatActivity {
    private static final int ALL = 0;
    private static final int ACTIVE = 1;
    private static final int DONE = 2;
    private static final int FAILED = 3;
    private static final Object PROGRESS = new Object();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshQueue();
            handler.postDelayed(this, 1000);
        }
    };
    private final java.util.Deque<DownloadPage> pages = new java.util.ArrayDeque<>();
    private final TaskThumbnails thumbnails = new TaskThumbnails();
    private final TextView[] filterViews = new TextView[4];
    private final int[] shownCounts = {-1, -1, -1, -1};

    private QueueDb db;
    private FrameLayout screenHost;
    private ViewGroup topBar;
    private View titleBar;
    private View searchBar;
    private EditText searchInput;
    private EditText linkInput;
    private View linkClear;
    private TextView linkError;
    private RecyclerView taskList;
    private TaskAdapter adapter;
    private View emptyState;
    private TextView emptyTitle;
    private ImageView emptyIcon;
    private SettingsScreen settings;

    private int filter = ALL;
    private String query = "";
    private long handledClip;
    private long scrollToTask = -1;
    private List<QueueDb.Task> renderedTasks;
    private int renderedFilter = -1;
    private String renderedQuery = "";

    @Override public void onCreate(Bundle saved) {
        QueuePreferences.applyTheme(this);
        super.onCreate(saved);
        db = QueueDb.get(this);
        if (saved != null) {
            filter = saved.getInt("filter", ALL);
            handledClip = saved.getLong("handled_clip");
        }
        bindScreen();
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!pages.isEmpty()) closePage(pages.peekLast());
                else if (searchBar.getVisibility() == View.VISIBLE) closeSearch();
                else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                    setEnabled(true);
                }
            }
        });
        if (saved != null) {
            if (saved.getBoolean("search_open")) openSearch(saved.getString("search_query", ""), false);
            restorePages(saved);
        } else {
            showSharedLink(getIntent());
            Updates.checkDaily(this);
            AccountCheck.checkDaily(this);
            Welcome.offer(this);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra("show_queue", false)) clearPages();
        showSharedLink(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (!pages.isEmpty() && pages.peekLast().onReveal != null) pages.peekLast().onReveal.run();
        recheckFiles = true;
        Welcome.refresh(this);
        // Returning from a system screen can change what the settings switches show.
        if (!pages.isEmpty()) settings.permissionChanged();
        if (QueuePreferences.prefs(this).getBoolean("keep_awake", false)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(refresh);
        handler.post(refresh);
    }

    @Override protected void onPause() {
        if (!pages.isEmpty() && pages.peekLast().onPause != null) pages.peekLast().onPause.run();
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Android only lets the focused app look at the clipboard.
        if (hasFocus) readClipboard();
    }

    /**
     * A theme switch recreates the activity (the documented Android behaviour). Save which pages are open and
     * where each is scrolled, so the user comes back to the same place; the home screen's views keep their
     * own state (input text, list position) because they have ids.
     */
    @Override protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putInt("filter", filter);
        state.putLong("handled_clip", handledClip);
        state.putBoolean("search_open", searchBar.getVisibility() == View.VISIBLE);
        state.putString("search_query", searchInput.getText().toString());
        var keys = new ArrayList<String>();
        var scrolls = new ArrayList<Integer>();
        for (DownloadPage page : pages) {
            if (page.key == null) break;
            keys.add(page.key);
            scrolls.add(page.scrollY());
        }
        state.putStringArrayList("pages", keys);
        state.putIntegerArrayList("page_scrolls", scrolls);
        super.onSaveInstanceState(state);
    }

    private void restorePages(Bundle saved) {
        List<String> keys = saved.getStringArrayList("pages");
        List<Integer> scrolls = saved.getIntegerArrayList("page_scrolls");
        if (keys == null) return;
        for (int i = 0; i < keys.size(); i++) {
            DownloadPage page = settings.restore(keys.get(i));
            if (page == null) break;
            page.restoreScroll(scrolls == null || i >= scrolls.size() ? 0 : scrolls.get(i));
        }
    }

    @Override protected void onDestroy() {
        clearPages();
        super.onDestroy();
    }

    // ----- Screen --------------------------------------------------------------------------

    private void bindScreen() {
        screenHost = new FrameLayout(this);
        View home = LayoutInflater.from(this).inflate(R.layout.activity_main, screenHost, false);
        screenHost.addView(home);
        setContentView(screenHost);
        Ui.edgeToEdge(getWindow());
        settings = new SettingsScreen(this);
        // Carries on a move of saved files that was cut short.
        Migration.start(this);

        topBar = findViewById(R.id.top_bar);
        titleBar = findViewById(R.id.title_bar);
        searchBar = findViewById(R.id.search_bar);
        searchInput = findViewById(R.id.search_input);
        linkInput = findViewById(R.id.link_input);
        linkClear = findViewById(R.id.link_clear);
        linkError = findViewById(R.id.link_error);
        taskList = findViewById(R.id.task_list);
        emptyState = findViewById(R.id.empty_state);
        emptyTitle = findViewById(R.id.empty_title);
        emptyIcon = findViewById(R.id.empty_icon);
        Ui.applyInsets(home, taskList, false);
        // Cards scrolling out at the top are cut along their own corner radius, not a straight line. The outline
        // reaches below the list so only the top two corners are rounded.
        taskList.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                int radius = getResources().getDimensionPixelSize(R.dimen.radius_card);
                outline.setRoundRect(view.getPaddingLeft(), 0, view.getWidth() - view.getPaddingRight(),
                        view.getHeight() + radius, radius);
            }
        });
        taskList.setClipToOutline(true);

        findViewById(R.id.action_search).setOnClickListener(view -> openSearch("", true));
        findViewById(R.id.action_settings).setOnClickListener(view -> {
            closeSearch();
            settings.open();
        });
        findViewById(R.id.search_close).setOnClickListener(view -> closeSearch());
        searchInput.addTextChangedListener(watcher(text -> {
            query = text.trim().toLowerCase(Locale.ROOT);
            refreshQueue();
        }));
        searchInput.setOnEditorActionListener((view, action, event) -> {
            hideKeyboard();
            return true;
        });

        linkInput.addTextChangedListener(watcher(text -> {
            showLinkError(null);
            linkClear.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        }));
        linkInput.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            parseInput();
            return true;
        });
        linkClear.setOnClickListener(view -> setInput(""));
        findViewById(R.id.link_parse).setOnClickListener(view -> parseInput());
        findViewById(R.id.paste_clipboard).setOnClickListener(view -> {
            Ui.tick(view);
            pasteClipboard();
        });

        int[] ids = {R.id.filter_all, R.id.filter_active, R.id.filter_done, R.id.filter_failed};
        for (int i = 0; i < ids.length; i++) {
            final int index = i;
            filterViews[i] = findViewById(ids[i]);
            filterViews[i].setOnClickListener(view -> {
                if (filter == index) return;
                Ui.tick(view);
                filter = index;
                markFilters();
                refreshQueue();
            });
        }
        markFilters();

        taskList.setLayoutManager(new LinearLayoutManager(this));
        var animator = new DefaultItemAnimator();
        animator.setSupportsChangeAnimations(false);
        animator.setMoveDuration(400);
        getSupportFragmentManager().registerFragmentLifecycleCallbacks(
                new androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                    @Override public void onFragmentDetached(@NonNull androidx.fragment.app.FragmentManager manager,
                                                             @NonNull androidx.fragment.app.Fragment fragment) {
                        if (fragment instanceof DownloadSheet) taskList.post(() -> refreshQueue());
                    }
                }, false);
        taskList.setItemAnimator(animator);
        adapter = new TaskAdapter();
        taskList.setAdapter(adapter);
    }

    private interface TextChange { void changed(String text); }

    private static TextWatcher watcher(TextChange change) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable editable) { change.changed(editable.toString()); }
        };
    }

    private void openSearch(String text, boolean focus) {
        TransitionManager.beginDelayedTransition(topBar, new AutoTransition().setDuration(180));
        titleBar.setVisibility(View.GONE);
        searchBar.setVisibility(View.VISIBLE);
        searchInput.setText(text);
        if (focus) {
            searchInput.requestFocus();
            getSystemService(InputMethodManager.class).showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void closeSearch() {
        if (searchBar.getVisibility() != View.VISIBLE) return;
        TransitionManager.beginDelayedTransition(topBar, new AutoTransition().setDuration(180));
        searchInput.setText("");
        searchBar.setVisibility(View.GONE);
        titleBar.setVisibility(View.VISIBLE);
        hideKeyboard();
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(screenHost.getWindowToken(), 0);
        linkInput.clearFocus();
        searchInput.clearFocus();
    }

    private void markFilters() {
        for (int i = 0; i < filterViews.length; i++) filterViews[i].setSelected(i == filter);
    }

    // ----- Pages ---------------------------------------------------------------------------

    void pushPage(DownloadPage page, boolean animate) {
        hideKeyboard();
        if (!pages.isEmpty()) {
            DownloadPage previous = pages.peekLast();
            if (previous.onPause != null) previous.onPause.run();
        }
        pages.addLast(page);
        screenHost.addView(page.root, new FrameLayout.LayoutParams(-1, -1));
        Runnable hideBelow = () -> {
            for (int i = 0; i < screenHost.getChildCount() - 1; i++) screenHost.getChildAt(i).setVisibility(View.INVISIBLE);
        };
        if (animate) {
            page.root.setAlpha(0f);
            page.root.setTranslationX(Ui.dp(this, 24));
            page.root.animate().alpha(1f).translationX(0f).setDuration(180).withEndAction(hideBelow).start();
        } else {
            hideBelow.run();
        }
        page.root.requestFocus();
        if (page.onReveal != null) page.onReveal.run();
    }

    void closePage(DownloadPage page) {
        if (pages.peekLast() != page) return;
        pages.removeLast();
        int index = screenHost.indexOfChild(page.root);
        if (index > 0) screenHost.getChildAt(index - 1).setVisibility(View.VISIBLE);
        page.root.animate().cancel();
        screenHost.removeView(page.root);
        if (page.onClose != null) page.onClose.run();
        if (!pages.isEmpty()) {
            DownloadPage previous = pages.peekLast();
            if (previous.onReveal != null) previous.onReveal.run();
        } else {
            refreshQueue();
        }
    }

    private void clearPages() {
        while (!pages.isEmpty()) closePage(pages.peekLast());
    }

    // ----- Links ---------------------------------------------------------------------------

    private void showLinkError(String text) {
        if (text != null) TransitionManager.beginDelayedTransition((ViewGroup) linkError.getParent(),
                new AutoTransition().setDuration(160));
        linkError.setText(text);
        linkError.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void setInput(CharSequence value) {
        linkInput.setText(value);
        // One line: show the start of a long share text rather than its end.
        linkInput.setSelection(0);
    }

    private CharSequence clipboard() {
        var data = getSystemService(ClipboardManager.class).getPrimaryClip();
        return data == null || data.getItemCount() == 0 ? null : data.getItemAt(0).coerceToText(this);
    }

    /** Shows the paste hint from the clip description only, so Android does not flag a clipboard read. */
    /**
     * Reads the clipboard when the app comes to the front (Android only allows the focused app to read it).
     * A Douyin link that has not been handled yet opens the download card, or is queued right away when
     * 「读取剪贴板后直接下载」 is on. Each clipboard entry is handled once, keyed by its timestamp.
     */
    private void readClipboard() {
        if (!QueuePreferences.prefs(this).getBoolean(QueuePreferences.CLIPBOARD_READ, true)) return;
        ClipDescription description = getSystemService(ClipboardManager.class).getPrimaryClipDescription();
        if (description == null || !description.hasMimeType("text/*")) return;
        long stamp = description.getTimestamp();
        if (stamp == handledClip || stamp == QueuePreferences.prefs(this).getLong("handled_clip", 0)) return;
        if (getSupportFragmentManager().findFragmentByTag(DownloadSheet.TAG) != null) return;
        CharSequence contents = clipboard();
        rememberClip(stamp);
        List<String> links = DouyinSource.links(contents);
        if (links.isEmpty()) return;
        if (QueuePreferences.prefs(this).getBoolean(QueuePreferences.CLIPBOARD_DIRECT, true)) {
            enqueue(Enqueue.defaults(this, links), links.size());
            return;
        }
        clearPages();
        setInput(contents);
        openSheet(links);
    }

    private void rememberClip(long stamp) {
        handledClip = stamp;
        QueuePreferences.prefs(this).edit().putLong("handled_clip", stamp).apply();
    }

    void markClipHandled() {
        ClipDescription description = getSystemService(ClipboardManager.class).getPrimaryClipDescription();
        if (description != null) rememberClip(description.getTimestamp());
    }

    private void pasteClipboard() {
        CharSequence contents = clipboard();
        List<String> links = DouyinSource.links(contents);
        markClipHandled();
        if (links.isEmpty()) {
            showLinkError("剪贴板里没有抖音链接");
            return;
        }
        if (QueuePreferences.prefs(this).getBoolean(QueuePreferences.CLIPBOARD_DIRECT, true)) {
            enqueue(Enqueue.defaults(this, links), links.size());
            return;
        }
        setInput(contents);
        openSheet(links);
    }

    private void parseInput() {
        if (linkInput.getText().toString().isBlank()) {
            pasteClipboard();
            return;
        }
        List<String> links = DouyinSource.links(linkInput.getText());
        if (links.isEmpty()) {
            showLinkError("没有识别到抖音链接，请粘贴分享文本或作品链接");
            return;
        }
        openSheet(links);
    }

    private void openSheet(List<String> links) {
        showLinkError(null);
        hideKeyboard();
        DownloadSheet.show(this, links, QueuePreferences.defaultMode(this));
    }

    private void showSharedLink(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction())) return;
        CharSequence share = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        intent.removeExtra(Intent.EXTRA_TEXT);
        if (share == null || share.length() == 0) return;
        List<String> links = DouyinSource.links(share);
        clearPages();
        if (links.isEmpty()) {
            setInput(share);
            showLinkError("没有识别到抖音链接，请粘贴分享文本或作品链接");
        } else {
            setInput(share);
            openSheet(links);
        }
    }

    /** Called by the download sheet when the user taps 加入队列. */
    /** Returns the first new task, or -1 when nothing was added. */
    long enqueueFromSheet(List<String> links, String workId, DownloadMode mode, int extras, String selection,
                          boolean again) {
        var result = Enqueue.add(this, links, workId, mode, extras, selection, again);
        if (again && result.added()) {
            // Downloading a saved work again leaves the list where it is.
            setInput("");
            refreshQueue();
            startQueue();
        } else enqueue(result, links.size());
        return result.first();
    }

    /** Shows the result of an enqueue: the new task, or the record that was already there. */
    private void enqueue(Enqueue.Result result, int count) {
        setInput("");
        closeSearch();
        if (!result.added() && result.downloadedId() != -1) {
            filter = DONE;
            scrollToTask = result.downloadedId();
        } else {
            if (filter == DONE || filter == FAILED) filter = ACTIVE;
            scrollToTask = result.first();
        }
        markFilters();
        String skipped = result.skippedMessage();
        if (skipped != null) toast(skipped);
        else if (count > 0 && QueuePreferences.prefs(this).getBoolean(QueuePreferences.CLIPBOARD_DIRECT, true)) {
            toast("已加入队列");
        }
        refreshQueue();
        if (result.added()) startQueue();
    }

    private void startQueue() {
        if (!Enqueue.start(this)) {
            toast("系统暂时限制后台下载，队列已保留");
            return;
        }
        try {
            var prefs = getSharedPreferences("notifications", MODE_PRIVATE);
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED && QueuePreferences.prefs(this).getBoolean("notify_results", true)
                    && !prefs.getBoolean("asked", false)) {
                prefs.edit().putBoolean("asked", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        } catch (IllegalStateException | SecurityException exception) {
            toast("系统暂时限制后台下载，队列已保留");
        }
    }

    // ----- Queue ---------------------------------------------------------------------------

    private static int group(QueueDb.Task task) {
        if (task.pending()) return ACTIVE;
        return QueueDb.FINISHED.equals(task.state()) ? DONE : FAILED;
    }

    /** Files can be deleted elsewhere while the records stay the same, so returning to the app looks again. */
    private boolean recheckFiles;

    /** Records whose files are gone, and what they were computed from; checking touches every saved file. */
    private final java.util.Set<Long> missingIds = new java.util.HashSet<>();
    private int missingKey;

    private boolean updateMissing(List<QueueDb.Task> all, boolean recheck) {
        int key = 1;
        for (QueueDb.Task task : all) {
            if (QueueDb.FINISHED.equals(task.state())) key = 31 * key + Objects.hash(task.id(), task.files(), task.resultUri());
        }
        if (key == missingKey && !recheck) return false;
        missingKey = key;
        var now = new java.util.HashSet<Long>();
        for (QueueDb.Task task : all) if (SavedFiles.missing(this, task)) now.add(task.id());
        if (now.equals(missingIds)) return false;
        missingIds.clear();
        missingIds.addAll(now);
        return true;
    }

    /** The bar above the list: offers to download the missing files, then pauses or cancels that batch. */
    private void showMissing(List<QueueDb.Task> all) {
        var prefs = QueuePreferences.prefs(this);
        var batch = prefs.getStringSet("batch_ids", java.util.Set.of());
        List<QueueDb.Task> left = new ArrayList<>();
        for (QueueDb.Task task : all) if (task.pending() && batch.contains(Long.toString(task.id()))) left.add(task);
        if (left.isEmpty() && !batch.isEmpty()) prefs.edit().remove("batch_ids").apply();
        boolean running = !left.isEmpty();
        boolean paused = running && left.stream().noneMatch(QueueDb.Task::active);
        findViewById(R.id.missing_bar).setVisibility(running || !missingIds.isEmpty() ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.missing_text)).setText(running
                ? (paused ? "已暂停，剩余 " : "正在下载，剩余 ") + left.size() + " 条"
                : missingIds.size() + " 条记录的文件不在手机上");
        TextView main = findViewById(R.id.missing_download);
        main.setText(!running ? "全部下载" : paused ? "继续" : "暂停");
        main.setOnClickListener(view -> {
            Ui.confirm(view);
            if (!running) {
                var ids = new java.util.HashSet<String>();
                for (QueueDb.Task task : db.tasks()) {
                    if (missingIds.contains(task.id())
                            && db.requeue(task.id(), task.mode(), task.extras(), task.selection())) {
                        ids.add(Long.toString(task.id()));
                    }
                }
                prefs.edit().putStringSet("batch_ids", ids).apply();
                startQueue();
            } else if (paused) {
                for (QueueDb.Task task : left) db.retry(task.id());
                startQueue();
            } else for (QueueDb.Task task : left) if (task.active()) db.pause(task.id());
            refreshQueue();
        });
        View cancel = findViewById(R.id.missing_cancel);
        cancel.setVisibility(running ? View.VISIBLE : View.GONE);
        cancel.setOnClickListener(view -> {
            Ui.confirm(view);
            for (QueueDb.Task task : left) db.cancel(task.id());
            prefs.edit().remove("batch_ids").apply();
            refreshQueue();
        });
    }

    private void refreshQueue() {
        List<QueueDb.Task> all = db.tasks();
        // Behind the open card the rows keep their order, so a row that moves up does so where it can be seen.
        if (renderedTasks != null && getSupportFragmentManager().findFragmentByTag(DownloadSheet.TAG) != null) {
            var order = new java.util.HashMap<Long, Integer>();
            for (int i = 0; i < renderedTasks.size(); i++) order.put(renderedTasks.get(i).id(), i);
            all.sort(java.util.Comparator.comparingInt(task -> order.getOrDefault(task.id(), -1)));
        }
        if (filter == renderedFilter && query.equals(renderedQuery) && all.equals(renderedTasks) && scrollToTask == -1
                && !recheckFiles) return;
        boolean recheck = recheckFiles;
        recheckFiles = false;
        boolean missingChanged = updateMissing(all, recheck);
        showMissing(all);
        boolean switched = renderedFilter != filter;
        renderedFilter = filter;
        renderedQuery = query;
        renderedTasks = all;
        int[] counts = new int[4];
        List<QueueDb.Task> shown = new ArrayList<>();
        for (QueueDb.Task task : all) {
            int group = group(task);
            counts[ALL]++;
            counts[group]++;
            boolean again = filter == DONE && task.pending() && task.finishedAt() > 0;
            if ((filter == ALL || filter == group || again) && matches(task)) shown.add(task);
        }
        updateCounts(counts);
        boolean empty = shown.isEmpty();
        boolean searching = !query.isEmpty();
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        emptyIcon.setImageResource(searching ? R.drawable.ic_search : R.drawable.ic_inbox);
        emptyTitle.setText(searching ? "没有匹配的任务" : switch (filter) {
            case ACTIVE -> "没有进行中的任务";
            case DONE -> "还没有完成的下载";
            case FAILED -> "没有失败的任务";
            default -> "粘贴抖音链接，开始第一个下载";
        });
        long target = scrollToTask;
        scrollToTask = -1;
        if (missingChanged) adapter.notifyDataSetChanged();
        // At the top of the list, stay there so a row arriving from below slides into view.
        var top = !switched && !taskList.canScrollVertically(-1) && taskList.getLayoutManager() != null
                ? taskList.getLayoutManager().onSaveInstanceState() : null;
        adapter.submitList(shown, () -> {
            if (top != null && target == -1) taskList.getLayoutManager().onRestoreInstanceState(top);
            if (target != -1) {
                for (int i = 0; i < shown.size(); i++) {
                    if (shown.get(i).id() == target) {
                        taskList.smoothScrollToPosition(i);
                        return;
                    }
                }
            } else if (switched) taskList.scrollToPosition(0);
        });
    }

    private boolean matches(QueueDb.Task task) {
        if (query.isEmpty()) return true;
        return task.title().toLowerCase(Locale.ROOT).contains(query)
                || task.author().toLowerCase(Locale.ROOT).contains(query)
                || task.url().toLowerCase(Locale.ROOT).contains(query)
                || stateLabel(task).contains(query);
    }

    private void updateCounts(int[] counts) {
        String[] labels = {getString(R.string.filter_all), getString(R.string.filter_active),
                getString(R.string.filter_done), getString(R.string.filter_failed)};
        for (int i = 0; i < counts.length; i++) {
            if (shownCounts[i] == counts[i]) continue;
            shownCounts[i] = counts[i];
            if (counts[i] == 0) {
                filterViews[i].setText(labels[i]);
                continue;
            }
            var text = new SpannableString(labels[i] + "  " + counts[i]);
            text.setSpan(new RelativeSizeSpan(0.88f), labels[i].length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            filterViews[i].setText(text);
        }
    }

    static String stateLabel(QueueDb.Task task) {
        return switch (task.state()) {
            case QueueDb.PAUSED -> "已暂停";
            case QueueDb.RESOLVING -> "正在解析";
            case QueueDb.SAVING -> "下载中";
            case QueueDb.FINISHED -> "已完成";
            case QueueDb.FAILED -> "下载失败";
            case QueueDb.CANCELED -> "已取消";
            default -> "等待中";
        };
    }

    void pauseTask(View view, QueueDb.Task task) {
        Ui.confirm(view);
        db.pause(task.id());
        refreshQueue();
    }

    void retryTask(View view, QueueDb.Task task) {
        if (!db.retry(task.id())) {
            toast("这个链接已有一个进行中的任务");
            return;
        }
        if (view != null) Ui.confirm(view);
        refreshQueue();
        startQueue();
    }

    void cancelTask(QueueDb.Task task) {
        db.cancel(task.id());
        refreshQueue();
    }

    void deleteTask(QueueDb.Task task) {
        db.deleteRecord(task.id());
        refreshQueue();
    }

    void reloadQueue() {
        refreshQueue();
    }

    void bindCover(ImageView view, QueueDb.Task task) {
        thumbnails.bind(view, task, task.gallery() ? R.drawable.ic_images : R.drawable.ic_video);
    }

    void forgetThumbnail(String uri) {
        thumbnails.forget(uri);
    }

    void bindFile(ImageView view, String uri) {
        thumbnails.bindFile(view, uri);
    }

    /**
     * Opens a Douyin link in the Douyin app: a known work by its id, a short share link as it is. Falls back to the
     * browser when Douyin is not installed or does not take the link.
     */
    void openDouyin(String link, String workId) {
        String id = workId.isEmpty() ? DouyinSource.workId(link) : workId;
        Uri target = Uri.parse(id.isEmpty() ? link : "snssdk1128://aweme/detail/" + id);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, target).setPackage("com.ss.android.ugc.aweme"));
        } catch (ActivityNotFoundException exception) {
            openBrowser(link);
        }
    }

    /** Opens the author's profile in the Douyin app, the only place a numeric author id resolves. */
    void openAuthor(String authorId) {
        if (authorId.isEmpty()) {
            toast("这条记录没有作者 ID");
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1128://user/profile/" + authorId))
                    .setPackage("com.ss.android.ugc.aweme"));
        } catch (ActivityNotFoundException exception) {
            toast("需要安装抖音才能打开作者主页");
        }
    }

    /** Other web pages open in a browser; the built-in web view is only for signing in. */
    void openBrowser(String url) {
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        view.setSelector(new Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null))
                .addCategory(Intent.CATEGORY_BROWSABLE));
        try {
            startActivity(view);
        } catch (ActivityNotFoundException exception) {
            toast("手机上没有浏览器");
        }
    }

    /** Opens a saved file in another app (video player, gallery, text viewer); there is no player in this app. */
    void openSaved(String link) {
        Uri saved = Uri.parse(link);
        String path = "file".equals(saved.getScheme()) ? saved.getPath() : null;
        if (path != null && path.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(jpe?g|png|webp|gif|heic|avif)")
                && new java.io.File(path).isFile()) {
            openPicture(link, path);
            return;
        }
        openFile(link);
    }

    /**
     * A picture is opened through its media library entry: only then can a gallery play a motion photo. A folder the media library skips (one with ".nomedia") has no entry, and the file itself is opened.
     */
    private void openPicture(String link, String path) {
        android.media.MediaScannerConnection.scanFile(getApplicationContext(), new String[]{path}, null,
                (scanned, entry) -> runOnUiThread(() -> {
                    Uri image = imageEntry(path);
                    if (image == null) {
                        openFile(link);
                        return;
                    }
                    openWith(image, "image/*");
                }));
    }

    /** Android's own open-with dialog; no app is picked by this one. */
    private void openWith(Uri uri, String mime) {
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException exception) {
            toast("手机上没有能打开这个文件的应用");
        }
    }

    private Uri imageEntry(String path) {
        Uri images = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (var row = getContentResolver().query(images, new String[]{android.provider.MediaStore.MediaColumns._ID},
                android.provider.MediaStore.MediaColumns.DATA + " = ?", new String[]{path}, null)) {
            return row != null && row.moveToFirst()
                    ? android.content.ContentUris.withAppendedId(images, row.getLong(0)) : null;
        }
    }

    private void openFile(String link) {
        if (link.isEmpty()) {
            toast("找不到保存的文件");
            return;
        }
        Uri uri = Uri.parse(link);
        try {
            String mime;
            if ("file".equals(uri.getScheme())) {
                java.io.File file = new java.io.File(uri.getPath());
                if (!file.isFile()) throw new java.io.IOException();
                uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName() + ".files", file);
                String extension = android.webkit.MimeTypeMap.getFileExtensionFromUrl(file.getName().replace(' ', '_'));
                mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        extension.toLowerCase(java.util.Locale.ROOT));
            } else {
                try (var file = getContentResolver().openFileDescriptor(uri, "r")) {
                    if (file == null) throw new java.io.IOException();
                }
                mime = getContentResolver().getType(uri);
            }
            openWith(uri, mime);
        } catch (java.io.IOException | SecurityException exception) {
            toast("文件已被移除");
        }
    }

    void rememberCover(String url, android.graphics.Bitmap cover) {
        thumbnails.remember(url, cover);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        Welcome.refresh(this);
        if (request == SettingsScreen.NOTIFY_REQUEST) settings.permissionChanged();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == SettingsScreen.FOLDER) settings.useFolder(data.getData());
        else if (requestCode == SettingsScreen.COOKIE_FILE) settings.importCookieFile(data.getData());
        else HistoryExport.write(this, requestCode, data.getData());
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ----- List ----------------------------------------------------------------------------

    /** True when only the transfer fields changed, so the row can update its progress in place. */
    private static boolean onlyProgress(QueueDb.Task old, QueueDb.Task next) {
        return old.state().equals(next.state()) && old.title().equals(next.title())
                && old.author().equals(next.author()) && old.resultUri().equals(next.resultUri())
                && old.mode() == next.mode() && old.extras() == next.extras()
                && old.durationMs() == next.durationMs() && old.imageCount() == next.imageCount();
    }

    private final class TaskAdapter extends ListAdapter<QueueDb.Task, TaskRow> {
        TaskAdapter() {
            super(new DiffUtil.ItemCallback<>() {
                @Override public boolean areItemsTheSame(@NonNull QueueDb.Task old, @NonNull QueueDb.Task next) {
                    return old.id() == next.id();
                }
                @Override public boolean areContentsTheSame(@NonNull QueueDb.Task old, @NonNull QueueDb.Task next) {
                    return old.equals(next);
                }
                @Override public Object getChangePayload(@NonNull QueueDb.Task old, @NonNull QueueDb.Task next) {
                    return onlyProgress(old, next) ? PROGRESS : null;
                }
            });
            setHasStableIds(true);
        }

        @Override public long getItemId(int position) {
            return getItem(position).id();
        }

        @NonNull @Override public TaskRow onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new TaskRow(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_task, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull TaskRow row, int position) {
            row.bind(getItem(position));
        }

        @Override public void onBindViewHolder(@NonNull TaskRow row, int position, @NonNull List<Object> payloads) {
            if (payloads.contains(PROGRESS)) row.bindProgress(getItem(position));
            else row.bind(getItem(position));
        }
    }

    private final class TaskRow extends RecyclerView.ViewHolder {
        private final ImageView cover;
        private final TextView kind;
        private final TextView title;
        private final TextView author;
        private final TextView mode;
        private final TextView size;
        private final LinearProgressIndicator progress;
        private final TextView status;
        private final ImageButton primary;
        private QueueDb.Task task;
        /** The task whose capsules this row shows, or -1. */
        private long shownSaved = -1;

        TaskRow(View view) {
            super(view);
            cover = view.findViewById(R.id.task_cover);
            kind = view.findViewById(R.id.task_kind);
            title = view.findViewById(R.id.task_title);
            author = view.findViewById(R.id.task_author);
            mode = view.findViewById(R.id.task_mode);
            size = view.findViewById(R.id.task_size);
            progress = view.findViewById(R.id.task_progress);
            status = view.findViewById(R.id.task_status);
            primary = view.findViewById(R.id.task_primary);
            // Tapping a task shows its details; files are opened from there.
            view.setOnClickListener(v -> { if (task != null) DownloadSheet.showTask(MainActivity.this, task.id()); });
        }

        void bind(QueueDb.Task task) {
            this.task = task;
            boolean gallery = task.imageCount() > 0;
            boolean textOnly = (task.extras() & WorkFiles.TEXT_ONLY) != 0;
            String link = task.url();
            title.setText(task.title().isEmpty() ? "抖音作品 · " + link.substring(link.lastIndexOf('/') + 1) : task.title());
            thumbnails.bind(cover, task, gallery ? R.drawable.ic_images : R.drawable.ic_video);
            // The cover says what it is: a play icon for a video, stacked pictures and their number for a gallery.
            var mark = getDrawable(gallery ? R.drawable.ic_images : R.drawable.ic_play).mutate();
            mark.setTint(getColor(R.color.on_media));
            mark.setBounds(0, 0, Ui.dp(MainActivity.this, 10), Ui.dp(MainActivity.this, 10));
            kind.setCompoundDrawablesRelative(mark, null, null, null);
            String amount = gallery ? String.valueOf(task.imageCount())
                    : task.durationMs() > 0 ? Ui.duration(task.durationMs()) : "";
            kind.setCompoundDrawablePadding(amount.isEmpty() ? 0 : Ui.dp(MainActivity.this, 3));
            kind.setText(amount);
            kind.setVisibility(gallery || !textOnly ? View.VISIBLE : View.GONE);
            author.setText(task.author().isEmpty() ? "" : "@" + task.author());
            bindProgress(task);
        }

        void bindProgress(QueueDb.Task task) {
            this.task = task;
            String state = task.state();
            int muted = getColor(R.color.on_surface_variant);
            CharSequence text;
            int color = muted;
            boolean bar = false;
            boolean indeterminate = false;
            int barColor = getColor(R.color.accent);
            switch (state) {
                case QueueDb.SAVING -> {
                    bar = true;
                    int percent = Math.max(0, task.progress());
                    if (task.totalBytes() > 0 && task.doneBytes() > 0) {
                        text = Ui.transfer(task.doneBytes(), task.totalBytes())
                                + (task.speed() > 0 ? " · " + Ui.speed(task.speed()) : "");
                    } else if (task.progress() >= 0) {
                        String note = task.note();
                        text = percent + "%" + (note.isEmpty() ? "" : "  ·  " + note);
                    } else {
                        text = "下载中";
                        indeterminate = true;
                    }
                    if (!indeterminate) setProgress(percent);
                }
                case QueueDb.RESOLVING -> {
                    bar = true;
                    indeterminate = true;
                    barColor = getColor(R.color.state_info);
                    text = "正在解析";
                }
                case QueueDb.FINISHED -> {
                    boolean gone = missingIds.contains(task.id());
                    text = gone ? "文件缺失" : savedDate(task);
                    if (gone) color = getColor(R.color.state_danger);
                }
                case QueueDb.FAILED -> {
                    text = task.note().isEmpty() ? "下载失败" : task.note();
                    color = getColor(R.color.state_danger);
                }
                case QueueDb.PAUSED -> text = "已暂停";
                case QueueDb.CANCELED -> text = "已取消";
                default -> {
                    boolean waiting = !task.note().isEmpty();
                    text = waiting ? task.note() : "等待中";
                    if (waiting) color = getColor(R.color.state_warning);
                }
            }
            // A saved work being downloaded again looks the same until the new files are there.
            boolean again = task.pending() && task.active() && task.finishedAt() > 0
                    && !SavedFiles.of(task).isEmpty();
            if (again) {
                text = savedDate(task);
                color = muted;
                if (!bar) indeterminate = true;
                bar = true;
            }
            if (shownSaved == task.id()) Ui.fadeText(status, text);
            else status.setText(text);
            status.setTextColor(color);
            bindSaved(task, again);
            if (bar) {
                progress.setIndicatorColor(barColor);
                if (progress.isIndeterminate() != indeterminate) {
                    progress.setVisibility(View.INVISIBLE);
                    progress.setIndeterminate(indeterminate);
                }
                progress.setVisibility(View.VISIBLE);
                if (!indeterminate) progress.setContentDescription(getString(R.string.progress_percent, Math.max(0, task.progress())));
            } else {
                progress.setVisibility(View.GONE);
            }
            bindPrimary(task);
            if (again) primary.setVisibility(View.GONE);
        }

        /** The capsules of a saved work: what was saved and how big it is. Its date sits at the right. */
        private void bindSaved(QueueDb.Task task, boolean again) {
            boolean done = QueueDb.FINISHED.equals(task.state());
            status.setGravity(done || again ? android.view.Gravity.END : android.view.Gravity.START);
            if (again && shownSaved == task.id()) return;
            boolean shown = done || again;
            boolean same = shownSaved == task.id();
            shownSaved = shown ? task.id() : -1;
            mode.setVisibility(shown ? View.VISIBLE : View.GONE);
            long total = 0;
            if (shown) for (String link : SavedFiles.of(task)) total += SavedFiles.length(link);
            size.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
            if (total > 0) {
                if (same) Ui.fadeText(size, Ui.bytes(total));
                else size.setText(Ui.bytes(total));
            }
            if (shown) {
                if (same) Ui.fadeText(mode, savedKind(task));
                else mode.setText(savedKind(task));
            }
        }

        private String savedKind(QueueDb.Task task) {
            int extras = task.extras();
            if ((extras & WorkFiles.TEXT_ONLY) != 0) return "文案";
            if (task.imageCount() > 0) {
                return task.liveCount() == 0 ? task.videoCount() > 0 && task.stillCount() == 0 ? "视频" : "图片"
                        : (extras & WorkFiles.LIVE_MERGE) != 0 ? "实况图"
                        : (extras & WorkFiles.LIVE_VIDEO_ONLY) != 0 ? "仅视频"
                        : (extras & WorkFiles.LIVE_IMAGE_ONLY) != 0 ? "仅图片" : "图+视频";
            }
            // The note tells when a lower version than the chosen one had to be taken.
            String note = task.note();
            return note.contains("转码档") ? "转码档" : note.contains("超清版") ? "超清版"
                    : getString(task.mode().label);
        }

        /** Empty for a record saved before the time was stored (0, or 1 once downloaded again). */
        private String savedDate(QueueDb.Task task) {
            return task.finishedAt() <= 1 ? "" : new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                    .format(new java.util.Date(task.finishedAt()));
        }

        private void setProgress(int percent) {
            progress.setProgressCompat(percent, progress.getVisibility() == View.VISIBLE && !progress.isIndeterminate());
        }

        private void bindPrimary(QueueDb.Task task) {
            String state = task.state();
            boolean waiting = QueueDb.QUEUED.equals(state) && !task.note().isEmpty();
            int icon;
            String label;
            View.OnClickListener action;
            if (waiting) {
                icon = R.drawable.ic_play;
                label = "继续";
                action = v -> {
                    Ui.confirm(v);
                    startQueue();
                };
            } else if (task.active()) {
                icon = R.drawable.ic_pause;
                label = "暂停";
                action = v -> pauseTask(v, this.task);
            } else if (QueueDb.PAUSED.equals(state)) {
                icon = R.drawable.ic_play;
                label = "继续";
                action = v -> retryTask(v, this.task);
            } else if (QueueDb.FAILED.equals(state) || QueueDb.CANCELED.equals(state)) {
                icon = R.drawable.ic_retry;
                label = "重试";
                action = v -> retryTask(v, this.task);
            } else {
                primary.setVisibility(View.GONE);
                return;
            }
            boolean danger = QueueDb.FAILED.equals(state);
            primary.setImageResource(icon);
            primary.setImageTintList(ColorStateList.valueOf(getColor(danger ? R.color.state_danger : R.color.on_surface)));
            primary.setContentDescription(label);
            primary.setOnClickListener(action);
            primary.setVisibility(View.VISIBLE);
        }
    }
}
