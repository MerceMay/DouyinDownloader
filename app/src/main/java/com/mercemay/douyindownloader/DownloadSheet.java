package com.mercemay.douyindownloader;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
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
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The single download card. Preview, quality, and saved contents are all set in this one sheet;
 * "加入队列" commits and closes it. No other page or dialog is opened on the way.
 */
public final class DownloadSheet extends BottomSheetDialogFragment {
    static final String TAG = "download_sheet";
    private static final ExecutorService IMAGES = Executors.newFixedThreadPool(3);
    private static final String ARG_LINKS = "links";
    private static final String ARG_MODE = "mode";

    private List<String> links;
    private DownloadMode quality;
    private boolean includeMedia = true;
    private boolean includeCover;
    private boolean includeCaption;
    private boolean markdown;
    private int liveChoice;
    private View liveRow;
    private boolean expanded;
    private boolean[] images;
    private boolean[] restoredImages;
    private int defaults;
    private DouyinSource.WorkInfo work;
    private Thread reader;
    private int generation;
    private ObjectAnimator pulse;

    private LinearLayout body;
    private TextView title;
    private TextView author;
    private TextView meta;
    private TextView notice;
    private QueueDb.Task existing;
    private ImageView cover;
    private ImageView coverIcon;
    private View skeleton;
    private View info;
    private View error;
    private TextView errorText;
    private View qualitySection;
    private final List<TextView> qualityChips = new ArrayList<>();
    private TextView summary;
    private ImageView chevron;
    private View panel;
    private Chip mediaChip;
    private Chip coverChip;
    private Chip captionChip;
    private View captionFormat;
    private View gallerySection;
    private TextView galleryCount;
    private TextView galleryAll;
    private LinearLayout galleryStrip;
    private boolean galleryLoaded;
    private MaterialButton enqueue;

