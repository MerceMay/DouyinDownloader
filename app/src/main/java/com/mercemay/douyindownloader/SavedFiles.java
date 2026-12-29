package com.mercemay.douyindownloader;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Every file a finished task saved, for the details card. */
final class SavedFiles {
    private static final Pattern FRAME = Pattern.compile("(.*)_(\\d+)(?:_\\d{17,19}(?:_\\d+)?)?\\.[^.]+");

    private SavedFiles() {}

    /** A finished record none of whose files are on the phone any more. */
    static boolean missing(Context context, QueueDb.Task task) {
        // Without access to storage every file would look gone.
        return QueueDb.FINISHED.equals(task.state()) && !task.resultUri().isEmpty()
                && StorageAccess.granted(context) && of(task).isEmpty();
    }

    static List<String> of(QueueDb.Task task) {
        var present = new ArrayList<String>();
        for (String link : recorded(task)) {
            Uri uri = Uri.parse(link);
            if (!"file".equals(uri.getScheme()) || uri.getPath() != null && new File(uri.getPath()).isFile()) {
                present.add(link);
            }
        }
        return present;
    }

    /** Deletes one saved file and the folders it leaves empty. The record is kept. */
    static boolean delete(Context context, String link) {
        Uri uri = Uri.parse(link);
        if (!"file".equals(uri.getScheme())) {
            try {
                return context.getContentResolver().delete(uri, null, null) > 0;
            } catch (RuntimeException refused) {
                return false;
            }
        }
        if (uri.getPath() == null) return false;
        File file = new File(uri.getPath());
        if (file.exists() && !file.delete()) return false;
        File root = StorageTarget.root(context);
        for (File folder = file.getParentFile(); folder != null && !folder.equals(root)
                && folder.getPath().startsWith(root.getPath()); folder = folder.getParentFile()) {
            if (!folder.delete()) break;
        }
        return true;
    }

    static List<String> recorded(QueueDb.Task task) {
        var result = new ArrayList<String>();
        if (!task.files().isEmpty()) {
            for (String link : task.files().split("\n")) result.add(link);
            return result;
        }
        if (task.resultUri().isEmpty()) return result;
        List<String> found = siblings(task);
        if (found.isEmpty()) result.add(task.resultUri());
        return found.isEmpty() ? result : found;
    }

    /**
     * Records made before the file list was stored only know one file. A gallery's other frames sit next to it,
     * named with the same stem and the frame number: {@code stem_N.ext}, or {@code stem_N_<workId>.ext} when the
     * plain name was taken by another work.
     */
    private static List<String> siblings(QueueDb.Task task) {
        var result = new ArrayList<String>();
        Uri uri = Uri.parse(task.resultUri());
        if (!task.gallery() || !"file".equals(uri.getScheme()) || uri.getPath() == null) return result;
        File first = new File(uri.getPath());
        Matcher match = FRAME.matcher(first.getName());
        File[] files = first.getParentFile() == null ? null : first.getParentFile().listFiles();
        if (!match.matches() || files == null) return result;
        String stem = match.group(1);
        boolean ownsId = !task.workId().isEmpty() && first.getName().contains("_" + task.workId());
        for (int frame = 1; frame <= task.imageCount(); frame++) {
            String base = stem + "_" + frame;
            List<File> plain = new ArrayList<>();
            List<File> tagged = new ArrayList<>();
            for (File file : files) {
                String name = file.getName();
                int dot = name.lastIndexOf('.');
                if (dot < 0 || name.startsWith(".")) continue;
                String body = name.substring(0, dot);
                if (body.equals(base)) plain.add(file);
                else if (!task.workId().isEmpty() && body.equals(base + "_" + task.workId())) tagged.add(file);
            }
            List<File> chosen = ownsId && !tagged.isEmpty() || plain.isEmpty() ? tagged : plain;
            chosen.sort((a, b) -> Boolean.compare(isVideo(a.getName()), isVideo(b.getName())));
            for (File file : chosen) result.add(Uri.fromFile(file).toString());
        }
        return result;
    }

    private static final java.util.concurrent.ExecutorService PROBE =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    static long length(String link) {
        Uri uri = Uri.parse(link);
        return "file".equals(uri.getScheme()) && uri.getPath() != null ? new File(uri.getPath()).length() : 0;
    }

