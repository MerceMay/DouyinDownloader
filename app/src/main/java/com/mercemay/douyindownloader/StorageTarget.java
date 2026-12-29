package com.mercemay.douyindownloader;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.IOException;

/**
 * An output file in the save folder. The data is written to a hidden ".part" file next to the final name and
 * renamed when complete, so a half-written download never looks like a saved file.
 */
record StorageTarget(File temp, File file, long date, boolean stamp) {
    static final String DEFAULT_DIR = "/storage/emulated/0/Download/Douyin";

    /** Files an earlier download of the work being saved left behind; downloading it again writes over them. */
    static final ThreadLocal<java.util.Set<String>> REPLACEABLE = ThreadLocal.withInitial(java.util.HashSet::new);

    /** The save folder: a fixed path, {@link #DEFAULT_DIR} unless the user typed another one in Settings. */
    static File root(Context context) {
        String value = QueuePreferences.prefs(context).getString("save_dir", DEFAULT_DIR);
        return new File(value == null || value.isBlank() ? DEFAULT_DIR : value.trim());
    }

    static String recordKey(String key, File directory) {
        return key + ":" + directory.getPath();
    }

    /**
     * Creates the output file. When {@code name} is already used in the folder, {@code workId} is appended
     * ("name_7708….jpg"), then a counter if needed, so two works never end up as "name (1)".
     */
    static StorageTarget create(Context context, File directory, String name, long date, String workId)
            throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("无法创建保存目录 " + directory + "，请在系统设置里允许“所有文件访问”");
        }
        java.util.Set<String> own = REPLACEABLE.get();
        String finalName = unique(name, workId, candidate -> {
            File taken = new File(directory, candidate);
            return taken.exists() && !own.contains(taken.getPath());
        });
        File temp = new File(directory, "." + finalName + ".part");
        try {
            if (!temp.exists() && !temp.createNewFile()) throw new IOException("无法创建文件 " + temp);
        } catch (IOException | SecurityException exception) {
            throw new IOException("无法写入 " + directory + "，请在系统设置里允许“所有文件访问”", exception);
        }
        boolean stamp = date > 0 && QueuePreferences.prefs(context).getBoolean("publish_date", false);
        return new StorageTarget(temp, new File(directory, finalName), date, stamp);
    }

    static boolean hidden(Context context) {
        return new File(root(context), ".nomedia").exists();
    }

    /**
     * Adds or removes the ".nomedia" file that keeps galleries and other apps from indexing the save folder, then
     * has the media library scan the folder again; without the scan the change would not show for a long time.
     */
    static boolean setHidden(Context context, boolean hidden) {
        File folder = root(context);
        File marker = new File(folder, ".nomedia");
        try {
            if (!folder.isDirectory() && !folder.mkdirs()) return false;
            if (hidden ? !marker.exists() && !marker.createNewFile() : marker.exists() && !marker.delete()) return false;
        } catch (IOException | SecurityException refused) {
            return false;
        }
        android.media.MediaScannerConnection.scanFile(context.getApplicationContext(),
                hidden ? new String[]{marker.getPath(), folder.getPath()} : new String[]{folder.getPath()}, null, null);
        return true;
    }

    interface Taken { boolean test(String name); }

    static String unique(String name, String workId, Taken taken) {
        if (!taken.test(name)) return name;
        int dot = name.lastIndexOf('.');
        String stem = dot < 0 ? name : name.substring(0, dot);
        String ext = dot < 0 ? "" : name.substring(dot);
        String withId = workId == null || workId.isEmpty() || stem.contains(workId) ? stem : stem + "_" + workId;
        if (!taken.test(withId + ext)) return withId + ext;
        for (int n = 2; n < 1000; n++) if (!taken.test(withId + "_" + n + ext)) return withId + "_" + n + ext;
        return withId + "_" + System.currentTimeMillis() + ext;
    }

    /** Where the data is written while the download runs. */
    Uri uri() {
        return Uri.fromFile(temp);
    }

    Uri commit() throws IOException {
        if (file.exists() && !REPLACEABLE.get().contains(file.getPath()) || !temp.renameTo(file)) throw new IOException("无法保存为 " + file.getName());
        if (stamp) file.setLastModified(date * 1000);
        return Uri.fromFile(file);
    }

    /** Whether a saved file is still there. Older records hold a content address, which is asked from its provider. */
    static boolean exists(Context context, String link) {
        if (link == null || link.isEmpty()) return false;
        Uri uri = Uri.parse(link);
        if ("file".equals(uri.getScheme())) return uri.getPath() != null && new File(uri.getPath()).isFile();
        return exists(context.getContentResolver(), uri);
    }

    static boolean exists(Context context, Uri uri) {
        return exists(context, uri.toString());
    }

    private static boolean exists(ContentResolver resolver, Uri uri) {
        try (var file = resolver.openFileDescriptor(uri, "r")) {
            return file != null;
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            return false;
        }
    }

    static void deleteIncomplete(Uri uri) {
        if (uri != null && "file".equals(uri.getScheme()) && uri.getPath() != null) new File(uri.getPath()).delete();
    }
}