    static void show(MainActivity activity, List<String> links, DownloadMode mode) {
        var manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved()) return;
        var previous = manager.findFragmentByTag(TAG);
        if (previous instanceof DownloadSheet sheet) sheet.dismissAllowingStateLoss();
        var sheet = new DownloadSheet();
        var args = new Bundle();
        args.putStringArrayList(ARG_LINKS, new ArrayList<>(links));
        args.putString(ARG_MODE, mode.visibleChoice().key);
        sheet.setArguments(args);
        sheet.show(manager, TAG);
    }

    @Override public void onCreate(@Nullable Bundle saved) {
        super.onCreate(saved);
        Bundle args = requireArguments();
        links = args.getStringArrayList(ARG_LINKS);
        if (links == null) links = List.of();
        defaults = QueuePreferences.defaultExtras(requireContext());
        quality = DownloadMode.read(args.getString(ARG_MODE, "")).visibleChoice();
        includeCover = (defaults & WorkFiles.COVER) != 0;
        includeCaption = (defaults & WorkFiles.TEXT) != 0;
        markdown = (defaults & WorkFiles.MARKDOWN) != 0;
        liveChoice = QueuePreferences.liveChoice(defaults);
        if (saved != null) {
            quality = DownloadMode.read(saved.getString("quality", quality.key)).visibleChoice();
            includeMedia = saved.getBoolean("media", includeMedia);
            includeCover = saved.getBoolean("cover", includeCover);
            includeCaption = saved.getBoolean("caption", includeCaption);
            markdown = saved.getBoolean("markdown", markdown);
            liveChoice = saved.getInt("live_choice", liveChoice);
            expanded = saved.getBoolean("expanded", false);
            restoredImages = saved.getBooleanArray("images");
        }
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("quality", quality.key);
        state.putBoolean("media", includeMedia);
        state.putBoolean("cover", includeCover);
        state.putBoolean("caption", includeCaption);
        state.putBoolean("markdown", markdown);
        state.putInt("live_choice", liveChoice);
        state.putBoolean("expanded", expanded);
        if (images != null) state.putBooleanArray("images", images);
    }

    @Nullable @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle saved) {
        return inflater.inflate(R.layout.sheet_download, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle saved) {
        body = view.findViewById(R.id.sheet_body);
        title = view.findViewById(R.id.preview_title);
        author = view.findViewById(R.id.preview_author);
        meta = view.findViewById(R.id.preview_meta);
        cover = view.findViewById(R.id.preview_cover);
        coverIcon = view.findViewById(R.id.preview_icon);
        skeleton = view.findViewById(R.id.preview_skeleton);
        info = view.findViewById(R.id.preview_info);
        error = view.findViewById(R.id.preview_error);
        errorText = view.findViewById(R.id.preview_error_text);
        qualitySection = view.findViewById(R.id.quality_section);
        summary = view.findViewById(R.id.contents_summary);
        chevron = view.findViewById(R.id.contents_chevron);
        panel = view.findViewById(R.id.contents_panel);
        mediaChip = view.findViewById(R.id.chip_media);
        coverChip = view.findViewById(R.id.chip_cover);
        captionChip = view.findViewById(R.id.chip_caption);
        captionFormat = view.findViewById(R.id.caption_format);
        liveRow = view.findViewById(R.id.live_save);
        gallerySection = view.findViewById(R.id.gallery_section);
        galleryCount = view.findViewById(R.id.gallery_count);
        galleryAll = view.findViewById(R.id.gallery_all);
        galleryStrip = view.findViewById(R.id.gallery_strip);
        enqueue = view.findViewById(R.id.enqueue);
        notice = view.findViewById(R.id.preview_notice);

        buildQualityRow(view.findViewById(R.id.quality_row));
        bindContents();
        view.findViewById(R.id.contents_toggle).setOnClickListener(v -> setExpanded(!expanded, true));
        view.findViewById(R.id.preview_retry).setOnClickListener(v -> startReading());
        enqueue.setOnClickListener(this::submit);
        setExpanded(expanded, false);

        if (links.size() == 1) startReading();
        else showBatch();
        checkExisting();
        updateSummary();
    }

    @Override public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog dialog) {
            BottomSheetBehavior<?> behavior = dialog.getBehavior();
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    @Override public void onDestroyView() {
        generation++;
        if (reader != null) reader.interrupt();
        reader = null;
        stopPulse();
        qualityChips.clear();
        super.onDestroyView();
    }

    // ----- Preview -------------------------------------------------------------------------

    private void startReading() {
        String url = links.get(0);
        int token = ++generation;
        skeleton.setVisibility(View.VISIBLE);
        info.setVisibility(View.GONE);
        error.setVisibility(View.GONE);
        startPulse();
        var context = requireContext().getApplicationContext();
        reader = new Thread(() -> {
            DownloadNetwork.ACTIVE.set(DownloadNetwork.read(context));
            try {
                var result = DouyinSource.inspect(url, () -> {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                });
                post(token, () -> showWork(result));
            } catch (IOException exception) {
                String message = exception.getMessage() == null ? "无法读取作品" : exception.getMessage();
                post(token, () -> showError(message));
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                DownloadNetwork.ACTIVE.remove();
            }
        }, "work-preview");
        reader.start();
    }

    private void post(int token, Runnable action) {
        View root = getView();
        if (root != null) root.post(() -> { if (token == generation && getView() != null) action.run(); });
    }

    private void showWork(DouyinSource.WorkInfo result) {
        work = result;
        images = new boolean[result.images().size()];
        Arrays.fill(images, true);
        if (restoredImages != null && restoredImages.length == images.length) images = restoredImages.clone();
        boolean gallery = images.length > 0;
        boolean hasMedia = result.video() != null || gallery;
        transition();
        stopPulse();
        skeleton.setVisibility(View.GONE);
        info.setVisibility(View.VISIBLE);
        title.setText(result.title().isEmpty() ? "抖音作品" : result.title());
        title.setOnClickListener(v -> {
            transition();
            title.setMaxLines(title.getMaxLines() == 2 ? 8 : 2);
        });
        title.setOnLongClickListener(v -> {
            copyCaption();
            return true;
        });
        author.setVisibility(result.author().isEmpty() ? View.GONE : View.VISIBLE);
        author.setText(result.author().isEmpty() ? "" : "@" + result.author());
        if (!result.authorId().isEmpty()) author.setOnLongClickListener(v -> {
            editAuthorNote();
            return true;
        });
        long duration = result.video() == null ? 0 : result.video().optLong("duration");
        meta.setText(gallery ? composition(result)
                : duration > 0 ? "视频 · " + Ui.duration(duration) : "视频");
        qualitySection.setVisibility(gallery ? View.GONE : View.VISIBLE);
        mediaChip.setText(result.live() ? R.string.save_live : gallery ? R.string.save_gallery : R.string.save_video);
        mediaChip.setEnabled(hasMedia);
        if (!hasMedia) includeMedia = false;
        coverChip.setEnabled(!result.cover().isEmpty());
        if (result.cover().isEmpty()) includeCover = false;
        bindContents();
        if (gallery) buildGallery();
        liveRow.setVisibility(result.live() ? View.VISIBLE : View.GONE);
        loadImage(cover, result.cover(), 720, true);
        checkExisting();
        updateSummary();
    }

    /** Looks up an earlier record of this work, so the card can say it was downloaded or is queued. */
    private void checkExisting() {
        existing = null;
        if (links.size() == 1) {
            String id = work != null ? work.id() : DouyinSource.workId(links.get(0));
            existing = QueueDb.get(requireContext()).find(links.get(0), id);
        }
        int text = 0;
        int color = R.color.on_surface_variant;
        int icon = 0;
        if (existing != null && existing.pending()) {
            text = R.string.notice_queued;
            color = R.color.state_info;
            icon = R.drawable.ic_queue;
        } else if (existing != null && QueueDb.FINISHED.equals(existing.state())) {
            text = R.string.notice_downloaded;
            color = R.color.state_success;
            icon = R.drawable.ic_check;
        }
        if ((text == 0) != (notice.getVisibility() != View.VISIBLE)) transition();
        notice.setVisibility(text == 0 ? View.GONE : View.VISIBLE);
        if (text != 0) {
            int tint = requireContext().getColor(color);
            notice.setText(text);
            notice.setTextColor(tint);
            var drawable = requireContext().getDrawable(icon).mutate();
            int size = Ui.dp(requireContext(), 14);
            drawable.setBounds(0, 0, size, size);
            drawable.setTint(tint);
            notice.setCompoundDrawablesRelative(drawable, null, null, null);
        }
        enqueue.setText(existing != null && existing.pending() ? R.string.notice_queued
                : existing != null && QueueDb.FINISHED.equals(existing.state()) ? R.string.download_again
                : R.string.add_to_queue);
    }

    private boolean alreadyQueued() {
        return existing != null && existing.pending();
    }

    private void showError(String message) {
        transition();
        stopPulse();
        skeleton.setVisibility(View.GONE);
        info.setVisibility(View.GONE);
        error.setVisibility(View.VISIBLE);
        errorText.setText(message);
    }

    private void showBatch() {
        skeleton.setVisibility(View.GONE);
        info.setVisibility(View.VISIBLE);
        coverIcon.setVisibility(View.VISIBLE);
        title.setText(links.size() + " 条作品");
        author.setVisibility(View.GONE);
        meta.setText("批量加入");
        mediaChip.setText("视频或图集");
    }

    private void startPulse() {
        stopPulse();
        View frame = (View) cover.getParent();
        pulse = ObjectAnimator.ofFloat(skeleton, View.ALPHA, 1f, 0.45f);
        pulse.setDuration(720);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.addUpdateListener(animation -> frame.setAlpha((float) animation.getAnimatedValue()));
        pulse.start();
    }

    private void stopPulse() {
        if (pulse != null) pulse.cancel();
        pulse = null;
        if (skeleton != null) skeleton.setAlpha(1f);
        if (cover != null) ((View) cover.getParent()).setAlpha(1f);
    }

    private void copyCaption() {
        if (work == null || work.title().isEmpty()) return;
        requireContext().getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("抖音文案", work.title()));
        Ui.confirm(title);
        if (Build.VERSION.SDK_INT <= 32) Toast.makeText(requireContext(), "文案已复制", Toast.LENGTH_SHORT).show();
    }

    /** Long-press on the author: the note replaces the nickname in archive folders and file names. */
    private void editAuthorNote() {
        var prefs = QueuePreferences.prefs(requireContext());
        String key = "author_" + work.authorId();
        var layout = new TextInputLayout(requireContext());
        layout.setHint("作者备注");
        layout.setPadding(Ui.dp(requireContext(), 20), Ui.dp(requireContext(), 8), Ui.dp(requireContext(), 20), 0);
        var input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        input.setText(prefs.getString(key, ""));
        layout.addView(input);
        new MaterialAlertDialogBuilder(requireContext()).setTitle(work.author()).setView(layout)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton("保存", (dialog, which) -> {
                    String note = input.getText() == null ? "" : input.getText().toString().strip();
                    if (note.isEmpty()) prefs.edit().remove(key).apply();
                    else prefs.edit().putString(key, note).apply();
                }).show();
    }

    // ----- Quality -------------------------------------------------------------------------

    private void buildQualityRow(LinearLayout row) {
        int gap = Ui.dp(requireContext(), 6);
        for (int i = 0; i < DownloadMode.CHOICES.size(); i++) {
            DownloadMode mode = DownloadMode.CHOICES.get(i);
            var chip = new TextView(requireContext(), null, 0, R.style.Widget_App_Quality);
            chip.setText(mode.label);
            chip.setFontFeatureSettings("tnum");
            var params = new LinearLayout.LayoutParams(0, Ui.dp(requireContext(), 44), 1);
            if (i > 0) params.setMarginStart(gap);
            row.addView(chip, params);
            chip.setOnClickListener(v -> {
                if (quality == mode) return;
                quality = mode;
                Ui.tick(v);
                markQuality();
            });
            qualityChips.add(chip);
        }
        markQuality();
    }

    private void markQuality() {
        for (int i = 0; i < qualityChips.size(); i++) {
            boolean selected = DownloadMode.CHOICES.get(i) == quality;
            TextView chip = qualityChips.get(i);
            chip.setSelected(selected);
            chip.setTypeface(Typeface.create("sans-serif-medium", selected ? Typeface.BOLD : Typeface.NORMAL));
        }
    }

    // ----- Saved contents ------------------------------------------------------------------

    private void bindContents() {
        mediaChip.setOnCheckedChangeListener(null);
        coverChip.setOnCheckedChangeListener(null);
        captionChip.setOnCheckedChangeListener(null);
        mediaChip.setChecked(includeMedia);
        coverChip.setChecked(includeCover);
        captionChip.setChecked(includeCaption);
        mediaChip.setOnCheckedChangeListener((chip, checked) -> {
            includeMedia = checked;
            Ui.tick(chip);
            contentsChanged();
        });
        coverChip.setOnCheckedChangeListener((chip, checked) -> {
            includeCover = checked;
            Ui.tick(chip);
            contentsChanged();
        });
        captionChip.setOnCheckedChangeListener((chip, checked) -> {
            includeCaption = checked;
            Ui.tick(chip);
            contentsChanged();
        });
        ChipGroup lives = requireView().findViewById(R.id.live_save_chips);
        int[] liveIds = {R.id.chip_live_both, R.id.chip_live_image, R.id.chip_live_video};
        lives.setOnCheckedStateChangeListener(null);
        lives.check(liveIds[liveChoice]);
        lives.setOnCheckedStateChangeListener((group, ids) -> {
            for (int i = 0; i < liveIds.length; i++) if (ids.contains(liveIds[i])) liveChoice = i;
            Ui.tick(group);
            updateSummary();
        });
        ChipGroup formats = requireView().findViewById(R.id.caption_format_chips);
        formats.setOnCheckedStateChangeListener(null);
        formats.check(markdown ? R.id.chip_markdown : R.id.chip_txt);
        formats.setOnCheckedStateChangeListener((group, ids) -> {
            markdown = ids.contains(R.id.chip_markdown);
            updateSummary();
        });
        captionFormat.setVisibility(includeCaption ? View.VISIBLE : View.GONE);
        gallerySection.setVisibility(includeMedia && galleryStrip.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void contentsChanged() {
        transition();
        captionFormat.setVisibility(includeCaption ? View.VISIBLE : View.GONE);
        gallerySection.setVisibility(includeMedia && galleryStrip.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        if (gallerySection.getVisibility() == View.VISIBLE) loadGallery();
        updateSummary();
    }

    private void setExpanded(boolean value, boolean animate) {
        expanded = value;
        if (animate) transition();
        panel.setVisibility(value ? View.VISIBLE : View.GONE);
        chevron.animate().rotation(value ? 180f : 0f).setDuration(animate ? 200 : 0).start();
        if (value && gallerySection.getVisibility() == View.VISIBLE) loadGallery();
    }

    private void buildGallery() {
        galleryStrip.removeAllViews();
        galleryLoaded = false;
        int size = Ui.dp(requireContext(), 68);
        int gap = Ui.dp(requireContext(), 8);
        for (int i = 0; i < images.length; i++) {
            final int index = i;
            var tile = new FrameLayout(requireContext());
            tile.setBackgroundResource(R.drawable.bg_thumb);
            tile.setClipToOutline(true);
            tile.setContentDescription("第 " + (i + 1) + " 张");
            var picture = new ImageView(requireContext());
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(picture, new FrameLayout.LayoutParams(-1, -1));
            var check = new ImageView(requireContext());
            int pad = Ui.dp(requireContext(), 3);
            check.setPadding(pad, pad, pad, pad);
            check.setImageTintList(android.content.res.ColorStateList.valueOf(requireContext().getColor(R.color.on_media)));
            var checkParams = new FrameLayout.LayoutParams(Ui.dp(requireContext(), 20), Ui.dp(requireContext(), 20),
                    Gravity.TOP | Gravity.END);
            checkParams.setMargins(pad * 2, pad * 2, pad * 2, pad * 2);
            tile.addView(check, checkParams);
            DouyinSource.Frame frame = work.frames().get(i);
            if (frame != DouyinSource.Frame.IMAGE) {
                // 实况 and video frames carry a video; mark them so the user knows what each frame saves.
                String label = frame == DouyinSource.Frame.LIVE ? "实况" : "视频";
                var badge = new TextView(requireContext());
                badge.setText(label);
                badge.setTextSize(9);
                badge.setTextColor(requireContext().getColor(R.color.on_media));
                badge.setBackgroundResource(R.drawable.bg_media_tag);
                badge.setPadding(pad + 1, 0, pad + 1, 0);
                badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                var badgeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
                badgeParams.setMargins(pad * 2, pad * 2, pad * 2, pad * 2);
                tile.addView(badge, badgeParams);
                tile.setContentDescription("第 " + (i + 1) + " 张，" + label);
            }
            markTile(tile, check, images[i]);
            tile.setOnClickListener(v -> {
                images[index] = !images[index];
                Ui.tick(v);
                markTile(tile, check, images[index]);
                updateSummary();
            });
            var params = new LinearLayout.LayoutParams(size, size);
            if (i > 0) params.setMarginStart(gap);
            galleryStrip.addView(tile, params);
        }
        galleryAll.setOnClickListener(v -> {
            boolean all = selectedImages() == images.length;
            Arrays.fill(images, !all);
            for (int i = 0; i < galleryStrip.getChildCount(); i++) {
                var tile = (FrameLayout) galleryStrip.getChildAt(i);
                markTile(tile, (ImageView) tile.getChildAt(1), images[i]);
            }
            Ui.tick(v);
            updateSummary();
        });
        gallerySection.setVisibility(includeMedia ? View.VISIBLE : View.GONE);
        if (expanded) loadGallery();
    }

    private void loadGallery() {
        if (galleryLoaded || work == null) return;
        galleryLoaded = true;
        for (int i = 0; i < galleryStrip.getChildCount(); i++) {
            var tile = (FrameLayout) galleryStrip.getChildAt(i);
            loadImage((ImageView) tile.getChildAt(0), work.images().get(i), 240, false);
        }
    }

    private static void markTile(FrameLayout tile, ImageView check, boolean selected) {
        check.setBackgroundResource(selected ? R.drawable.bg_check_on : R.drawable.bg_check_off);
        check.setImageResource(selected ? R.drawable.ic_check : 0);
        tile.getChildAt(0).setAlpha(selected ? 1f : 0.55f);
        tile.setSelected(selected);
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

    private String galleryWord() {
        return work != null && work.live() ? "实况" : "图集";
    }

    private int selectedImages() {
        int count = 0;
        if (images != null) for (boolean image : images) if (image) count++;
        return count;
    }

    private boolean selectableGallery() {
        return images != null && images.length > 0;
    }

    /** "1,3,4" for the picked frames (1-based), or "" when all are picked. */
    private String selection() {
        if (!selectableGallery() || selectedImages() == images.length) return "";
        var picked = new java.util.StringJoiner(",");
        for (int i = 0; i < images.length; i++) if (images[i]) picked.add(Integer.toString(i + 1));
        return picked.toString();
    }

    private void updateSummary() {
        if (summary == null) return;
        List<String> parts = new ArrayList<>();
        boolean gallery = images != null && images.length > 0;
        if (includeMedia) {
            if (work == null) parts.add(links.size() > 1 ? "作品" : "视频");
            else if (!gallery) parts.add("视频");
            else if (selectedImages() == images.length) parts.add(galleryWord());
            else if (selectedImages() > 0) parts.add(galleryWord() + " " + selectedImages() + "/" + images.length);
            if (gallery && work != null && work.live() && selectedImages() > 0) {
                parts.set(parts.size() - 1, parts.get(parts.size() - 1) + "（" + SettingsScreen.LIVE_SAVE[liveChoice] + "）");
            }
        }
        if (includeCover) parts.add("封面");
        if (includeCaption) parts.add("文案");
        boolean empty = parts.isEmpty();
        summary.setText(empty ? "未选择" : parts.size() == 1 ? "仅" + parts.get(0) : String.join(" + ", parts));
        summary.setTextColor(requireContext().getColor(empty ? R.color.state_warning : R.color.on_surface_variant));
        enqueue.setEnabled(!empty && !alreadyQueued());
        if (galleryCount != null && gallery) {
            galleryCount.setText("已选 " + selectedImages() + " / " + images.length + " 张");
            galleryAll.setText(selectedImages() == images.length ? "全不选" : "全选");
        }
    }

    // ----- Submit --------------------------------------------------------------------------

    private int flags() {
        int flags = includeMedia ? 0 : WorkFiles.TEXT_ONLY;
        if (includeMedia && selectableGallery()) {
            if (selectedImages() == 0) flags = WorkFiles.TEXT_ONLY;
            else if (selectedImages() < images.length) flags |= WorkFiles.SELECT_MEDIA;
        }
        flags |= QueuePreferences.liveFlags(liveChoice);
        if (includeCover) flags |= WorkFiles.COVER;
        if (includeCaption) flags |= WorkFiles.TEXT | (markdown ? WorkFiles.MARKDOWN : 0);
        return flags;
    }

    private void submit(View button) {
        int flags = flags();
        if ((flags & ~(WorkFiles.LIVE_IMAGE_ONLY | WorkFiles.LIVE_VIDEO_ONLY)) == WorkFiles.TEXT_ONLY) {
            updateSummary();
            return;
        }
        Ui.confirm(button);
        boolean again = existing != null && QueueDb.FINISHED.equals(existing.state());
        if (getActivity() instanceof MainActivity activity) {
            activity.enqueueFromSheet(links, work == null ? "" : work.id(), quality, flags, selection(), again);
        }
        dismiss();
    }

    // ----- Helpers -------------------------------------------------------------------------

    private void transition() {
        View sheet = getView();
        if (sheet == null) return;
        ViewGroup root = sheet.getParent() instanceof ViewGroup parent
                && parent.getParent() instanceof ViewGroup coordinator ? coordinator : body;
        TransitionManager.beginDelayedTransition(root, new AutoTransition().setDuration(220));
    }

    private void loadImage(ImageView target, List<URI> sources, int maxEdge, boolean remember) {
        var context = requireContext().getApplicationContext();
        String url = links.get(0);
        int token = generation;
        IMAGES.execute(() -> {
            DownloadNetwork.ACTIVE.set(DownloadNetwork.read(context));
            try {
                for (URI source : sources) {
                    if (token != generation) return;
                    try {
                        Bitmap bitmap = readImage(source, maxEdge);
                        if (bitmap == null) continue;
                        target.post(() -> {
                            if (token != generation) return;
                            target.setImageBitmap(bitmap);
                            target.setAlpha(0f);
                            target.animate().alpha(1f).setDuration(180).start();
                            if (remember && getActivity() instanceof MainActivity activity) activity.rememberCover(url, bitmap);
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
}
