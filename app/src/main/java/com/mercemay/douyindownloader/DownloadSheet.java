package com.mercemay.douyindownloader;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The one card of a work: choosing what to download, the download's progress, and the saved files. The same views
 * stay on screen through all of it; only their text and icons change, so the card never jumps or changes height.
 */
public final class DownloadSheet extends BottomSheetDialogFragment {
    static final String TAG = "download_sheet";
    private static final ExecutorService IMAGES = Executors.newFixedThreadPool(3);
    private static final String ARG_LINKS = "links";
    private static final String ARG_MODE = "mode";
    private static final String ARG_TASK = "task";
    private static final int[] LIVE_ORDER = {3, 0, 1, 2};
    private static final String[] LIVE_LABELS = {"图+视频", "仅图片", "仅视频", "实况图"};

    /** What was read for this card. It outlives a rotation, which rebuilds the views but not the work. */
    public static final class Read extends androidx.lifecycle.ViewModel {
        private DouyinSource.WorkInfo work;
        private Map<Integer, List<DouyinSource.Option>> options;
    }

    /** One preview: a frame or cover while choosing, a saved file afterwards. */
    private static final class Tile {
        LinearLayout column;
        FrameLayout cell;
        ImageView image;
        ImageView play;
        ImageView corner;
        TextView badge;
        TextView caption;
        String source = "";
        /** The size of the saved file shown, to tell when it was rewritten. */
        long length;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            render();
            QueueDb.Task task = task();
            if (task != null && task.pending()) handler.postDelayed(this, 300);
        }
    };
    private final List<Tile> tiles = new ArrayList<>();

    private List<String> links;
    /** The queue task this card follows, or -1 while choosing. */
    private long taskId = -1;
    /** The saved task whose options are being changed, or -1. */
    private long redoOf = -1;
    /** Picking saved files to delete; {@code marked} are the ones picked. */
    private boolean deleting;
    /** The work is being read for 改选项; the card stays as it is until that is done. */
    private boolean loadingOptions;
    private final java.util.LinkedHashSet<String> marked = new java.util.LinkedHashSet<>();
    private DownloadMode quality;
    private boolean includeCover;
    private boolean includeCaption;
    private boolean markdown;
    private int liveChoice;
    private boolean[] images;
    private boolean[] restoredImages;
    /** The settings were applied to the card, or it was restored with the user's own choices. */
    private boolean preset;
    private DouyinSource.WorkInfo work;
    private Map<Integer, List<DouyinSource.Option>> probed;
    private boolean probeComplete;
    private QueueDb.Task existing;
    private String readError;
    private Thread reader;
    private int generation;
    private ObjectAnimator pulse;

    private TextView heading, title, author, linkChip, info, qualityChip, coverChip, liveChip, captionChip,
            timeChip, sizeChip, status, all;
    private ImageView secondary, primary;
    private LinearLayout strip;
    private View scroll;
    private View under, details, deletePanel, trash, wrench, redo, deleteRecord, deleteAll;
    private TextView markedCount, markAll;

    static void show(MainActivity activity, List<String> links, DownloadMode mode) {
        var args = new Bundle();
        args.putStringArrayList(ARG_LINKS, new ArrayList<>(links));
        args.putString(ARG_MODE, mode.visibleChoice().key);
        open(activity, args);
    }

    /** The card of a task already in the queue. */
    static void showTask(MainActivity activity, long taskId) {
        QueueDb.Task task = QueueDb.get(activity).task(taskId);
        if (task == null) return;
        var args = new Bundle();
        args.putStringArrayList(ARG_LINKS, new ArrayList<>(List.of(task.link())));
        args.putString(ARG_MODE, task.mode().visibleChoice().key);
        args.putLong(ARG_TASK, taskId);
        open(activity, args);
    }

    private static void open(MainActivity activity, Bundle args) {
        var manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        if (manager.findFragmentByTag(TAG) instanceof DownloadSheet previous) previous.dismissAllowingStateLoss();
        var sheet = new DownloadSheet();
        sheet.setArguments(args);
        sheet.show(manager, TAG);
    }

    @Override public void onCreate(@Nullable Bundle saved) {
        super.onCreate(saved);
        Bundle args = requireArguments();
        links = args.getStringArrayList(ARG_LINKS);
        if (links == null) links = List.of();
        taskId = args.getLong(ARG_TASK, -1);
        int defaults = QueuePreferences.defaultExtras(requireContext());
        quality = DownloadMode.read(args.getString(ARG_MODE, "")).visibleChoice();
        includeCover = (defaults & WorkFiles.COVER) != 0;
        includeCaption = (defaults & WorkFiles.TEXT) != 0;
        markdown = (defaults & WorkFiles.MARKDOWN) != 0;
        liveChoice = QueuePreferences.liveChoice(defaults);
        if (saved != null) {
            taskId = saved.getLong(ARG_TASK, taskId);
            quality = DownloadMode.read(saved.getString("quality", quality.key)).visibleChoice();
            preset = true;
            redoOf = saved.getLong("redo_of", -1);
            deleting = saved.getBoolean("deleting");
            var kept = saved.getStringArrayList("marked");
            if (kept != null) marked.addAll(kept);
            includeCover = saved.getBoolean("cover", includeCover);
            includeCaption = saved.getBoolean("caption", includeCaption);
            markdown = saved.getBoolean("markdown", markdown);
            liveChoice = saved.getInt("live_choice", liveChoice);
            restoredImages = saved.getBooleanArray("images");
        }
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong(ARG_TASK, taskId);
        state.putLong("redo_of", redoOf);
        state.putBoolean("deleting", deleting);
        state.putStringArrayList("marked", new ArrayList<>(marked));
        state.putString("quality", quality.key);
        state.putBoolean("cover", includeCover);
        state.putBoolean("caption", includeCaption);
        state.putBoolean("markdown", markdown);
        state.putInt("live_choice", liveChoice);
        if (images != null) state.putBooleanArray("images", images);
    }

    @Nullable @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle saved) {
        return inflater.inflate(R.layout.sheet_download, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle saved) {
        heading = view.findViewById(R.id.card_heading);
        secondary = view.findViewById(R.id.card_secondary);
        primary = view.findViewById(R.id.card_primary);
        scroll = view.findViewById(R.id.card_scroll);
        strip = view.findViewById(R.id.card_strip);
        title = view.findViewById(R.id.card_title);
        author = view.findViewById(R.id.card_author);
        linkChip = view.findViewById(R.id.card_link);
        info = view.findViewById(R.id.card_info);
        qualityChip = view.findViewById(R.id.card_quality);
        coverChip = view.findViewById(R.id.card_cover);
        liveChip = view.findViewById(R.id.card_live);
        captionChip = view.findViewById(R.id.card_caption);
        timeChip = view.findViewById(R.id.card_time);
        sizeChip = view.findViewById(R.id.card_size);
        status = view.findViewById(R.id.card_status);
        all = view.findViewById(R.id.card_all);
        under = view.findViewById(R.id.card_under);
        details = view.findViewById(R.id.card_details);
        deletePanel = view.findViewById(R.id.card_delete);
        trash = view.findViewById(R.id.card_trash);
        wrench = view.findViewById(R.id.card_wrench);
        redo = view.findViewById(R.id.card_redo);
        deleteRecord = view.findViewById(R.id.card_delete_record);
        deleteAll = view.findViewById(R.id.card_delete_all);
        markedCount = view.findViewById(R.id.card_marked);
        markAll = view.findViewById(R.id.card_mark_all);
        bindChips();
        ensureTiles(1);
        render();
        if (taskId == -1) {
            if (links.size() == 1) startReading();
        } else handler.post(poll);
    }

    @Override public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog dialog) {
            dialog.getBehavior().setSkipCollapsed(true);
            dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    @Override public void onDestroyView() {
        generation++;
        handler.removeCallbacks(poll);
        if (reader != null) reader.interrupt();
        reader = null;
        stopPulse();
        Ui.stopLoading(heading);
        Ui.stopLoading(wrench);
        loadingOptions = false;
        tiles.clear();
        super.onDestroyView();
    }

    private MainActivity host() { return (MainActivity) requireActivity(); }

    private QueueDb.Task task() {
        return taskId == -1 || getContext() == null ? null : QueueDb.get(requireContext()).task(taskId);
    }

    // ----- Reading the work ----------------------------------------------------------------

    private Read kept() {
        return new androidx.lifecycle.ViewModelProvider(this).get(Read.class);
    }

    private void startReading() {
        String url = links.get(0);
        Read kept = kept();
        boolean probes = kept.work != null && (kept.work.images().isEmpty() && kept.work.video() != null
                || kept.work.clips().stream().anyMatch(java.util.Objects::nonNull));
        if (kept.work != null && (!probes || kept.options != null)) {
            probed = kept.options == null ? new LinkedHashMap<>() : kept.options;
            probeComplete = true;
            showWork(kept.work);
            return;
        }
        int token = ++generation;
        readError = null;
        probed = null;
        probeComplete = false;
        startPulse();
        render();
        var context = requireContext().getApplicationContext();
        reader = new Thread(() -> {
            DownloadNetwork.ACTIVE.set(DownloadNetwork.read(context));
            DouyinSource.Check running = () -> {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            };
            try {
                var result = DouyinSource.inspect(url, running);
                post(token, () -> {
                    kept().work = result;
                    showWork(result);
                });
                List<Integer> videos = videos(result);
                Map<Integer, List<DouyinSource.Option>> found = new LinkedHashMap<>();
                for (int clip : videos) {
                    found.put(clip, DouyinSource.options(result, clip, VideoInspection::remote, running));
                    var soFar = new LinkedHashMap<>(found);
                    boolean complete = found.size() == videos.size();
                    post(token, () -> {
                        if (complete) kept().options = soFar;
                        probed = soFar;
                        probeComplete = complete;
                        render();
                    });
                }
            } catch (IOException exception) {
                String message = exception.getMessage() == null ? "无法读取作品" : exception.getMessage();
                post(token, () -> {
                    readError = message;
                    stopPulse();
                    render();
                });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                DownloadNetwork.ACTIVE.remove();
            }
        }, "work-preview");
        reader.start();
    }

    /** The frames that have a video to probe; -1 for a plain video post. */
    private static List<Integer> videos(DouyinSource.WorkInfo work) {
        List<Integer> videos = new ArrayList<>();
        for (int i = 0; i < work.clips().size(); i++) if (work.clips().get(i) != null) videos.add(i);
        if (videos.isEmpty() && work.images().isEmpty() && work.video() != null) videos.add(-1);
        return videos;
    }

    /** Reads everything the options need first, then changes the card once; the wrench turns meanwhile. */
    private void changeOptions(QueueDb.Task task) {
        if (loadingOptions) return;
        Ui.tick(wrench);
        if (kept().work != null && kept().options != null) {
            chooseAgain(task);
            return;
        }
        loadingOptions = true;
        Ui.spin((ImageView) wrench, R.color.on_accent_soft);
        int token = ++generation;
        var context = requireContext().getApplicationContext();
        reader = new Thread(() -> {
            DownloadNetwork.ACTIVE.set(DownloadNetwork.read(context));
            DouyinSource.Check running = () -> {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            };
            try {
                var result = DouyinSource.inspect(task.link(), running);
                Map<Integer, List<DouyinSource.Option>> found = new LinkedHashMap<>();
                for (int clip : videos(result)) {
                    found.put(clip, DouyinSource.options(result, clip, VideoInspection::remote, running));
                }
                post(token, () -> {
                    kept().work = result;
                    kept().options = found;
                    stopOptions();
                    chooseAgain(task);
                });
            } catch (IOException exception) {
                post(token, () -> {
                    stopOptions();
                    Toast.makeText(requireContext(), exception.getMessage() == null ? "无法读取作品"
                            : exception.getMessage(), Toast.LENGTH_SHORT).show();
                });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                DownloadNetwork.ACTIVE.remove();
            }
        }, "work-options");
        reader.start();
    }

    private void cancelOptions() {
        if (!loadingOptions) return;
        generation++;
        if (reader != null) reader.interrupt();
        stopOptions();
    }

    private void stopOptions() {
        loadingOptions = false;
        Ui.stopLoading(wrench);
        ((ImageView) wrench).setImageResource(R.drawable.ic_wrench);
    }

    private void post(int token, Runnable action) {
        View root = getView();
        if (root != null) root.post(() -> { if (token == generation && getView() != null) action.run(); });
    }

    private void showWork(DouyinSource.WorkInfo result) {
        work = result;
        readError = null;
        stopPulse();
        images = new boolean[result.images().size()];
        Arrays.fill(images, true);
        if (restoredImages != null && restoredImages.length == images.length) images = restoredImages.clone();
        if (images.length > 0) {
            includeCover = false;
            if (!preset) applyContentSettings(result);
        }
        if (result.cover().isEmpty()) includeCover = false;
        preset = true;
        render();
    }

    /** A mixed post starts with the frames the settings ask for. */
    private void applyContentSettings(DouyinSource.WorkInfo result) {
        if (result.frames().stream().distinct().count() <= 1) return;
        int filter = QueuePreferences.mixedContent(requireContext());
        if (filter != 1 && filter != 2) return;
        for (int i = 0; i < images.length; i++) {
            images[i] = result.frames().get(i)
                    != (filter == 1 ? DouyinSource.Frame.VIDEO : DouyinSource.Frame.IMAGE);
        }
        liveChoice = filter;
    }

    // ----- Rendering -----------------------------------------------------------------------

    /** Brings every view in line with the current state. Views are never removed and re-added for a state change. */
    private void render() {
        if (getView() == null) return;
        QueueDb.Task task = task();
        if (taskId != -1 && task == null) {
            dismissAllowingStateLoss();
            return;
        }
        if (task == null) renderChoices();
        else renderTask(task);
    }

    private void renderChoices() {
        boolean batch = links.size() > 1;
        boolean loading = !batch && work == null && readError == null;
        boolean gallery = work != null && images != null && images.length > 0;
        existing = batch || links.isEmpty() ? null : QueueDb.get(requireContext())
                .find(links.get(0), work != null ? work.id() : DouyinSource.workId(links.get(0)));
        boolean queued = existing != null && existing.pending();
        boolean saved = existing != null && QueueDb.FINISHED.equals(existing.state());

        boolean changing = redoOf != -1;
        Ui.heading(heading, queued ? "队列中" : saved ? "已下载" : "未下载",
                queued ? R.drawable.ic_clock : saved ? R.drawable.ic_check : R.drawable.ic_not_downloaded,
                queued ? R.color.state_info : saved ? R.color.state_success : R.color.on_surface_variant);
        showDelete(false);
        trash.setVisibility(View.GONE);
        wrench.setVisibility(View.GONE);
        // Changing the options of a saved work: back to the card as it was, or download the picked ones again.
        secondary.setVisibility(changing ? View.VISIBLE : View.GONE);
        action(secondary, R.drawable.ic_back, "返回");
        secondary.setOnClickListener(v -> back());
        boolean nothing = gallery && selectedImages() == 0 && !includeCaption;
        action(primary, readError != null ? R.drawable.ic_retry : queued ? R.drawable.ic_clock
                : saved ? R.drawable.ic_redownload : R.drawable.ic_download,
                readError != null ? "重试" : queued ? "队列中" : saved ? "重新下载" : "开始下载");
        primary.setEnabled(readError != null || !queued && !nothing);
        primary.setOnClickListener(readError != null ? v -> startReading() : this::submit);
        primary.setAlpha(primary.isEnabled() ? 1f : 0.4f);
        boolean again = changing && readError == null && !queued;
        primary.setVisibility(again ? View.GONE : View.VISIBLE);
        redo.setVisibility(again ? View.VISIBLE : View.GONE);
        redo.setEnabled(!nothing && work != null);
        redo.setAlpha(redo.isEnabled() ? 1f : 0.4f);
        redo.setOnClickListener(this::submit);

        // The line under the thumbnails takes the captions' place; showing both would make the card taller.
        for (Tile tile : tiles) tile.caption.setVisibility(View.GONE);
        if (work != null) renderFrames(gallery);
        // While a saved work is read again, what the card already says about it stays.
        boolean keep = changing && loading;
        if (!keep) title.setText(batch ? links.size() + " 条作品" : readError != null ? "无法读取作品"
                : loading ? "正在读取…" : work.title().isEmpty() ? "抖音作品" : work.title());
        title.setOnLongClickListener(v -> {
            if (work != null) copy("抖音文案", work.title(), "文案已复制");
            return work != null;
        });
        if (work != null) {
            chips(work.author(), work.authorId(),
                    "https://www.douyin.com/" + (gallery ? "note/" : "video/") + work.id(), work.id(), "", gallery);
        } else if (!keep) chips("", "", "", "", batch ? "批量加入" : "", false);

        timeChip.setVisibility(View.GONE);
        sizeChip.setVisibility(View.GONE);
        renderPickers(gallery);

        status.setTextColor(requireContext().getColor(readError != null ? R.color.state_danger
                : R.color.on_surface_variant));
        under.setVisibility(View.VISIBLE);
        long length = work == null || work.video() == null ? 0 : work.video().optLong("duration");
        status.setText(readError != null ? readError : gallery
                ? "已选 " + selectedImages() + " / " + images.length
                : work == null ? "" : length > 0 ? "视频 · " + Ui.duration(length) : "视频");
        status.setOnClickListener(null);
        all.setVisibility(gallery ? View.VISIBLE : View.GONE);
        // With frames to pick, the count sits on the left and 全选 on the right.
        status.setGravity(gallery && readError == null ? Gravity.START : Gravity.CENTER);
        if (gallery) {
            all.setText(selectedImages() == images.length ? "全不选" : "全选");
            all.setOnClickListener(v -> {
                Arrays.fill(images, selectedImages() != images.length);
                Ui.tick(v);
                render();
            });
        }
    }

    /** The thumbnails while choosing: every frame of a post with its tick, or the cover of a video. */
    private void renderFrames(boolean gallery) {
        ensureTiles(gallery ? images.length : 1);
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            int index = i;
            tile.column.setVisibility(View.VISIBLE);
            load(tile, gallery ? work.images().get(i) : work.cover(), "work:" + work.id() + ":" + i, !gallery);
            DouyinSource.Frame frame = gallery ? work.frames().get(i) : null;
            tile.play.setVisibility(View.GONE);
            boolean marked = frame != null && frame != DouyinSource.Frame.IMAGE;
            tile.badge.setVisibility(marked ? View.VISIBLE : View.GONE);
            if (marked) tile.badge.setText(frame == DouyinSource.Frame.LIVE ? "实况" : "视频");
            tile.corner.setVisibility(gallery ? View.VISIBLE : View.GONE);
            tile.image.setAlpha(!gallery || images[i] ? 1f : 0.45f);
            if (!gallery) {
                tile.cell.setOnClickListener(null);
                tile.cell.setClickable(false);
                continue;
            }
            tile.corner.setBackgroundResource(images[i] ? R.drawable.bg_check_on : R.drawable.bg_check_off);
            tile.corner.setImageDrawable(images[i] ? tinted(R.drawable.ic_check, R.color.on_media, 16) : null);
            tile.corner.setClickable(false);
            tile.cell.setContentDescription("第 " + (i + 1) + " 张");
            tile.cell.setSelected(images[i]);
            tile.cell.setOnClickListener(v -> {
                images[index] = !images[index];
                Ui.tick(v);
                render();
            });
        }
    }

    private void renderPickers(boolean gallery) {
        boolean ready = probed != null && probeComplete && work != null;
        boolean video = work != null && !gallery;
        boolean live = false;
        for (int i = 0; gallery && i < images.length; i++) {
            DouyinSource.Frame frame = work.frames().get(i);
            live |= images[i] && frame == DouyinSource.Frame.LIVE;
            video |= images[i] && (frame == DouyinSource.Frame.VIDEO
                    || frame == DouyinSource.Frame.LIVE && liveChoice != 1);
        }
        List<DownloadMode> modes = modes();
        if (ready && !modes.contains(quality)) {
            DownloadMode near = modes.get(0);
            for (DownloadMode mode : modes) if (mode.target >= quality.target) near = mode;
            quality = near;
        }
        long bytes = ready ? size(quality) : 0;
        // Before the work is read the pill already holds its place.
        qualityChip.setVisibility(video || work == null ? View.VISIBLE : View.GONE);
        pill(qualityChip, bytes > 0 ? getString(quality.label) + " · " + Ui.bytes(bytes) : getString(quality.label),
                true, !ready ? null : () -> quality = modes.get((modes.indexOf(quality) + 1) % modes.size()));
        coverChip.setVisibility(work != null && !gallery && !work.cover().isEmpty() ? View.VISIBLE : View.GONE);
        pill(coverChip, includeCover ? "✓ 封面" : "+ 封面", includeCover, () -> includeCover = !includeCover);
        liveChip.setVisibility(live ? View.VISIBLE : View.GONE);
        pill(liveChip, LIVE_LABELS[liveChoice], true, () -> {
            for (int i = 0; i < LIVE_ORDER.length; i++) {
                if (LIVE_ORDER[i] != liveChoice) continue;
                liveChoice = LIVE_ORDER[(i + 1) % LIVE_ORDER.length];
                return;
            }
        });
        captionChip.setVisibility(View.VISIBLE);
        // Each tap moves on: off, TXT, MD.
        pill(captionChip, !includeCaption ? "+ 文案" : markdown ? "✓ 文案 MD" : "✓ 文案 TXT", includeCaption, () -> {
            if (!includeCaption) {
                includeCaption = true;
                markdown = false;
            } else if (!markdown) markdown = true;
            else includeCaption = false;
        });
    }

    private void renderTask(QueueDb.Task task) {
        String state = task.state();
        boolean done = QueueDb.FINISHED.equals(state) && !task.resultUri().isEmpty();
        // A saved work downloading again keeps showing what is saved until the new files are there.
        boolean again = task.pending() && task.finishedAt() > 0 && !SavedFiles.of(task).isEmpty();
        boolean failed = QueueDb.FAILED.equals(state) || QueueDb.CANCELED.equals(state);
        boolean paused = QueueDb.PAUSED.equals(state);
        if (task.active() && !QueueDb.QUEUED.equals(state)) {
            float fraction = task.totalBytes() > 0 && task.doneBytes() > 0
                    ? (float) task.doneBytes() / task.totalBytes()
                    : task.progress() > 0 ? task.progress() / 100f : -1;
            Ui.loadingHeading(heading, "下载中", R.drawable.ic_download, R.color.state_info, fraction);
        } else Ui.heading(heading, done ? "已下载" : QueueDb.FAILED.equals(state) ? "下载失败"
                        : QueueDb.CANCELED.equals(state) ? "已取消" : paused ? "已暂停"
                        : "队列中",
                done ? R.drawable.ic_check : failed ? R.drawable.ic_close : paused ? R.drawable.ic_pause
                        : R.drawable.ic_download,
                done ? R.color.state_success : failed ? R.color.state_danger : R.color.state_info);
        List<String> files = SavedFiles.of(task);
        if (done && SavedFiles.missing(requireContext(), task)) {
            Ui.heading(heading, "文件缺失", R.drawable.ic_error, R.color.state_danger);
        }
        if (deleting && !task.pending() && !files.isEmpty()) {
            renderDelete(task, files);
            return;
        }
        showDelete(false);
        secondary.setVisibility(done ? View.GONE : View.VISIBLE);
        action(secondary, task.pending() ? R.drawable.ic_close : R.drawable.ic_delete, task.pending() ? "取消" : "删除");
        secondary.setOnClickListener(v -> {
            if (task.pending()) {
                host().cancelTask(task);
                follow();
            } else if (files.isEmpty()) {
                host().deleteTask(task);
                dismiss();
            } else startDeleting(files);
        });
        primary.setVisibility(done ? View.GONE : View.VISIBLE);
        primary.setEnabled(true);
        action(primary, failed ? R.drawable.ic_retry : paused ? R.drawable.ic_play : R.drawable.ic_pause,
                failed ? "重试" : paused ? "继续" : "暂停");
        primary.setAlpha(1f);
        primary.setOnClickListener(v -> {
            if (task.active()) host().pauseTask(v, task);
            else host().retryTask(v, task);
            follow();
        });
        trash.setVisibility(done ? View.VISIBLE : View.GONE);
        wrench.setVisibility(done ? View.VISIBLE : View.GONE);
        redo.setVisibility(done ? View.VISIBLE : View.GONE);
        redo.setEnabled(true);
        redo.setAlpha(1f);
        trash.setOnClickListener(v -> {
            cancelOptions();
            // With no file left there is only the record to remove.
            if (files.isEmpty()) {
                host().deleteTask(task);
                dismiss();
            } else startDeleting(files);
        });
        wrench.setOnClickListener(v -> changeOptions(task));
        redo.setOnClickListener(v -> {
            cancelOptions();
            downloadAgain(v, task);
        });

        String link = task.link();
        // What was read for the choices stays on screen until the queue has its own copy.
        if (!task.title().isEmpty()) title.setText(task.title());
        else if (work == null) title.setText("抖音作品 · " + link.substring(link.lastIndexOf('/') + 1));
        title.setOnLongClickListener(v -> {
            copy("抖音文案", task.title(), "文案已复制");
            return true;
        });
        if (!task.author().isEmpty() || work == null) {
            // The thumbnails already show what a gallery is made of.
            String kind = (task.extras() & WorkFiles.TEXT_ONLY) != 0 ? "文案" : task.gallery() ? ""
                    : task.durationMs() > 0 ? "视频 · " + Ui.duration(task.durationMs()) : "视频";
            chips(task.author(), task.authorId(), link, task.workId(), kind, task.gallery());
        }

        qualityChip.setVisibility(View.GONE);
        coverChip.setVisibility(View.GONE);
        liveChip.setVisibility(View.GONE);
        captionChip.setVisibility(View.GONE);
        boolean kept = again && (timeChip.getVisibility() == View.VISIBLE || sizeChip.getVisibility() == View.VISIBLE);
        if (!kept) {
            boolean shown = done || again;
            long total = 0;
            if (shown) for (String file : files) total += SavedFiles.length(file);
            timeChip.setOnClickListener(null);
            sizeChip.setOnClickListener(null);
            timeChip.setClickable(false);
            sizeChip.setClickable(false);
            timeChip.setVisibility(shown && task.finishedAt() > 1 ? View.VISIBLE : View.GONE);
            Ui.fadeText(timeChip, new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(task.finishedAt())));
            sizeChip.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
            Ui.fadeText(sizeChip, "共 " + Ui.bytes(total));
        }

        all.setVisibility(View.GONE);
        under.setVisibility(done || again ? View.GONE : View.VISIBLE);
        status.setTextColor(requireContext().getColor(QueueDb.FAILED.equals(state)
                ? R.color.state_danger : R.color.on_surface_variant));
        // The quality alone says nothing while it downloads; progress and errors do.
        String note = task.note().equals(getString(task.mode().label)) ? "" : task.note();
        status.setText(note);
        status.setOnClickListener(failed ? v -> new MaterialAlertDialogBuilder(requireContext()).setTitle("失败原因")
                .setMessage(note).setPositiveButton(android.R.string.ok, null).show() : null);

        if (done || again) renderFiles(task, files);
        else renderPending(task);
    }

    /** While it downloads the same thumbnails stay as they are; only the heading icon shows the loading. */
    private void renderPending(QueueDb.Task task) {
        if (tiles.isEmpty()) ensureTiles(1);
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            boolean picked = images == null || images.length != tiles.size() || images[i];
            tile.column.setVisibility(picked ? View.VISIBLE : View.GONE);
            if (tile.image.getDrawable() == null) host().bindCover(tile.image, task);
            tile.image.setAlpha(1f);
            tile.corner.setVisibility(View.GONE);
            tile.play.setVisibility(View.GONE);
            tile.badge.setVisibility(View.GONE);
            tile.caption.setVisibility(View.GONE);
            tile.cell.setOnClickListener(null);
            tile.cell.setClickable(false);
        }
    }

    private void renderFiles(QueueDb.Task task, List<String> files) {
        ensureTiles(Math.max(1, files.size()));
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            tile.column.setVisibility(View.VISIBLE);
            tile.badge.setVisibility(View.GONE);
            tile.caption.setVisibility(View.VISIBLE);
            tile.image.setAlpha(1f);
            if (i >= files.size()) continue;
            String link = files.get(i);
            String name = String.valueOf(android.net.Uri.parse(link).getLastPathSegment());
            // While it downloads again the file may be half written; it is looked at once the download is done.
            long length = QueueDb.FINISHED.equals(task.state()) ? SavedFiles.length(link) : tile.length;
            boolean other = !tile.source.equals(link);
            boolean rewritten = !other && tile.length > 0 && length != tile.length;
            if (other || rewritten) {
                tile.source = link;
                tile.length = other ? SavedFiles.length(link) : length;
                if (rewritten) host().forgetThumbnail(link);
                host().bindFile(tile.image, link);
                tile.caption.setText("");
                SavedFiles.describe(requireContext(), task, files, i, tile.caption);
                if (rewritten) {
                    for (View changed : new View[]{tile.image, tile.caption}) {
                        changed.setAlpha(0f);
                        changed.animate().alpha(1f).setStartDelay(100).setDuration(350);
                    }
                }
            } else if (tile.caption.length() == 0) {
                SavedFiles.describe(requireContext(), task, files, i, tile.caption);
            }
            boolean video = SavedFiles.isVideo(name);
            tile.play.setVisibility(video || name.endsWith(".txt") || name.endsWith(".md") ? View.VISIBLE : View.GONE);
            tile.play.setImageDrawable(tinted(video ? R.drawable.ic_play : R.drawable.ic_open, R.color.on_media, 20));
            tile.corner.setVisibility(View.GONE);
            tile.cell.setContentDescription("打开第 " + (i + 1) + " 个文件");
            tile.cell.setOnClickListener(v -> host().openSaved(link));
        }
    }

    private static void action(ImageView button, int icon, String label) {
        button.setImageResource(icon);
        button.setContentDescription(label);
    }

    private void chips(String name, String authorId, String link, String workId, String kind, boolean gallery) {
        author.setVisibility(name.isEmpty() ? View.GONE : View.VISIBLE);
        author.setText(marked(R.drawable.ic_person, R.color.accent, name));
        author.setOnClickListener(v -> host().openAuthor(authorId));
        linkChip.setVisibility(link.isEmpty() ? View.GONE : View.VISIBLE);
        linkChip.setText(marked(R.drawable.ic_link, R.color.accent, "作品链接"));
        linkChip.setOnClickListener(v -> host().openDouyin(link, workId));
        linkChip.setOnLongClickListener(v -> {
            copy("抖音链接", link, "链接已复制");
            host().markClipHandled();
            return true;
        });
        info.setVisibility(kind.isEmpty() ? View.GONE : View.VISIBLE);
        info.setText(marked(gallery ? R.drawable.ic_images : R.drawable.ic_video, R.color.on_surface_variant, kind));
    }

    /** An icon before a chip's text, centered on the line of text; a compound drawable sits off the words. */
    private CharSequence marked(int icon, int color, String text) {
        var marked = new android.text.SpannableString("  " + text);
        marked.setSpan(new android.text.style.ImageSpan(tinted(icon, color, 11), android.text.style.ImageSpan.ALIGN_CENTER),
                0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return marked;
    }

    /** A chip of the second row: filled when on; {@code tap} changes the choice it stands for, or it is just text. */
    private void pill(TextView chip, String text, boolean on, Runnable tap) {
        chip.setText(text);
        chip.setTextColor(requireContext().getColor(on ? R.color.on_accent_soft : R.color.on_surface_variant));
        chip.setBackgroundTintList(on ? ColorStateList.valueOf(requireContext().getColor(R.color.accent_soft)) : null);
        chip.setOnClickListener(tap == null ? null : v -> {
            tap.run();
            Ui.tick(v);
            render();
        });
        chip.setClickable(tap != null);
    }

    private void bindChips() {
        for (TextView chip : new TextView[]{qualityChip, coverChip, liveChip, captionChip, timeChip, sizeChip}) {
            chip.setClickable(false);
        }
    }

    // ----- Tiles ---------------------------------------------------------------------------

    private int tileWidth() {
        return (getResources().getDisplayMetrics().widthPixels - Ui.dp(requireContext(), 40)) / 2;
    }

    /** Adds or drops tiles at the end; the ones that stay keep their picture. */
    private void ensureTiles(int count) {
        while (tiles.size() > count) strip.removeView(tiles.remove(tiles.size() - 1).column);
        while (tiles.size() < count) {
            var context = requireContext();
            var tile = new Tile();
            tile.column = new LinearLayout(context);
            tile.column.setOrientation(LinearLayout.VERTICAL);
            tile.cell = new FrameLayout(context);
            tile.cell.setBackgroundResource(R.drawable.bg_thumb);
            tile.cell.setClipToOutline(true);
            tile.image = new ImageView(context);
            tile.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.cell.addView(tile.image, new FrameLayout.LayoutParams(-1, -1));
            tile.play = new ImageView(context);
            tile.play.setScaleType(ImageView.ScaleType.CENTER);
            tile.play.setBackgroundResource(R.drawable.bg_play_overlay);
            tile.play.setVisibility(View.GONE);
            tile.cell.addView(tile.play,
                    new FrameLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40), Gravity.CENTER));
            tile.corner = new ImageView(context);
            tile.corner.setScaleType(ImageView.ScaleType.CENTER);
            tile.corner.setVisibility(View.GONE);
            var corner = new FrameLayout.LayoutParams(Ui.dp(context, 28), Ui.dp(context, 28), Gravity.TOP | Gravity.END);
            corner.setMargins(0, Ui.dp(context, 7), Ui.dp(context, 7), 0);
            tile.cell.addView(tile.corner, corner);
            tile.badge = new TextView(context);
            tile.badge.setTextSize(11);
            tile.badge.setTextColor(context.getColor(R.color.on_media));
            tile.badge.setBackgroundResource(R.drawable.bg_play_overlay);
            tile.badge.setPadding(Ui.dp(context, 8), Ui.dp(context, 2), Ui.dp(context, 8), Ui.dp(context, 2));
            tile.badge.setVisibility(View.GONE);
            var badge = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            badge.setMargins(Ui.dp(context, 7), 0, 0, Ui.dp(context, 7));
            tile.cell.addView(tile.badge, badge);
            tile.column.setGravity(Gravity.CENTER_HORIZONTAL);
            tile.column.addView(tile.cell, new LinearLayout.LayoutParams(tileWidth(), tileWidth() * 4 / 3));
            tile.caption = new TextView(context);
            tile.caption.setVisibility(View.GONE);
            tile.caption.setTextSize(11);
            tile.caption.setMaxLines(2);
            tile.caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tile.caption.setFontFeatureSettings("tnum");
            tile.caption.setGravity(Gravity.CENTER);
            tile.caption.setTextColor(context.getColor(R.color.on_surface_variant));
            tile.column.addView(tile.caption, new LinearLayout.LayoutParams(tileWidth(), Ui.dp(context, 34)));
            var params = new LinearLayout.LayoutParams(-2, -2);
            if (!tiles.isEmpty()) params.setMarginStart(Ui.dp(context, 8));
            strip.addView(tile.column, params);
            tiles.add(tile);
        }
        for (Tile tile : tiles) {
            var caption = tile.caption.getLayoutParams();
            caption.width = count == 1
                    ? getResources().getDisplayMetrics().widthPixels - Ui.dp(requireContext(), 40) : tileWidth();
            tile.caption.setLayoutParams(caption);
        }
        scroll.setVisibility(View.VISIBLE);
    }

    private void load(Tile tile, List<URI> sources, String source, boolean remember) {
        if (tile.source.equals(source)) return;
        tile.source = source;
        var context = requireContext().getApplicationContext();
        String url = links.get(0);
        ImageView target = tile.image;
        IMAGES.execute(() -> {
            DownloadNetwork.ACTIVE.set(DownloadNetwork.read(context));
            try {
                for (URI uri : sources) {
                    try {
                        Bitmap bitmap = readImage(uri, 480);
                        if (bitmap == null) continue;
                        target.post(() -> {
                            if (!tile.source.equals(source) || getActivity() == null) return;
                            target.clearColorFilter();
                            target.setPadding(0, 0, 0, 0);
                            target.setScaleType(ImageView.ScaleType.CENTER_CROP);
                            target.setImageBitmap(bitmap);
                            if (remember) host().rememberCover(url, bitmap);
                        });
                        return;
                    } catch (IOException ignored) {
                        // Try the next provided address.
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                DownloadNetwork.ACTIVE.remove();
            }
        });
    }

    private static Bitmap readImage(URI uri, int maxEdge) throws IOException, InterruptedException {
        var connection = DouyinSource.openImage(uri, () -> {});
        try (var input = connection.getInputStream()) {
            byte[] bytes = input.readNBytes(6_000_001);
            if (bytes.length > 6_000_000) return null;
            var options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(new ByteArrayInputStream(bytes), null, options);
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= maxEdge) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } finally {
            connection.disconnect();
        }
    }

    private void startPulse() {
        stopPulse();
        pulse = ObjectAnimator.ofFloat(strip, View.ALPHA, 1f, 0.45f);
        pulse.setDuration(720);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.start();
    }

    private void stopPulse() {
        if (pulse != null) pulse.cancel();
        pulse = null;
        if (strip != null) strip.setAlpha(1f);
    }

    // ----- Actions -------------------------------------------------------------------------

    private void submit(View button) {
        Ui.confirm(button);
        boolean again = existing != null && QueueDb.FINISHED.equals(existing.state());
        redoOf = -1;
        boolean gallery = images != null && images.length > 0;
        int flags = gallery && selectedImages() == 0 ? WorkFiles.TEXT_ONLY : 0;
        if (gallery && selectedImages() > 0 && selectedImages() < images.length) flags |= WorkFiles.SELECT_MEDIA;
        flags |= QueuePreferences.liveFlags(liveChoice);
        if (includeCover) flags |= WorkFiles.COVER;
        if (includeCaption) flags |= WorkFiles.TEXT | (markdown ? WorkFiles.MARKDOWN : 0);
        long task = host().enqueueFromSheet(links, work == null ? "" : work.id(), quality, flags, selection(), again);
        if (task == -1 || links.size() > 1) {
            dismiss();
            return;
        }
        taskId = task;
        follow();
    }

    private void follow() {
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    /** The same options as last time, started right away. */
    private void downloadAgain(View button, QueueDb.Task task) {
        Ui.confirm(button);
        if (host().enqueueFromSheet(List.of(task.link()), task.workId(), task.mode(), task.extras(),
                task.selection(), true) != -1) follow();
    }

    /** From a saved work back to choosing; the thumbnails stay until the work has been read again. */
    private void chooseAgain(QueueDb.Task task) {
        handler.removeCallbacks(poll);
        taskId = -1;
        redoOf = task.id();
        links = List.of(task.link());
        quality = task.mode().visibleChoice();
        preset = false;
        work = null;
        images = null;
        restoredImages = null;
        for (Tile tile : tiles) {
            tile.corner.setVisibility(View.GONE);
            tile.play.setVisibility(View.GONE);
            tile.caption.setText("");
            tile.cell.setOnClickListener(null);
        }
        startReading();
        render();
    }

    /** Leaves the options of a saved work unchanged. */
    private void back() {
        generation++;
        if (reader != null) reader.interrupt();
        reader = null;
        stopPulse();
        taskId = redoOf;
        redoOf = -1;
        work = null;
        images = null;
        readError = null;
        follow();
    }

    // ----- Deleting ------------------------------------------------------------------------

    private void startDeleting(List<String> files) {
        deleting = true;
        marked.clear();
        marked.addAll(files);
        render();
    }

    private void showDelete(boolean on) {
        details.setVisibility(on ? View.INVISIBLE : View.VISIBLE);
        deletePanel.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** The saved files with a tick each, and the two ways of removing the ticked ones in place of the details. */
    private void renderDelete(QueueDb.Task task, List<String> files) {
        marked.retainAll(files);
        Ui.heading(heading, "删除", R.drawable.ic_delete, R.color.state_danger);
        secondary.setVisibility(View.VISIBLE);
        action(secondary, R.drawable.ic_back, "返回");
        secondary.setOnClickListener(v -> {
            deleting = false;
            render();
        });
        for (View button : new View[]{primary, trash, wrench, redo}) button.setVisibility(View.GONE);
        under.setVisibility(View.GONE);
        renderFiles(task, files);
        for (int i = 0; i < files.size(); i++) {
            Tile tile = tiles.get(i);
            String link = files.get(i);
            boolean on = marked.contains(link);
            tile.play.setVisibility(View.GONE);
            tile.image.setAlpha(on ? 1f : 0.45f);
            tile.corner.setVisibility(View.VISIBLE);
            tile.corner.setBackgroundResource(on ? R.drawable.bg_check_on : R.drawable.bg_check_off);
            tile.corner.setImageDrawable(on ? tinted(R.drawable.ic_check, R.color.on_media, 16) : null);
            tile.corner.setClickable(false);
            tile.cell.setContentDescription("第 " + (i + 1) + " 个文件");
            tile.cell.setSelected(on);
            tile.cell.setOnClickListener(v -> {
                if (!marked.remove(link)) marked.add(link);
                Ui.tick(v);
                render();
            });
        }
        showDelete(true);
        markedCount.setText("已选 " + marked.size() + " / " + files.size());
        markAll.setText(marked.size() == files.size() ? "全不选" : "全选");
        markAll.setOnClickListener(v -> {
            if (marked.size() == files.size()) marked.clear();
            else marked.addAll(files);
            Ui.tick(v);
            render();
        });
        for (View button : new View[]{deleteRecord, deleteAll}) {
            button.setEnabled(!marked.isEmpty());
            button.setAlpha(marked.isEmpty() ? 0.4f : 1f);
        }
        deleteRecord.setOnClickListener(v -> remove(task, files, false));
        deleteAll.setOnClickListener(v -> remove(task, files, true));
    }

    /** Takes the ticked files out of the record, deleting them from the phone too when {@code fromPhone}. */
    private void remove(QueueDb.Task task, List<String> files, boolean fromPhone) {
        var left = new ArrayList<>(files);
        boolean failed = false;
        for (String link : marked) {
            if (fromPhone && !SavedFiles.delete(requireContext(), link)) failed = true;
            else left.remove(link);
        }
        if (failed) Toast.makeText(requireContext(), "有文件删除失败", Toast.LENGTH_SHORT).show();
        deleting = false;
        marked.clear();
        if (left.isEmpty()) {
            host().deleteTask(task);
            dismiss();
            return;
        }
        String main = left.contains(task.resultUri()) ? task.resultUri() : left.get(0);
        QueueDb.get(requireContext()).setSaved(task.id(), main, left);
        host().reloadQueue();
        render();
    }

    // ----- Helpers -------------------------------------------------------------------------

    private void copy(String label, String text, String message) {
        requireContext().getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label, text));
        Ui.confirm(title);
        if (Build.VERSION.SDK_INT <= 32) Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show();
    }

    private Drawable tinted(int icon, int color, int sizeDp) {
        Drawable drawable = requireContext().getDrawable(icon).mutate();
        int size = Ui.dp(requireContext(), sizeDp);
        drawable.setBounds(0, 0, size, size);
        drawable.setTintList(ColorStateList.valueOf(requireContext().getColor(color)));
        return drawable;
    }

    /** The modes to offer: those the videos have, or the fixed list when nothing could be probed. */
    private List<DownloadMode> modes() {
        var modes = new ArrayList<DownloadMode>();
        if (probed != null) {
            for (DownloadMode mode : DownloadMode.CHOICES) {
                if (probed.values().stream().anyMatch(list -> list.stream().anyMatch(o -> o.mode() == mode))) {
                    modes.add(mode);
                }
            }
        }
        if (modes.isEmpty()) modes.addAll(DownloadMode.CHOICES);
        return modes;
    }

    /** The bytes of the videos that will be saved in this mode, or 0 while that is not known. */
    private long size(DownloadMode mode) {
        if (probed == null || !probeComplete || probed.isEmpty()) return 0;
        long total = 0;
        for (var entry : probed.entrySet()) {
            int frame = entry.getKey();
            if (frame >= 0 && (images == null || frame >= images.length || !images[frame]
                    || work.frames().get(frame) == DouyinSource.Frame.LIVE && liveChoice == 1)) continue;
            // A video without this quality gets the closest one it has, which is what the download does.
            var option = entry.getValue().stream().filter(o -> o.mode() == mode).findFirst()
                    .orElse(entry.getValue().isEmpty() ? null : entry.getValue().get(0));
            if (option == null || option.size() <= 0) return 0;
            total += option.size();
        }
        return total;
    }

    /** e.g. "实况 4 · 图片 1": what a gallery post is made of. */
    static String composition(DouyinSource.WorkInfo work) {
        return composition(work.count(DouyinSource.Frame.LIVE), work.count(DouyinSource.Frame.VIDEO),
                work.count(DouyinSource.Frame.IMAGE));
    }

    static String composition(int live, int video, int image) {
        var parts = new ArrayList<String>();
        if (live > 0) parts.add("实况 " + live);
        if (video > 0) parts.add("视频 " + video);
        if (image > 0) parts.add("图片 " + image);
        return String.join(" · ", parts);
    }

    private int selectedImages() {
        int count = 0;
        if (images != null) for (boolean image : images) if (image) count++;
        return count;
    }

    /** "1,3,4" for the picked frames (1-based), or "" when all are picked. */
    private String selection() {
        if (images == null || images.length == 0 || selectedImages() == images.length) return "";
        var picked = new java.util.StringJoiner(",");
        for (int i = 0; i < images.length; i++) if (images[i]) picked.add(Integer.toString(i + 1));
        return picked.toString();
    }
}
