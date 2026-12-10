package com.mercemay.douyindownloader;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

final class WorkFiles {
    static final int COVER = 1;
    static final int TEXT = 2;
    static final int MARKDOWN = 4;
    static final int TEXT_ONLY = 8;
    /** Only the frames listed in the task's {@code selection} column are saved. */
    static final int SELECT_MEDIA = 16;
    /** 实况 frames: save only the still image. */
    static final int LIVE_IMAGE_ONLY = 32;
    /** 实况 frames: save only the motion video. */
    static final int LIVE_VIDEO_ONLY = 64;

    /** Whether frame {@code index} (0-based) is in a selection like "1,3,4" (1-based); empty selects all. */
    static boolean picked(String selection, int index) {
        if (selection == null || selection.isEmpty()) return true;
        String wanted = Integer.toString(index + 1);
        for (String part : selection.split(",")) if (part.trim().equals(wanted)) return true;
        return false;
    }

    private final Context context;
    private final ContentResolver resolver;
    private final QueueDb db;

    WorkFiles(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
        db = QueueDb.get(context);
    }

    /** The folder for one work: the save folder, plus an author and/or work folder when those options are on. */
    static File folder(Context context, DouyinSource.WorkInfo work) {
        var prefs = QueuePreferences.prefs(context);
        File result = StorageTarget.root(context);
        if (prefs.getBoolean("folder_author", false) && !work.author().isBlank()) {
            String author = prefs.getString("author_" + work.authorId(), work.author());
            result = new File(result, safeName(author, work.id(), 40));
        }
        if (prefs.getBoolean("folder_work", false)) result = new File(result, work.id());
        return result;
    }

    /** Date, author and title; when that name is taken by another file, the work id is appended. */
    static final String DEFAULT_TEMPLATE = "{date}_{author}_{title}";

    static String name(Context context, DouyinSource.WorkInfo work, String suffix, String extension) {
        var prefs = QueuePreferences.prefs(context);
        String title = prefs.getString("file_template", DEFAULT_TEMPLATE);
        String date = work.publishedAt() <= 0 ? "" : java.time.Instant.ofEpochSecond(work.publishedAt())
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
        String author = prefs.getString("author_" + work.authorId(), work.author());
        title = title.replace("{id}", work.id()).replace("{date}", date)
                .replace("{author}", author).replace("{title}", work.title());
        String base = safeName(title, work.id(), 60).replaceAll("_{2,}", "_").replaceAll("^_|_$", "");
        return (base.isEmpty() ? work.id() : base) + suffix + "." + extension;
    }

    private static String safeName(String label, String fallback, int max) {
        String cleaned = label.replaceAll("[^\\p{L}\\p{N} ._-]", "_").strip().replaceAll("^\\.+|[. ]+$", "");
        int length = cleaned.codePointCount(0, cleaned.length());
        return length == 0 ? fallback : cleaned.substring(0, cleaned.offsetByCodePoints(0, Math.min(max, length)));
    }

    Uri image(DouyinSource.WorkInfo work, String suffix, List<URI> urls, DouyinSource.Check check)
            throws IOException, InterruptedException {
        File directory = folder(context, work);
        String key = StorageTarget.recordKey("image:" + work.id() + suffix, directory);
        Uri prior = published(key);
        if (prior != null) return prior;
        IOException last = new IOException("抖音没有提供此图片的地址");
        for (URI url : urls) {
            try {
                var connection = DouyinSource.openImage(url, check);
                try (var data = connection.getInputStream()) {
                    byte[] head = data.readNBytes(16);
                    String mime = imageMime(head);
                    if (mime == null) throw new IOException("服务器返回的内容不是可识别的图片");
                    String ext = mime.equals("image/jpeg") ? "jpg" : mime.substring("image/".length());
                    return publish(key, work.id(), name(context, work, suffix, ext), directory, work.publishedAt(), output -> {
                                output.write(head);
                                long total = head.length;
                                byte[] bytes = new byte[65536];
                                for (int size; (size = data.read(bytes)) != -1; ) {
                                    check.run();
                                    total += size;
                                    if (total > 100_000_000L) throw new IOException("图片超过 100 MB");
                                    output.write(bytes, 0, size);
                                }
                                long expected = connection.getContentLengthLong();
                                if (expected >= 0 && expected != total) throw new IOException("图片下载不完整");
                            }, check);
                } finally {
                    connection.disconnect();
                }
            } catch (IOException exception) {
                last = exception;
            }
        }
        throw last;
    }

