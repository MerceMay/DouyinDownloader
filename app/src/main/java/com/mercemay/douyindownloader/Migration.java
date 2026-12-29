package com.mercemay.douyindownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Moves saved files to where the current settings would put them, after the save folder, the folder layout or the
 * file naming changed. Only files the records point at are touched. What has been applied is remembered, so an
 * interrupted move carries on next time and running it again changes nothing.
 */
final class Migration {
    static final String ENABLED = "migrate_files";
    private static final String APPLIED_FOLDERS = "applied_folders";
    private static final String APPLIED_NAMES = "applied_names";
    private static final String APPLIED_ROOT = "applied_root";

    interface Progress {
        void at(int done, int total) throws InterruptedException;
    }

    record Result(int moved, int failed) {}

    private Migration() {}

    private static String folders(Context context) {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        return StorageTarget.root(context).getPath() + "|" + prefs.getBoolean("folder_split", true)
                + "|" + prefs.getBoolean("folder_author", true) + "|" + prefs.getBoolean("folder_work", true)
                + "|" + prefs.getInt(WorkFiles.FOLDER_NAMING, 0);
    }

    private static String names(Context context) {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        return WorkFiles.template(prefs) + "|" + prefs.getBoolean("simple_names", true);
    }

    /** Whether saved files still follow earlier settings and should be moved. */
    static boolean pending(Context context) {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        if (!prefs.contains(APPLIED_FOLDERS)) {
            // The first time, the files stay as they are: nothing was changed yet.
            applied(context, folders(context), names(context), StorageTarget.root(context));
            return false;
        }
        return prefs.getBoolean(ENABLED, true) && (!folders(context).equals(prefs.getString(APPLIED_FOLDERS, ""))
                || !names(context).equals(prefs.getString(APPLIED_NAMES, "")));
    }

    /** Has the download service move the files, when there is anything to move. */
    static void start(Context context) {
        if (pending(context)) Enqueue.start(context);
    }

    private static void applied(Context context, String folders, String names, File root) {
        QueuePreferences.prefs(context).edit().putString(APPLIED_FOLDERS, folders).putString(APPLIED_NAMES, names)
                .putString(APPLIED_ROOT, root.getPath()).apply();
    }

    static Result run(Context context, Progress progress) throws InterruptedException {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        String folders = folders(context);
        String names = names(context);
        File root = StorageTarget.root(context);
        File oldRoot = new File(prefs.getString(APPLIED_ROOT, root.getPath()));
        boolean rename = !names.equals(prefs.getString(APPLIED_NAMES, names));
        // A hidden library stays hidden in its new place.
        if (!oldRoot.equals(root) && new File(oldRoot, ".nomedia").exists()) StorageTarget.setHidden(context, true);

        QueueDb db = QueueDb.get(context);
        List<QueueDb.Task> tasks = db.tasks();
        var changed = new ArrayList<String>();
        int moved = 0;
        int failed = 0;
        int done = 0;
        for (QueueDb.Task task : tasks) {
            progress.at(done++, tasks.size());
            if (task.workId().isEmpty()) continue;
            List<String> links = SavedFiles.recorded(task);
            var after = new ArrayList<String>();
            String main = task.resultUri();
            boolean any = false;
            for (String link : links) {
                Uri uri = Uri.parse(link);
                File from = "file".equals(uri.getScheme()) && uri.getPath() != null ? new File(uri.getPath()) : null;
                if (from == null || !from.isFile()) {
                    after.add(link);
                    continue;
                }
                File directory = WorkFiles.folder(context, task.authorId(), task.author(), task.title(), task.workId());
                String name = rename ? renamed(context, task, from.getName()) : from.getName();
                if (new File(directory, name).equals(from)) {
                    after.add(link);
                    continue;
                }
                try {
                    File to = move(from, directory, name, task.workId());
                    String target = Uri.fromFile(to).toString();
                    after.add(target);
                    db.moveAsset(link, target, from.getParent(), to.getParent());
                    if (link.equals(main)) main = target;
                    changed.add(from.getPath());
                    changed.add(to.getPath());
                    removeEmpty(from.getParentFile(), oldRoot);
                    any = true;
                    moved++;
                } catch (IOException | RuntimeException exception) {
                    after.add(link);
                    failed++;
                    AppLog.add(context, "迁移", task.workId(), from.getPath(), exception);
                }
            }
            // Written after each work, so an interrupted move never leaves records pointing at the old place.
            if (any) db.setSaved(task.id(), main, after);
        }
        applied(context, folders, names, root);
        if (!changed.isEmpty()) {
            MediaScannerConnection.scanFile(context.getApplicationContext(), changed.toArray(new String[0]), null, null);
        }
        return new Result(moved, failed);
    }

    /** The file's name under the current template; its frame number or "_cover" stays at the end. */
    private static String renamed(Context context, QueueDb.Task task, String old) {
        int dot = old.lastIndexOf('.');
        if (dot < 0) return old;
        String extension = old.substring(dot + 1);
        String stem = old.substring(0, dot).replaceAll("_" + Pattern.quote(task.workId()) + "$", "");
        // Only galleries number their files; a video's title may well end in a number.
        boolean text = extension.equals("txt") || extension.equals("md");
        var tail = Pattern.compile(task.imageCount() > 0 && !text ? "_(cover|\\d{1,3})$" : "_cover$").matcher(stem);
        String suffix = tail.find() ? tail.group() : "";
        return WorkFiles.name(context, task.author(), task.authorId(), task.title(), task.workId(), suffix, extension);
    }

    private static File move(File from, File directory, String name, String workId)
            throws IOException, InterruptedException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建保存目录 " + directory);
        File to = new File(directory, StorageTarget.unique(name, workId, candidate -> {
            File taken = new File(directory, candidate);
            return taken.exists() && !taken.equals(from);
        }));
        long modified = from.lastModified();
        // Copies and then deletes when the new folder is on another storage volume.
        try {
            Files.move(from.toPath(), to.toPath());
        } catch (IOException exception) {
            // The original is still whole: drop whatever part of the copy was written.
            if (from.isFile()) to.delete();
            throw exception;
        }
        to.setLastModified(modified);
        return to;
    }

    /** Removes the folders a move left empty, up to but not including the old save folder. */
    private static void removeEmpty(File directory, File root) {
        while (directory != null && !directory.equals(root)
                && directory.getPath().startsWith(root.getPath() + File.separator)) {
            String[] left = directory.list();
            if (left == null || left.length > 0 || !directory.delete()) return;
            directory = directory.getParentFile();
        }
    }
}