    /** Writes what the file at {@code index} is under its preview: kind, size in pixels, codec and bytes. */
    static void describe(Context context, QueueDb.Task task, List<String> files, int index,
                         android.widget.TextView out) {
        String link = files.get(index);
        String kind = kind(task, files, index);
        Context app = context.getApplicationContext();
        PROBE.execute(() -> {
            var parts = new ArrayList<String>();
            if (motionPhoto(link)) parts.add("实况图");
            else if (!kind.isEmpty()) parts.add(kind);
            String detail = detail(app, Uri.parse(link));
            if (!detail.isEmpty()) parts.add(detail);
            long length = length(link);
            if (length > 0) parts.add(Ui.bytes(length));
            String text = String.join(" · ", parts);
            out.post(() -> out.setText(text));
        });
    }

    /** A merged 实况 carries a motion photo marker in its leading metadata. */
    private static boolean motionPhoto(String link) {
        Uri uri = Uri.parse(link);
        if (!"file".equals(uri.getScheme()) || uri.getPath() == null || !uri.getPath().endsWith(".jpg")) return false;
        try (var input = new java.io.FileInputStream(uri.getPath())) {
            return new String(input.readNBytes(96 * 1024), java.nio.charset.StandardCharsets.ISO_8859_1)
                    .contains("MotionPhoto");
        } catch (java.io.IOException unreadable) {
            return false;
        }
    }

    /** A still and a video sharing one name are the two halves of a 实况 photo. A lone video needs no label. */
    private static String kind(QueueDb.Task task, List<String> files, int index) {
        String name = String.valueOf(Uri.parse(files.get(index)).getLastPathSegment());
        if (name.endsWith(".txt") || name.endsWith(".md")) return "文案";
        if (stem(name).endsWith("_cover")) return "封面";
        boolean video = isVideo(name);
        for (String link : files) {
            String other = String.valueOf(Uri.parse(link).getLastPathSegment());
            if (!other.equals(name) && stem(other).equals(stem(name)) && isVideo(other) != video) {
                return video ? "实况视频" : "实况图";
            }
        }
        // Only one half of each 实况 was saved: the post has no other video or still to mistake it for.
        if (video && task.liveCount() > 0 && task.videoCount() == 0) return "实况视频";
        if (!video && task.liveCount() > 0 && task.stillCount() == 0) return "实况图";
        return !video ? "图片" : files.size() > 1 ? "视频" : "";
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    private static String detail(Context context, Uri uri) {
        String name = String.valueOf(uri.getLastPathSegment());
        if (isVideo(name)) {
            var extractor = new android.media.MediaExtractor();
            try {
                extractor.setDataSource(context, uri, null);
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    var format = extractor.getTrackFormat(i);
                    String mime = format.getString(android.media.MediaFormat.KEY_MIME);
                    if (mime == null || !mime.startsWith("video/")) continue;
                    int width = format.getInteger(android.media.MediaFormat.KEY_WIDTH, 0);
                    int height = format.getInteger(android.media.MediaFormat.KEY_HEIGHT, 0);
                    if (format.getInteger(android.media.MediaFormat.KEY_ROTATION, 0) % 180 != 0) {
                        int swap = width;
                        width = height;
                        height = swap;
                    }
                    var number = format.getNumber(android.media.MediaFormat.KEY_FRAME_RATE);
                    String fps = number == null || number.doubleValue() <= 0 ? ""
                            : " · " + Math.round(number.doubleValue()) + " fps";
                    return width + "×" + height + fps + " · " + mime.substring("video/".length());
                }
            } catch (java.io.IOException | RuntimeException unreadable) {
                return "";
            } finally {
                extractor.release();
            }
            return "";
        }
        var bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (var input = context.getContentResolver().openInputStream(uri)) {
            android.graphics.BitmapFactory.decodeStream(input, null, bounds);
        } catch (java.io.IOException | RuntimeException unreadable) {
            return "";
        }
        return bounds.outWidth > 0 ? bounds.outWidth + "×" + bounds.outHeight : "";
    }

    static boolean isVideo(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm");
    }
}