    /**
     * Saves the video of a gallery frame (a 实况 frame's motion or a video frame) as {@code <name>_N.mp4},
     * in the same folder as the frame's still image {@code <name>_N.jpg}.
     */
    Uri motion(DouyinSource.WorkInfo work, String suffix, List<URI> urls, DouyinSource.Check check)
            throws IOException, InterruptedException {
        File directory = folder(context, work);
        String key = StorageTarget.recordKey("motion:" + work.id() + suffix, directory);
        Uri prior = published(key);
        if (prior != null) return prior;
        IOException last = new IOException("抖音没有提供这一张的视频地址");
        for (URI url : urls) {
            try {
                var connection = DouyinSource.openImage(url, check);
                try (var data = connection.getInputStream()) {
                    return publish(key, work.id(), name(context, work, suffix, "mp4"), directory, work.publishedAt(), output -> {
                                long total = 0;
                                byte[] bytes = new byte[65536];
                                for (int size; (size = data.read(bytes)) != -1; ) {
                                    check.run();
                                    total += size;
                                    if (total > 500_000_000L) throw new IOException("视频超过 500 MB");
                                    output.write(bytes, 0, size);
                                }
                                long expected = connection.getContentLengthLong();
                                if (total == 0 || expected >= 0 && expected != total) {
                                    throw new IOException("视频下载不完整");
                                }
                            }, check);
                } finally {
                    connection.disconnect();
                }
            } catch (IOException exception) {
                last = exception;
            }
        }
        throw last;
    }

    Uri text(DouyinSource.WorkInfo work, String url, boolean markdown, DouyinSource.Check check)
            throws IOException, InterruptedException {
        String ext = markdown ? "md" : "txt";
        File directory = folder(context, work);
        String key = StorageTarget.recordKey("text:" + work.id() + ":" + ext, directory);
        Uri prior = published(key);
        if (prior != null) return prior;
        String body = markdown ? "# 抖音作品 " + work.id() + "\n\n" + work.title() + "\n\n作者：" + work.author()
                + "\n\n作品链接：" + url + "\n" : work.title() + "\n\n作者：" + work.author() + "\n作品链接：" + url + "\n";
        return publish(key, work.id(), name(context, work, "", ext), directory, 0,
                output -> output.write(body.getBytes(StandardCharsets.UTF_8)), check);
    }

    /** The file saved earlier under this key when it is still there and skipping duplicates is on, else null. */
    private Uri published(String key) {
        QueueDb.StoredAsset prior = db.storedAsset(key);
        if (prior == null) return null;
        Uri uri = Uri.parse(prior.uri());
        boolean dedup = QueuePreferences.prefs(context).getBoolean("dedup", true);
        if (prior.published()) return dedup && StorageTarget.exists(context, uri) ? uri : null;
        StorageTarget.deleteIncomplete(uri);
        db.forgetAssetUri(key);
        return null;
    }

    private interface Writer {
        void write(java.io.OutputStream output) throws IOException, InterruptedException;
    }

    private Uri publish(String key, String workId, String name, File directory, long date,
                        Writer writer, DouyinSource.Check check) throws IOException, InterruptedException {
        check.run();
        StorageTarget outputTarget = StorageTarget.create(context, directory, name, date, workId);
        Uri target = outputTarget.uri();
        db.saveAssetUri(key, target.toString());
        boolean published = false;
        try {
            try (var output = resolver.openOutputStream(target, "wt")) {
                if (output == null) throw new IOException("无法打开保存文件");
                writer.write(output);
            }
            check.run();
            Uri completed = outputTarget.commit();
            published = true;
            if (!completed.equals(target)) db.saveAssetUri(key, completed.toString());
            db.markPublished(key);
            return completed;
        } finally {
            if (!published) {
                StorageTarget.deleteIncomplete(target);
                db.forgetAssetUri(key);
            }
        }
    }

    private static String imageMime(byte[] head) {
        if (head.length < 12) return null;
        if ((head[0] & 255) == 255 && (head[1] & 255) == 216 && (head[2] & 255) == 255) return "image/jpeg";
        if ((head[0] & 255) == 137 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return "image/png";
        String prefix = new String(head, StandardCharsets.US_ASCII).toLowerCase(Locale.ROOT);
        if (prefix.startsWith("riff") && prefix.substring(8).startsWith("webp")) return "image/webp";
        if (prefix.startsWith("gif8")) return "image/gif";
        if (prefix.startsWith("ftypavif", 4) || prefix.startsWith("ftypavis", 4)) return "image/avif";
        if (prefix.startsWith("ftypheic", 4) || prefix.startsWith("ftypheix", 4)) return "image/heic";
        return null;
    }
}
