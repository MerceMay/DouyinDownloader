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
    /** 实况 frames: merge the still and its motion into one motion photo. */
    static final int LIVE_MERGE = 128;
    /** The contents come from the settings, not from a hand-made choice on the download card. */
    static final int AUTO = 256;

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

    /**
     * The folder for one work: the save folder, plus an author and a work folder when those options are on.
     * Folders are told apart by the numeric author id and work id, which never change; the optional name in front
     * is only there to be readable.
     */
    static File folder(Context context, DouyinSource.WorkInfo work) {
        return folder(context, work.authorId(), work.author(), work.title(), work.id());
    }

    static File folder(Context context, String authorId, String author, String title, String workId) {
        var prefs = QueuePreferences.prefs(context);
        boolean named = prefs.getInt(FOLDER_NAMING, 0) == 1;
        File result = StorageTarget.root(context);
        if (!prefs.getBoolean("folder_split", true)) return result;
        boolean simple = prefs.getBoolean("simple_names", true);
        if (prefs.getBoolean("folder_author", true)) {
            String id = authorId.isEmpty() ? "unknown" : safeName(authorId, "unknown", 40);
            String name = named ? clip(clean(author, simple), 60) : "";
            result = new File(result, name.isEmpty() ? id : name + "_" + id);
        }
        if (prefs.getBoolean("folder_work", true)) {
            String name = named ? clip(clean(title, simple), 90) : "";
            result = new File(result, name.isEmpty() ? workId : name + "_" + workId);
        }
        return result;
    }

    static final String FOLDER_NAMING = "folder_naming";

    /** Author and title; when that name is taken by another file, the work id is appended. */
    static final String DEFAULT_TEMPLATE = "{author}_{title}";

    /** The user's template; the date placeholder of earlier versions is dropped. */
    static String template(android.content.SharedPreferences prefs) {
        String value = prefs.getString("file_template", DEFAULT_TEMPLATE).replace("{date}", "");
        return value.isBlank() ? DEFAULT_TEMPLATE : value;
    }

    static String name(Context context, DouyinSource.WorkInfo work, String suffix, String extension) {
        return name(context, work.author(), work.authorId(), work.title(), work.id(), suffix, extension);
    }

    static String name(Context context, String author, String authorId, String title, String workId, String suffix,
                       String extension) {
        var prefs = QueuePreferences.prefs(context);
        // Ids are never cut: the title gets whatever room the other parts leave.
        String fixed = template(prefs).replace("{id}", workId).replace("{author_id}", authorId)
                .replace("{author}", clip(clean(author, prefs.getBoolean("simple_names", true)), 60));
        int used = fixed.replace("{title}", "").getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        String name = fixed.replace("{title}", clip(clean(title, prefs.getBoolean("simple_names", true)), Math.max(0, Math.min(120, 200 - used))));
        String base = clip(clean(name, prefs.getBoolean("simple_names", true)), 200);
        return (base.isEmpty() ? workId : base) + suffix + "." + extension;
    }

    /**
     * Makes a label safe in a file name. With {@code simple}, only letters, digits, spaces and ". _ -" stay and the
     * rest becomes a single "_". Without it everything stays, and only the characters file systems refuse are
     * written as their full-width forms, which read the same.
     */
    private static String clean(String label, boolean simple) {
        String text;
        if (simple) {
            text = label.replaceAll("[^\\p{L}\\p{N} ._-]", "_").replaceAll("_{2,}", "_");
        } else {
            var out = new StringBuilder();
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                if (c == '\n' || c == '\r' || c == '\t') out.append(' ');
                else if (c < 32 || c == 127) continue;
                else if (c == '/') out.append('\u29F8');
                else if (c == '\\') out.append('\u29F9');
                else if ("\"*:<>?|".indexOf(c) >= 0) out.append((char) (c + 0xfee0));
                else out.append(c);
            }
            text = out.toString().replaceAll(" {2,}", " ");
        }
        return text.strip().replaceAll("^[._ ]+|[._ ]+$", "");
    }

    /** Cuts to at most {@code bytes} bytes of UTF-8, the unit file systems limit names by. */
    private static String clip(String text, int bytes) {
        int end = 0;
        for (int used = 0; end < text.length(); ) {
            int point = text.codePointAt(end);
            used += point < 0x80 ? 1 : point < 0x800 ? 2 : point < 0x10000 ? 3 : 4;
            if (used > bytes) break;
            end += Character.charCount(point);
        }
        return text.substring(0, end).replaceAll("[._ ]+$", "");
    }

    private static String safeName(String label, String fallback, int max) {
        String cleaned = label.replaceAll("[^\\p{L}\\p{N} ._-]", "_").strip().replaceAll("^\\.+|[. ]+$", "");
        int length = cleaned.codePointCount(0, cleaned.length());
        return length == 0 ? fallback : cleaned.substring(0, cleaned.offsetByCodePoints(0, Math.min(max, length)));
    }

    Uri image(DouyinSource.WorkInfo work, String suffix, List<URI> urls, DouyinSource.Check check)
            throws IOException, InterruptedException {
        return image(work, suffix, urls, false, check);
    }

    /** With {@code jpeg} the JPEG address is preferred whatever the setting says: a motion photo needs one. */
    Uri image(DouyinSource.WorkInfo work, String suffix, List<URI> urls, boolean jpeg, DouyinSource.Check check)
            throws IOException, InterruptedException {
        File directory = folder(context, work);
        String key = StorageTarget.recordKey("image:" + work.id() + suffix, directory);
        Uri prior = published(key);
        if (prior != null && !(jpeg && !String.valueOf(prior.getPath()).endsWith(".jpg"))) return prior;
        Uri replaced = prior;
        IOException last = new IOException("抖音没有提供此图片的地址");
        {
            // Douyin lists the same picture as WebP and as a JPEG about twice the size; the JPEG goes first.
            urls = new java.util.ArrayList<>(urls);
            urls.sort(java.util.Comparator.comparing((URI url) -> !url.getPath().endsWith(".jpeg")));
        }
        for (URI url : urls) {
            try {
                var connection = DouyinSource.openImage(url, check);
                try (var data = connection.getInputStream()) {
                    byte[] head = data.readNBytes(16);
                    String mime = imageMime(head);
                    if (mime == null) throw new IOException("服务器返回的内容不是可识别的图片");
                    String ext = mime.equals("image/jpeg") ? "jpg" : mime.substring("image/".length());
                    Uri saved = publish(key, work.id(), name(context, work, suffix, ext), directory, work.publishedAt(), output -> {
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
                    if (replaced != null && !replaced.equals(saved) && "file".equals(replaced.getScheme())) {
                        new File(replaced.getPath()).delete();
                    }
                    return saved;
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
    Uri motion(DouyinSource.WorkInfo work, String suffix, List<URI> urls, long original, DouyinSource.Check check)
            throws IOException, InterruptedException {
        File directory = folder(context, work);
        String key = StorageTarget.recordKey("motion:" + work.id() + suffix, directory);
        Uri prior = published(key);
        // A saved clip of another size than the original is a smaller tier from before: it is replaced.
        if (prior != null && (original <= 0 || !"file".equals(prior.getScheme())
                || new File(prior.getPath()).length() == original)) return prior;
        IOException last = new IOException("抖音没有提供这一张的视频地址");
        for (URI url : urls) {
            try {
                var connection = DouyinSource.openImage(url, check);
                try (var data = connection.getInputStream()) {
                    Uri saved = publish(key, work.id(), name(context, work, suffix, "mp4"), directory, work.publishedAt(), output -> {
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
                    return prior == null || saved.equals(prior) ? saved : takeOver(key, prior, saved);
                } finally {
                    connection.disconnect();
                }
            } catch (IOException exception) {
                last = exception;
            }
        }
        throw last;
    }

    /** The motion photo already made for this frame, or null. */
    Uri merged(DouyinSource.WorkInfo work, String suffix) {
        return published(StorageTarget.recordKey("live:" + work.id() + suffix, folder(context, work)));
    }

    /** Replaces a saved still and its motion video with one motion photo; on failure both files stay. */
    Uri merge(DouyinSource.WorkInfo work, String suffix, Uri still, Uri motion) throws IOException {
        if (!"file".equals(still.getScheme()) || !"file".equals(motion.getScheme())) throw new IOException("实况合成失败");
        File image = new File(still.getPath());
        File video = new File(motion.getPath());
        String name = image.getName();
        String stem = name.substring(0, Math.max(0, name.lastIndexOf('.')));
        File temp = new File(image.getParentFile(), "." + stem + ".live.jpg");
        var prefs = QueuePreferences.prefs(context);
        LivePhotoFormat format = LivePhotoFormat.values()[prefs.getInt("live_format", 0)];
        File source = asMp4(video);
        boolean created = LivePhotoCreator.createLivePhoto(image, source, temp, null, format, () -> kotlin.Unit.INSTANCE);
        if (!source.equals(video)) source.delete();
        if (!created) {
            temp.delete();
            throw new IOException("实况合成失败");
        }
        image.delete();
        video.delete();
        File merged = new File(image.getParentFile(), stem + ".jpg");
        if (merged.exists()) merged = new File(image.getParentFile(), stem + "_" + work.id() + ".jpg");
        if (!temp.renameTo(merged)) merged = temp;
        if (prefs.getBoolean("publish_date", false) && work.publishedAt() > 0) {
            merged.setLastModified(work.publishedAt() * 1000);
        }
        File directory = folder(context, work);
        db.forgetAssetUri(StorageTarget.recordKey("image:" + work.id() + suffix, directory));
        db.forgetAssetUri(StorageTarget.recordKey("motion:" + work.id() + suffix, directory));
        String key = StorageTarget.recordKey("live:" + work.id() + suffix, directory);
        db.saveAssetUri(key, Uri.fromFile(merged).toString());
        db.markPublished(key);
        return Uri.fromFile(merged);
    }

    /**
     * Douyin's originals are often QuickTime containers despite the name, which motion photo readers do not accept.
     * Only the brand in the file header is changed, so every byte of picture and sound stays as downloaded.
     * Returns {@code video} itself when it is already MP4, else a temporary copy.
     */
    private static File asMp4(File video) throws IOException {
        byte[] head = new byte[12];
        try (var input = new java.io.FileInputStream(video)) {
            if (input.readNBytes(head, 0, head.length) < head.length) return video;
        }
        if (!"ftypqt  ".equals(new String(head, 4, 8, StandardCharsets.US_ASCII))) return video;
        File output = new File(video.getParentFile(), "." + video.getName() + ".mp4");
        java.nio.file.Files.copy(video.toPath(), output.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (var file = new java.io.RandomAccessFile(output, "rw")) {
            file.seek(8);
            file.write("mp42".getBytes(StandardCharsets.US_ASCII));
        }
        return output;
    }

    /** Gives a newly saved file the name of the one it replaces. */
    private Uri takeOver(String key, Uri old, Uri saved) {
        File from = new File(saved.getPath());
        File to = new File(old.getPath());
        if (!"file".equals(old.getScheme()) || !to.delete() || !from.renameTo(to)) return saved;
        db.saveAssetUri(key, old.toString());
        db.markPublished(key);
        return old;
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
