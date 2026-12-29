package com.mercemay.douyindownloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;

public final class QueueService extends Service {
    private static final String RUNNING = "queue";
    private static final String RESULTS = "results";
    private static final String MIGRATED = "migration_done";
    private static final String MIGRATION_FAILED = "migration_failed";
    private static final int FOREGROUND_ID = 1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    /** Titles and authors of waiting tasks are read while another one downloads. */

    /** {@code work} is null while the task is still being read. Media addresses expire, so old results are dropped. */

    private void remember(long id, DouyinSource.WorkInfo work) {
        db.setWork(id, work.title(), work.author(), work.authorId(), work.images().isEmpty() && work.video() != null
                ? work.video().optLong("duration") : 0, work.images().size(),
                work.count(DouyinSource.Frame.LIVE), work.count(DouyinSource.Frame.VIDEO));
    }
    private volatile boolean stopping;
    private QueueDb db;

    @Override public void onCreate() {
        super.onCreate();
        db = QueueDb.get(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(RUNNING, "下载进度", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(RESULTS, "下载结果", NotificationManager.IMPORTANCE_DEFAULT));
        notifications.deleteNotificationChannel("migration");
        notifications.createNotificationChannel(new NotificationChannel(MIGRATED, "文件迁移完成", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(MIGRATION_FAILED, "文件迁移失败", NotificationManager.IMPORTANCE_HIGH));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(FOREGROUND_ID, notification(RUNNING, getString(R.string.queue_title), "正在准备任务", -1).setOngoing(true).build());
        if (!stopping && worker == null) startWorker();
        return START_STICKY;
    }

    private void startWorker() {
        worker = new Thread(() -> {
            try {
                runQueue();
            } finally {
                main.post(() -> {
                    worker = null;
                    if (stopping) return;
                    if (Migration.pending(this) || db.next() != null && QueuePreferences.canDownload(this)) startWorker();
                    else {
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelf();
                    }
                });
            }
        }, "douyin-downloader");
        worker.start();
    }

    private void runQueue() {
        while (!stopping && !Thread.currentThread().isInterrupted()) {
            // Moving files shares this thread with downloading, so the two never touch files at once.
            if (Migration.pending(this)) {
                try {
                    migrate();
                } catch (InterruptedException exception) {
                    return;
                }
            }
            QueueDb.Task task = db.next();
            if (task == null) return;
            try {
                requireWifi();
                DownloadNetwork network = DownloadNetwork.read(this);
                DownloadNetwork.ACTIVE.set(network);
                try {
                    runWithRetries(task);
                } finally {
                    DownloadNetwork.ACTIVE.remove();
                }
            } catch (WifiRequired exception) {
                db.status(task.id(), QueueDb.QUEUED, "等待 Wi-Fi，连接后点继续下载", -1);
                return;
            } catch (InterruptedException exception) {
                if (stopping || Thread.currentThread().isInterrupted()) return;
            } catch (Exception exception) {
                if (stopping || Thread.currentThread().isInterrupted()) return;
                if (!db.isActive(task.id())) continue;
                String message = describeFailure(exception);
                String trace = DouyinSource.takeTrace();
                if (!trace.isEmpty()) message += "\n" + trace;
                AppLog.add(this, "失败", task.workId(), message + " " + task.link(), exception);
                db.status(task.id(), QueueDb.FAILED, message, -1);
                notifyResult(task.id(), "下载失败", message);
            }
        }
    }

    private void migrate() throws InterruptedException {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        var result = Migration.run(this, (done, total) -> {
            if (stopping) throw new InterruptedException();
            if (done % 10 == 0) {
                notifications.notify(FOREGROUND_ID, notification(RUNNING, "正在迁移文件", done + " / " + total,
                        total == 0 ? -1 : done * 100 / total).setOngoing(true).build());
            }
        });
        if (result.moved() == 0 && result.failed() == 0) return;
        boolean failed = result.failed() > 0;
        notifications.notify("migrate", 3, notification(failed ? MIGRATION_FAILED : MIGRATED,
                failed ? "文件迁移有失败" : "文件迁移完成", "移动了 " + result.moved() + " 个文件"
                + (failed ? "，" + result.failed() + " 个失败，仍在原处" : ""), 0).build());
    }

    private static String describeFailure(Exception exception) {
        return exception instanceof IOException && exception.getMessage() != null
                ? exception.getMessage() : "请求或文件保存失败：" + DouyinSource.describe(exception);
    }

    /** Runs a task again from the start, with fresh media addresses, after a failure that may not repeat. */
    private void runWithRetries(QueueDb.Task task) throws IOException, InterruptedException {
        int retries = QueuePreferences.prefs(this).getInt("task_retries", 3);
        for (int attempt = 0; ; attempt++) {
            try {
                runTask(task);
                return;
            } catch (WifiRequired exception) {
                throw exception;
            } catch (IOException exception) {
                String reason = describeFailure(exception);
                if (attempt >= retries || !db.isActive(task.id())
                        || reason.matches("(?s).*(未返回此作品的详情|无法解析抖音分享链接|没有可保存的内容|已关闭|没有可下载的视频|无法创建|无法写入).*")) {
                    throw exception;
                }
                AppLog.add(this, "重试", task.workId(), "第 " + (attempt + 1) + " 次 " + reason, null);
                DouyinSource.takeTrace();
                update(task.id(), QueueDb.RESOLVING, "下载中断，第 " + (attempt + 1) + " 次重试", -1);
                Thread.sleep(3_000L * (attempt + 1));
                ensureActive(task.id());
            }
        }
    }

    private void runTask(QueueDb.Task task) throws IOException, InterruptedException {
        ensureActive(task.id());
        update(task.id(), QueueDb.RESOLVING, getString(task.mode().label), -1);
        DouyinSource.Check check = () -> ensureActive(task.id());
        DouyinSource.takeTrace();
        var work = DouyinSource.inspect(task.link(), check);
        boolean dedup = QueuePreferences.prefs(this).getBoolean("dedup", true);
        // Every share of a video has its own short link, so the work is only known after resolving it. A work that
        // is already saved is reported, not downloaded again; the earlier record stays as it is.
        QueueDb.Task saved = work.id().isEmpty() ? null : db.finishedOf(work.id(), task.id());
        if (dedup && saved != null && StorageTarget.exists(this, saved.resultUri())) {
            db.discard(task.id());
            String label = saved.title().isEmpty() ? work.title() : saved.title();
            notifyResult(saved.id(), "已下载过", label);
            main.post(() -> android.widget.Toast.makeText(this, "这个作品已下载过", android.widget.Toast.LENGTH_SHORT).show());
            return;
        }
        // Collected before older records of this work are removed: downloading again replaces their files.
        var previous = new java.util.HashSet<String>();
        for (QueueDb.Task record : db.tasks()) {
            if (record.id() != task.id() && !work.id().equals(record.workId())) continue;
            for (String link : SavedFiles.of(record)) {
                Uri uri = Uri.parse(link);
                if ("file".equals(uri.getScheme())) previous.add(uri.getPath());
            }
        }
        StorageTarget.REPLACEABLE.get().clear();
        StorageTarget.REPLACEABLE.get().addAll(previous);
        // A short link may resolve to a work that is already queued: drop this copy.
        if (!db.claimWork(task.id(), work.id())) return;
        requireWifi();
        remember(task.id(), work);
        boolean auto = (task.extras() & WorkFiles.AUTO) != 0;
        boolean mixed = work.frames().stream().distinct().count() > 1;
        int filter = auto && mixed ? QueuePreferences.mixedContent(this) : 0;
        var files = new WorkFiles(this);
        int extras = task.extras();
        String format = "";
        String summary = "已保存作品";
        Uri result = null;
        var written = new java.util.LinkedHashSet<String>();
        var failures = new java.util.ArrayList<String>();
        if ((extras & WorkFiles.TEXT_ONLY) == 0) {
            if (work.images().isEmpty()) {
                try {
                    var asset = DouyinSource.resolve(work, task.mode(), VideoInspection::remote, check);
                    String trace = DouyinSource.takeTrace();
                    if (!trace.isEmpty()) AppLog.add(this, "原画", work.id(), trace, null);
                    format = describe(asset);
                    var video = saveMedia(task.id(), work, asset, format);
                    result = video.uri();
                    written.add(result.toString());
                    String quality = asset.original() ? "原画" : trace.contains("超清替代") ? "超清版" : "转码档";
                    summary = video.downloaded() ? "已保存" + quality : "已有" + quality;
                    if (trace.contains("两条原画线路都失败")) summary += "（原画拿不到）";
                    else if (trace.contains("原画不优于普通档")) summary += "（原画不比它好）";
                } catch (WifiRequired exception) {
                    throw exception;
                } catch (IOException exception) {
                    failures.add(exception.getMessage());
                }
            } else {
                // A gallery post, frame by frame; one post can mix images, 实况 and videos.
                //   image → <name>_N.jpg
                //   实况  → <name>_N.jpg + <name>_N.mp4 (or only one of them, as chosen)
                //   video → <name>_N.mp4
                boolean liveImage = (extras & WorkFiles.LIVE_VIDEO_ONLY) == 0;
                boolean liveVideo = (extras & WorkFiles.LIVE_IMAGE_ONLY) == 0;
                int[] done = new int[DouyinSource.Frame.values().length];
                int total = work.images().size();
                int originalClips = 0;
                boolean merge = (extras & WorkFiles.LIVE_MERGE) != 0;
                int mergeFailed = 0;
                for (int i = 0; i < total; i++) {
                    if ((extras & WorkFiles.SELECT_MEDIA) != 0 && !WorkFiles.picked(task.selection(), i)) continue;
                    requireWifi();
                    update(task.id(), QueueDb.SAVING, "第 " + (i + 1) + " / " + total + " 张", (100 * i) / total);
                    String suffix = "_" + (i + 1);
                    DouyinSource.Frame kind = work.frames().get(i);
                    List<URI> motion = work.motions().get(i);
                    boolean wantImage = kind == DouyinSource.Frame.IMAGE || kind == DouyinSource.Frame.LIVE && liveImage
                            || motion.isEmpty();
                    boolean wantVideo = !motion.isEmpty()
                            && (kind == DouyinSource.Frame.VIDEO || kind == DouyinSource.Frame.LIVE && liveVideo);
                    if (filter == 1) {
                        wantImage = kind != DouyinSource.Frame.VIDEO;
                        wantVideo = false;
                    } else if (filter == 2) {
                        wantImage = false;
                        wantVideo = !motion.isEmpty();
                    }
                    if (!wantImage && !wantVideo) continue;
                    boolean ok = true;
                    boolean mergeThis = merge && kind == DouyinSource.Frame.LIVE && !motion.isEmpty();
                    Uri earlier = mergeThis ? files.merged(work, suffix) : null;
                    if (earlier != null) {
                        written.add(earlier.toString());
                        if (result == null) result = earlier;
                        done[kind.ordinal()]++;
                        continue;
                    }
                    Uri still = null;
                    Uri moving = null;
                    if (wantImage) {
                        try {
                            Uri image = files.image(work, suffix, work.images().get(i), mergeThis, check);
                            written.add(image.toString());
                            still = image;
                            if (result == null) result = image;
                        } catch (IOException exception) {
                            ok = false;
                            failures.add("第 " + (i + 1) + " 张图片");
                        }
                    }
                    if (wantVideo) {
                        requireWifi();
                        try {
                            Uri clip = null;
                            boolean best = task.mode() == DownloadMode.ORIGINAL || task.mode() == DownloadMode.BEST;
                            if (best || task.mode().target > 0) {
                                try {
                                    var asset = DouyinSource.resolveClip(work, i, task.mode(), VideoInspection::remote, check);
                                    clip = files.motion(work, suffix, List.of(asset.uri()), asset.size(), check);
                                    if (asset.original()) originalClips++;
                                } catch (WifiRequired exception) {
                                    throw exception;
                                } catch (IOException exception) {
                                    if (!QueuePreferences.prefs(this).getBoolean("original_fallback", true)) throw exception;
                                    DouyinSource.takeTrace();
                                    AppLog.add(this, "原画", work.id(), "第 " + (i + 1) + " 张视频改用普通档", exception);
                                }
                                String trace = DouyinSource.takeTrace();
                                if (!trace.isEmpty()) AppLog.add(this, "原画", work.id(), "第 " + (i + 1) + " 张：" + trace, null);
                            }
                            if (clip == null) clip = files.motion(work, suffix, motion, 0, check);
                            written.add(clip.toString());
                            moving = clip;
                            if (result == null) result = clip;
                        } catch (IOException exception) {
                            ok = false;
                            failures.add("第 " + (i + 1) + " 张视频");
                        }
                    }
                    if (mergeThis && still != null && moving != null) {
                        try {
                            Uri merged = files.merge(work, suffix, still, moving);
                            written.remove(still.toString());
                            written.remove(moving.toString());
                            written.add(merged.toString());
                            if (still.equals(result) || moving.equals(result)) result = merged;
                        } catch (IOException exception) {
                            mergeFailed++;
                            AppLog.add(this, "实况合成", work.id(), "第 " + (i + 1) + " 张，保留图片和视频", exception);
                        }
                    }
                    if (ok) done[kind.ordinal()]++;
                }
                var parts = new java.util.ArrayList<String>();
                if (done[DouyinSource.Frame.LIVE.ordinal()] > 0) parts.add("实况 " + done[DouyinSource.Frame.LIVE.ordinal()]);
                if (done[DouyinSource.Frame.VIDEO.ordinal()] > 0) parts.add("视频 " + done[DouyinSource.Frame.VIDEO.ordinal()]);
                if (done[DouyinSource.Frame.IMAGE.ordinal()] > 0) parts.add("图片 " + done[DouyinSource.Frame.IMAGE.ordinal()]);
                if (originalClips > 0) parts.add("原画视频 " + originalClips);
                if (mergeFailed > 0) parts.add("合成失败 " + mergeFailed + "（已保留图片和视频）");
                format = String.join(" · ", parts);
                if (work.live()) format += merge ? "（实况图）" : liveImage && liveVideo ? "（图片 + 视频）" : liveImage ? "（仅图片）" : "（仅视频）";
            }
        }
        // The cover setting is about videos; a gallery already saves its own pictures.
        if ((extras & WorkFiles.COVER) != 0 && !(auto && !work.images().isEmpty())) {
            requireWifi();
            try {
                Uri cover = files.image(work, "_cover", work.cover(), check);
                written.add(cover.toString());
                if (result == null) result = cover;
            } catch (IOException exception) {
                failures.add("封面");
            }
        }
        if ((extras & WorkFiles.TEXT) != 0) {
            try {
                Uri text = files.text(work, task.link(), (extras & WorkFiles.MARKDOWN) != 0, check);
                written.add(text.toString());
                if (result == null) result = text;
                if ((extras & WorkFiles.TEXT_ONLY) != 0) format = "作品文案";
            } catch (IOException exception) {
                failures.add("文案");
            }
        }
        ensureActive(task.id());
        if (failures.isEmpty()) removeSuperseded(previous, written, (extras & WorkFiles.LIVE_MERGE) != 0);
        // Downloading only some frames again must not drop the other saved files from the record.
        if (result != null) db.setResult(task.id(), result.toString(), withKept(previous, written));
        if (!failures.isEmpty()) throw new IOException((result == null ? "" : "已保留成功文件，失败项目：") + String.join("、", failures));
        if (result == null) throw new IOException("这条作品没有可保存的内容");
        db.status(task.id(), QueueDb.FINISHED, summary + " · " + format, 100);
        notifyResult(task.id(), summary, format);
    }

    /** The new files together with the earlier ones still on the phone, in frame order. */
    private static java.util.List<String> withKept(java.util.Set<String> earlier, java.util.Set<String> written) {
        var all = new java.util.LinkedHashMap<String, String>();
        for (String link : written) all.put(String.valueOf(Uri.parse(link).getPath()), link);
        for (String path : earlier) {
            var file = new java.io.File(path);
            if (file.isFile()) all.putIfAbsent(path, Uri.fromFile(file).toString());
        }
        var frame = java.util.regex.Pattern.compile("_(\\d{1,3})\\.\\w+$");
        var sorted = new java.util.ArrayList<>(all.entrySet());
        sorted.sort(java.util.Comparator.comparingInt(entry -> {
            var found = frame.matcher(entry.getKey());
            return found.find() ? Integer.parseInt(found.group(1)) : Integer.MAX_VALUE;
        }));
        return sorted.stream().map(java.util.Map.Entry::getValue).toList();
    }

    /**
     * Removes earlier files that a new one stands in for under another extension: a picture saved in another format,
     * or the motion video now inside a motion photo. Anything else the new download did not write is kept.
     */
    private static void removeSuperseded(java.util.Set<String> earlier, java.util.Set<String> written, boolean merged) {
        var now = new java.util.HashSet<String>();
        var stems = new java.util.HashSet<String>();
        for (String link : written) {
            String path = Uri.parse(link).getPath();
            if (path == null) continue;
            now.add(path);
            if (!SavedFiles.isVideo(path)) stems.add(path.substring(0, path.lastIndexOf('.')));
        }
        for (String path : earlier) {
            int dot = path.lastIndexOf('.');
            if (now.contains(path) || dot < 0 || !stems.contains(path.substring(0, dot))) continue;
            if (path.matches("(?i).*\\.(jpe?g|png|webp)$") || merged && SavedFiles.isVideo(path)) {
                new java.io.File(path).delete();
            }
        }
    }

    private static String describe(DouyinSource.Asset asset) {
        DouyinSource.VideoInfo info = asset.info();
        String fps = info.fps() > 0 ? String.format(Locale.ROOT, " · %.1f fps", info.fps()) : "";
        String hdr = info.hdr() ? " · HDR" : "";
        String rate = info.bitrate() > 0 ? String.format(Locale.ROOT, " · %.2f Mb/s", info.bitrate() / 1_000_000.0) : "";
        return String.format(Locale.ROOT, "%d×%d%s%s · %s%s · %.1f MB",
                info.width(), info.height(), fps, hdr, info.codec().substring("video/".length()),
                rate, asset.size() / 1_000_000.0);
    }

    private record SavedVideo(Uri uri, boolean downloaded) {}

    private SavedVideo saveMedia(long taskId, DouyinSource.WorkInfo work, DouyinSource.Asset asset, String format)
            throws IOException, InterruptedException {
        ContentResolver resolver = getContentResolver();
        java.io.File directory = WorkFiles.folder(this, work);
        String name = WorkFiles.name(this, work, "", asset.name().substring(asset.name().lastIndexOf('.') + 1));
        String record = StorageTarget.recordKey(asset.name() + ":" + asset.size(), directory);
        QueueDb.StoredAsset stored = db.storedAsset(record);
        boolean dedup = QueuePreferences.prefs(this).getBoolean("dedup", true);
        if (stored != null) {
            Uri known = Uri.parse(stored.uri());
            if (stored.published()) {
                if (dedup && StorageTarget.exists(this, known)) return new SavedVideo(known, false);
            } else {
                StorageTarget.deleteIncomplete(known);
                db.forgetAssetUri(record);
            }
        }
        StorageTarget target = StorageTarget.create(this, directory, name, work.publishedAt(), work.id());
        db.saveAssetUri(record, target.uri().toString());

        boolean published = false;
        try {
            update(taskId, QueueDb.SAVING, format, 0);
            requireWifi();
            var response = DouyinSource.openMedia(asset, () -> ensureActive(taskId));
            try (var input = response.getInputStream(); var output = resolver.openOutputStream(target.uri(), "wt")) {
                if (output == null) throw new IOException("无法写入相册");
                byte[] buffer = new byte[128 * 1024];
                long written = 0;
                long lastUpdate = 0;
                long speedStart = SystemClock.elapsedRealtime();
                long speedBytes = 0;
                while (true) {
                    requireWifi();
                    int length = input.read(buffer);
                    if (length == -1) break;
                    ensureActive(taskId);
                    written += length;
                    if (written > asset.size()) throw new IOException("文件大小与服务器响应不一致");
                    output.write(buffer, 0, length);
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastUpdate >= 750) {
                        long speed = (written - speedBytes) * 1000 / Math.max(1, now - speedStart);
                        String note = String.format(Locale.ROOT, "%s · %.1f MB/s", format, speed / 1_000_000.0);
                        int percent = (int) (100.0 * written / asset.size());
                        db.transfer(taskId, note, percent, written, asset.size(), speed);
                        notifyProgress(note, percent);
                        lastUpdate = now;
                        speedStart = now;
                        speedBytes = written;
                    }
                }
                if (written != asset.size()) throw new IOException("文件未完整下载");
            } finally {
                response.disconnect();
            }
            ensureActive(taskId);
            try (var savedFile = resolver.openFileDescriptor(target.uri(), "r")) {
                if (savedFile == null) throw new IOException("无法打开已保存的文件以核验原画");
                VideoInspection.verifyFile(savedFile.getFileDescriptor(), asset.info());
            }
            ensureActive(taskId);
            Uri saved = target.commit();
            published = true;
            if (!saved.equals(target.uri())) db.saveAssetUri(record, saved.toString());
            db.markPublished(record);
            return new SavedVideo(saved, true);
        } finally {
            if (!published) {
                StorageTarget.deleteIncomplete(target.uri());
                db.forgetAssetUri(record);
            }
        }
    }

    private void ensureActive(long id) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || !db.isActive(id)) throw new InterruptedException();
    }

    private static final class WifiRequired extends IOException {}

    private void requireWifi() throws WifiRequired {
        if (!QueuePreferences.canDownload(this)) throw new WifiRequired();
    }

    private void update(long id, String state, String note, int progress) {
        db.status(id, state, note, progress);
        notifyProgress(note, progress);
    }

    private void notifyProgress(String note, int progress) {
        getSystemService(NotificationManager.class).notify(FOREGROUND_ID,
                notification(RUNNING, getString(R.string.queue_title), note, progress).setOngoing(true).setOnlyAlertOnce(true).build());
    }

    private void notifyResult(long id, String title, String text) {
        if (!QueuePreferences.prefs(this).getBoolean("notify_results", true)) return;
        getSystemService(NotificationManager.class).notify("task-" + id, 2, notification(RESULTS, title, text, 0).build());
    }

    private Notification.Builder notification(String channel, String title, String text, int progress) {
        var open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = new Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title).setContentText(text).setContentIntent(open);
        // Without this Android holds a foreground notification back for up to ten seconds.
        if (RUNNING.equals(channel) && android.os.Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (RUNNING.equals(channel)) builder.setProgress(100, Math.max(progress, 0), progress < 0);
        else builder.setAutoCancel(true);
        return builder;
    }

    @Override public void onTimeout(int startId, int foregroundServiceType) {
        stopping = true;
        if (worker != null) worker.interrupt();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopping = true;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
