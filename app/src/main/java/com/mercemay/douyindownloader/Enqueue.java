package com.mercemay.douyindownloader;

import android.content.Context;
import android.content.Intent;

import java.util.List;

/** Adds links to the queue, one record per work. Shared by the home screen, the clipboard and the share target. */
final class Enqueue {
    /** {@code first}: the first task that will run, or -1. {@code downloaded}: an already finished record, or -1. */
    record Result(long first, long downloadedId, int queued, int downloaded, int links) {
        boolean added() { return first != -1; }

        /** A short message for what was skipped, or null when everything was added. */
        String skippedMessage() {
            if (links == 1 && downloaded == 1) return "这个作品已经下载过";
            if (links == 1 && queued == 1) return "这个作品已在队列中";
            int skipped = queued + downloaded;
            return skipped == 0 ? null : skipped + " 条已下载或已在队列中，未重复添加";
        }
    }

    private Enqueue() {}

    /** Queues links with the default quality and saved contents (clipboard and share shortcuts). */
    static Result defaults(Context context, List<String> links) {
        return add(context, links, "", QueuePreferences.defaultMode(context), QueuePreferences.defaultExtras(context),
                "", false);
    }

    /**
     * Links already in the queue are skipped; downloaded works are skipped unless {@code again} is set;
     * failed or canceled records run again in place.
     */
    static Result add(Context context, List<String> links, String knownWorkId, DownloadMode mode, int extras,
                      String selection, boolean again) {
        QueueDb db = QueueDb.get(context);
        long first = -1;
        long downloadedId = -1;
        int queued = 0;
        int downloaded = 0;
        for (String link : links) {
            String workId = links.size() == 1 && !knownWorkId.isEmpty() ? knownWorkId : DouyinSource.workId(link);
            QueueDb.Task existing = db.find(link, workId);
            long id = -1;
            if (existing == null) {
                id = db.add(link, workId, mode, extras, selection);
                if (id == -1) queued++;
            } else if (existing.pending()) {
                queued++;
            } else if (QueueDb.FINISHED.equals(existing.state()) && !again
                    && QueuePreferences.prefs(context).getBoolean("dedup", true)
                    && StorageTarget.exists(context, existing.resultUri())) {
                downloaded++;
                if (downloadedId == -1) downloadedId = existing.id();
            } else if (db.requeue(existing.id(), mode, extras, selection)) {
                id = existing.id();
            } else {
                queued++;
            }
            if (id != -1 && first == -1) first = id;
        }
        return new Result(first, downloadedId, queued, downloaded, links.size());
    }

    /** Starts the download service; false when Android does not allow it right now. */
    static boolean start(Context context) {
        try {
            context.startForegroundService(new Intent(context, QueueService.class));
            return true;
        } catch (IllegalStateException | SecurityException exception) {
            return false;
        }
    }
}
