package com.mercemay.douyindownloader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Details of one queue task: what it is and what was saved. Files are opened in other apps. */
public final class TaskSheet extends BottomSheetDialogFragment {
    static final String TAG = "task_sheet";
    private static final String ARG_ID = "id";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            bind();
            if (shown != null && shown.pending()) handler.postDelayed(this, 1000);
        }
    };
    private long id;
    private QueueDb.Task shown;

    static void show(MainActivity activity, long id) {
        var manager = activity.getSupportFragmentManager();
        if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
        var sheet = new TaskSheet();
        var args = new Bundle();
        args.putLong(ARG_ID, id);
        sheet.setArguments(args);
        sheet.show(manager, TAG);
    }

    @Override public void onCreate(@Nullable Bundle saved) {
        super.onCreate(saved);
        id = requireArguments().getLong(ARG_ID);
    }

    @Nullable @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle saved) {
        return inflater.inflate(R.layout.sheet_task, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle saved) {
        bind();
    }

    @Override public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog dialog) {
            dialog.getBehavior().setSkipCollapsed(true);
            dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        }
        handler.post(poll);
    }

    @Override public void onStop() {
        handler.removeCallbacks(poll);
        super.onStop();
    }

    private MainActivity host() { return (MainActivity) requireActivity(); }

    private void bind() {
        View root = getView();
        if (root == null) return;
        QueueDb.Task task = QueueDb.get(requireContext()).task(id);
        if (task == null) {
            dismissAllowingStateLoss();
            return;
        }
        if (task.equals(shown)) return;
        shown = task;
        String link = task.url();
        TextView title = root.findViewById(R.id.task_title);
        title.setText(task.title().isEmpty() ? "抖音作品 · " + link.substring(link.lastIndexOf('/') + 1) : task.title());
        TextView author = root.findViewById(R.id.task_author);
        author.setText(task.author().isEmpty() ? "" : "@" + task.author());
        author.setVisibility(task.author().isEmpty() ? View.GONE : View.VISIBLE);
        host().bindCover(root.findViewById(R.id.task_cover), task);

        boolean done = QueueDb.FINISHED.equals(task.state()) && !task.resultUri().isEmpty();
        ImageButton open = root.findViewById(R.id.task_open_big);
        open.setVisibility(done ? View.VISIBLE : View.GONE);
        open.setImageResource(task.gallery() || textOnly(task) ? R.drawable.ic_open : R.drawable.ic_play);
        open.setOnClickListener(v -> host().openSaved(task.resultUri()));

        ViewGroup facts = root.findViewById(R.id.task_facts);
        facts.removeAllViews();
        fact(facts, R.drawable.ic_clock, task.finishedAt() > 0
                ? new SimpleDateFormat("yyyy年MM月dd日 HH:mm", Locale.CHINA).format(new Date(task.finishedAt()))
                : MainActivity.stateLabel(task));
        fact(facts, task.gallery() ? R.drawable.ic_images : R.drawable.ic_video, content(task));
        if (!task.gallery() && !textOnly(task)) fact(facts, R.drawable.ic_hd, getString(task.mode().label));
        if (task.totalBytes() > 0) fact(facts, R.drawable.ic_storage, Ui.bytes(task.totalBytes()));

        TextView spec = root.findViewById(R.id.task_spec);
        String note = specOf(task);
        spec.setText(note);
        spec.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        spec.setTextColor(requireContext().getColor(QueueDb.FAILED.equals(task.state())
                ? R.color.state_danger : R.color.on_surface_variant));

        TextView url = root.findViewById(R.id.task_link);
        url.setText(link);
        Drawable chain = tinted(R.drawable.ic_link, R.color.accent, 20);
        url.setCompoundDrawablesRelative(chain, null, null, null);
        url.setOnClickListener(v -> MediaScreens.browse(host(), link, false));
        url.setOnLongClickListener(v -> {
            requireContext().getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("抖音链接", link));
            host().markClipHandled();
            Ui.confirm(v);
            if (Build.VERSION.SDK_INT <= 32) Toast.makeText(requireContext(), "链接已复制", Toast.LENGTH_SHORT).show();
            return true;
        });

        bindButtons(root, task, done);
        root.findViewById(R.id.task_again).setOnClickListener(v -> {
            dismiss();
            DownloadSheet.show(host(), List.of(link), task.mode());
        });
    }

    private void bindButtons(View root, QueueDb.Task task, boolean done) {
        MaterialButton secondary = root.findViewById(R.id.task_secondary);
        MaterialButton primary = root.findViewById(R.id.task_primary);
        String state = task.state();
        if (task.active()) {
            button(secondary, "取消", R.drawable.ic_close, v -> host().cancelTask(task));
            button(primary, "暂停", R.drawable.ic_pause, v -> host().pauseTask(v, task));
        } else if (QueueDb.PAUSED.equals(state)) {
            button(secondary, "取消", R.drawable.ic_close, v -> host().cancelTask(task));
            button(primary, "继续", R.drawable.ic_play, v -> host().retryTask(v, task));
        } else if (QueueDb.FAILED.equals(state) || QueueDb.CANCELED.equals(state)) {
            button(secondary, getString(R.string.remove_record), R.drawable.ic_delete, v -> remove(task));
            button(primary, "重试", R.drawable.ic_retry, v -> host().retryTask(v, task));
        } else {
            button(secondary, getString(R.string.remove_record), R.drawable.ic_delete, v -> remove(task));
            button(primary, getString(R.string.open_file), R.drawable.ic_open, v -> host().openSaved(task.resultUri()));
            primary.setEnabled(done);
        }
    }

    private void button(MaterialButton button, String text, int icon, View.OnClickListener action) {
        button.setText(text);
        button.setIconResource(icon);
        button.setEnabled(true);
        button.setOnClickListener(action);
    }

    private void remove(QueueDb.Task task) {
        new MaterialAlertDialogBuilder(requireContext()).setTitle("移除这条记录？")
                .setMessage("已保存到相册和文件夹的内容会保留。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.remove_record, (dialog, which) -> {
                    host().deleteTask(task);
                    dismiss();
                }).show();
    }

    /**
     * The technical part of the stored note. A finished note reads "已保存原画 · 1080×1920 · 60 fps …";
     * the summary before the first " · " is already shown in the facts, so only the rest is kept.
     */
    private static String specOf(QueueDb.Task task) {
        String note = task.note();
        if (!QueueDb.FINISHED.equals(task.state())) return note;
        int split = note.indexOf(" · ");
        String rest = split < 0 ? "" : note.substring(split + 3);
        return task.gallery() ? "" : rest;
    }

    private static boolean textOnly(QueueDb.Task task) {
        return (task.extras() & WorkFiles.TEXT_ONLY) != 0;
    }

    private static String content(QueueDb.Task task) {
        if (textOnly(task)) return "文案";
        if (task.gallery()) return DownloadSheet.composition(task.liveCount(), task.videoCount(), task.stillCount());
        return task.durationMs() > 0 ? "视频 · " + Ui.duration(task.durationMs()) : "视频";
    }

    private void fact(ViewGroup row, int icon, String text) {
        if (text == null || text.isEmpty()) return;
        var chip = new TextView(requireContext());
        chip.setText(text);
        chip.setTextSize(13);
        chip.setFontFeatureSettings("tnum");
        chip.setTextColor(requireContext().getColor(R.color.on_surface));
        chip.setBackgroundResource(R.drawable.bg_tag);
        chip.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(requireContext(), 12);
        chip.setPadding(pad, 0, pad + 2, 0);
        chip.setCompoundDrawablePadding(Ui.dp(requireContext(), 6));
        chip.setCompoundDrawablesRelative(tinted(icon, R.color.on_surface_variant, 16), null, null, null);
        var params = new ViewGroup.LayoutParams(-2, Ui.dp(requireContext(), 36));
        row.addView(chip, params);
    }

    private Drawable tinted(int icon, int color, int sizeDp) {
        Drawable drawable = requireContext().getDrawable(icon).mutate();
        int size = Ui.dp(requireContext(), sizeDp);
        drawable.setBounds(0, 0, size, size);
        drawable.setTintList(ColorStateList.valueOf(requireContext().getColor(color)));
        return drawable;
    }
}
