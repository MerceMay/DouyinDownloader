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
    private static final int FOREGROUND_ID = 1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private volatile boolean stopping;
    private QueueDb db;

    @Override public void onCreate() {
        super.onCreate();
        db = QueueDb.get(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(RUNNING, "下载进度", NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel(RESULTS, "下载结果", NotificationManager.IMPORTANCE_DEFAULT));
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
                    if (db.next() != null && QueuePreferences.canDownload(this)) startWorker();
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
            QueueDb.Task task = db.next();
            if (task == null) return;
            try {
                requireWifi();
                DownloadNetwork network = DownloadNetwork.read(this);
                DownloadNetwork.ACTIVE.set(network);
                try {
                    runTask(task);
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
                String message = exception instanceof IOException && exception.getMessage() != null
                        ? exception.getMessage() : "请求或文件保存失败：" + DouyinSource.describe(exception);
                String trace = DouyinSource.takeTrace();
                if (!trace.isEmpty()) message += "\n" + trace;
                logError(task, message, exception);
                db.status(task.id(), QueueDb.FAILED, message, -1);
                notifyResult(task.id(), "下载失败", message);
            }
        }
    }

    private void runTask(QueueDb.Task task) throws IOException, InterruptedException {
        ensureActive(task.id());
        update(task.id(), QueueDb.RESOLVING, getString(task.mode().label), -1);
        DouyinSource.Check check = () -> ensureActive(task.id());
        DouyinSource.takeTrace();
        var work = DouyinSource.inspect(task.url(), check);
        // Every share of a video has its own short link, so the work is only known after resolving it. A work that
        // is already saved is reported, not downloaded again; the earlier record stays as it is.
        QueueDb.Task saved = work.id().isEmpty() ? null : db.finishedOf(work.id(), task.id());
        if (saved != null && StorageTarget.exists(this, saved.resultUri())) {
            db.discard(task.id());
            String label = saved.title().isEmpty() ? work.title() : saved.title();
            notifyResult(saved.id(), "已下载过", label);
            main.post(() -> android.widget.Toast.makeText(this, "这个作品已下载过", android.widget.Toast.LENGTH_SHORT).show());
            return;
        }
        // A short link may resolve to a work that is already queued: drop this copy.
        if (!db.claimWork(task.id(), work.id())) return;
        requireWifi();
        db.setWork(task.id(), work.title(), work.author(), work.images().isEmpty() && work.video() != null
                ? work.video().optLong("duration") : 0, work.images().size(),
                work.count(DouyinSource.Frame.LIVE), work.count(DouyinSource.Frame.VIDEO));
        var files = new WorkFiles(this);
        int extras = task.extras();
        String format = "";
        String summary = "已保存作品";
        Uri result = null;
        var failures = new java.util.ArrayList<String>();
        if ((extras & WorkFiles.TEXT_ONLY) == 0) {
            if (work.images().isEmpty()) {
                try {
                    var asset = DouyinSource.resolve(work, task.mode(), VideoInspection::remote, check);
                    String trace = DouyinSource.takeTrace();
                    if (!trace.isEmpty()) logError(task, trace, null);
                    format = describe(asset);
                    var video = saveMedia(task.id(), work, asset, format);
                    result = video.uri();
                    String quality = asset.original() ? "原画" : "转码档";
                    summary = video.downloaded() ? "已保存" + quality : "已跳过重复" + quality;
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
                    boolean ok = true;
                    if (wantImage) {
                        try {
                            Uri image = files.image(work, suffix, work.images().get(i), check);
                            if (result == null) result = image;
                        } catch (IOException exception) {
                            ok = false;
                            failures.add("第 " + (i + 1) + " 张图片");
                        }
                    }
                    if (wantVideo) {
                        requireWifi();
                        try {
                            Uri clip = files.motion(work, suffix, motion, check);
                            if (result == null) result = clip;
                        } catch (IOException exception) {
                            ok = false;
                            failures.add("第 " + (i + 1) + " 张视频");
                        }
                    }
                    if (ok) done[kind.ordinal()]++;
                }
                var parts = new java.util.ArrayList<String>();
                if (done[DouyinSource.Frame.LIVE.ordinal()] > 0) parts.add("实况 " + done[DouyinSource.Frame.LIVE.ordinal()]);
                if (done[DouyinSource.Frame.VIDEO.ordinal()] > 0) parts.add("视频 " + done[DouyinSource.Frame.VIDEO.ordinal()]);
                if (done[DouyinSource.Frame.IMAGE.ordinal()] > 0) parts.add("图片 " + done[DouyinSource.Frame.IMAGE.ordinal()]);
                format = String.join(" · ", parts);
                if (work.live()) format += liveImage && liveVideo ? "（图片 + 视频）" : liveImage ? "（仅图片）" : "（仅视频）";
            }
        }
        if ((extras & WorkFiles.COVER) != 0) {
            requireWifi();
            try {
                Uri cover = files.image(work, "_cover", work.cover(), check);
                if (result == null) result = cover;
            } catch (IOException exception) {
                failures.add("封面");
            }
        }
        if ((extras & WorkFiles.TEXT) != 0) {
            try {
                Uri text = files.text(work, task.url(), (extras & WorkFiles.MARKDOWN) != 0, check);
                if (result == null) result = text;
                if ((extras & WorkFiles.TEXT_ONLY) != 0) format = "作品文案";
            } catch (IOException exception) {
                failures.add("文案");
            }
        }
        ensureActive(task.id());
        if (result != null) db.setResult(task.id(), result.toString());
        if (!failures.isEmpty()) throw new IOException((result == null ? "" : "已保留成功文件，失败项目：") + String.join("、", failures));
        if (result == null) throw new IOException("这条作品没有可保存的内容");
        db.status(task.id(), QueueDb.FINISHED, summary + " · " + format, 100);
        notifyResult(task.id(), summary, format);
    }

    /** Appends a failure or fallback report to files/error.log. */
    private void logError(QueueDb.Task task, String message, Throwable error) {
        var text = new StringBuilder(new java.util.Date().toString()).append(" · ").append(task.url()).append('\n')
                .append(message).append('\n');
        if (error != null) text.append(android.util.Log.getStackTraceString(error)).append('\n');
        android.util.Log.w("DouyinDownloader", text.toString());
        try (var out = new java.io.FileOutputStream(new java.io.File(getFilesDir(), "error.log"), true)) {
            out.write(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // The log is best effort.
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
