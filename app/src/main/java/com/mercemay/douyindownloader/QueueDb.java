package com.mercemay.douyindownloader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

final class QueueDb extends SQLiteOpenHelper {
    static final String QUEUED = "queued";
    // Preserve the stored state value so in-flight tasks can resume after upgrading.
    static final String RESOLVING = "server";
    static final String SAVING = "saving";
    static final String PAUSED = "paused";
    static final String FINISHED = "finished";
    static final String FAILED = "failed";
    static final String CANCELED = "canceled";
    private static final String ACTIVE = "state IN ('queued','server','saving')";
    private static QueueDb shared;

    static synchronized QueueDb get(Context context) {
        if (shared == null) shared = new QueueDb(context.getApplicationContext());
        return shared;
    }

    private QueueDb(Context context) {
        super(context, "download-queue.db", null, 11);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("""
                CREATE TABLE tasks (
                    id INTEGER PRIMARY KEY, url TEXT NOT NULL, state TEXT NOT NULL,
                    note TEXT NOT NULL DEFAULT '', title TEXT NOT NULL DEFAULT '', mode TEXT NOT NULL DEFAULT 'original',
                    progress INTEGER NOT NULL DEFAULT -1, extras INTEGER NOT NULL DEFAULT 0,
                    author TEXT NOT NULL DEFAULT '', result_uri TEXT NOT NULL DEFAULT '',
                    done_bytes INTEGER NOT NULL DEFAULT 0, total_bytes INTEGER NOT NULL DEFAULT 0,
                    speed INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0,
                    image_count INTEGER NOT NULL DEFAULT 0, work_id TEXT NOT NULL DEFAULT '',
                    live_count INTEGER NOT NULL DEFAULT 0, video_count INTEGER NOT NULL DEFAULT 0,
                    selection TEXT NOT NULL DEFAULT '', finished_at INTEGER NOT NULL DEFAULT 0,
                    files TEXT NOT NULL DEFAULT '', author_id TEXT NOT NULL DEFAULT ''
                )
                """);
        createActiveIndex(db);
        createOriginalAssets(db);
    }

    private static void createActiveIndex(SQLiteDatabase db) {
        db.execSQL("""
                CREATE UNIQUE INDEX one_active_url ON tasks(url)
                WHERE state IN ('queued','server','saving','paused')
                """);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from < 2 && to >= 2) {
            // Download records created by the VPS version have no original-source verification.
            createOriginalAssets(db);
        }
        if (from < 3 && to >= 3) db.execSQL("ALTER TABLE tasks ADD COLUMN title TEXT NOT NULL DEFAULT ''");
        if (from < 4 && to >= 4) db.execSQL("ALTER TABLE tasks ADD COLUMN mode TEXT NOT NULL DEFAULT 'original'");
        if (from < 5 && to >= 5) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN extras INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE tasks ADD COLUMN author TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE tasks ADD COLUMN result_uri TEXT NOT NULL DEFAULT ''");
            db.execSQL("DROP INDEX one_active_url");
            createActiveIndex(db);
        }
        if (from < 6 && to >= 6) {
            for (String column : new String[]{"done_bytes", "total_bytes", "speed", "duration_ms", "image_count"}) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN " + column + " INTEGER NOT NULL DEFAULT 0");
            }
        }
        if (from < 7 && to >= 7) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN work_id TEXT NOT NULL DEFAULT ''");
            fillWorkIds(db);
            mergeDuplicates(db);
        }
        if (from < 8 && to >= 8) db.execSQL("ALTER TABLE tasks ADD COLUMN live_count INTEGER NOT NULL DEFAULT 0");
        if (from < 9 && to >= 9) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN video_count INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE tasks ADD COLUMN selection TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE tasks ADD COLUMN finished_at INTEGER NOT NULL DEFAULT 0");
            moveSelectionOutOfExtras(db);
        }
        if (from < 10 && to >= 10) db.execSQL("ALTER TABLE tasks ADD COLUMN files TEXT NOT NULL DEFAULT ''");
        if (from < 11 && to >= 11) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN author_id TEXT NOT NULL DEFAULT ''");
            fillAuthorIds(db);
        }
    }

    /**
     * Up to v8 the picked gallery frames were bits 5..30 of {@code extras}. They now live in {@code selection}
     * ("1,3,4", 1-based), which frees those bits for the 实况 save choice and lifts the 26-frame limit.
     */
    private static void moveSelectionOutOfExtras(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT id, extras FROM tasks", null)) {
            while (cursor.moveToNext()) {
                int extras = cursor.getInt(1);
                ContentValues value = new ContentValues();
                if ((extras & WorkFiles.SELECT_MEDIA) != 0) {
                    var picked = new java.util.StringJoiner(",");
                    for (int i = 0; i < 26; i++) if ((extras & (1 << (5 + i))) != 0) picked.add(Integer.toString(i + 1));
                    value.put("selection", picked.toString());
                }
                value.put("extras", extras & 31);
                db.update("tasks", value, "id = ?", new String[]{Long.toString(cursor.getLong(0))});
            }
        }
    }

    private static void fillWorkIds(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT id, url FROM tasks", null)) {
            while (cursor.moveToNext()) {
                String work = DouyinSource.workId(cursor.getString(1));
                if (work.isEmpty()) continue;
                ContentValues value = new ContentValues();
                value.put("work_id", work);
                db.update("tasks", value, "id = ?", new String[]{Long.toString(cursor.getLong(0))});
            }
        }
    }

    /**
     * Keeps one record per work (or per link when the work is unknown): an unfinished task first,
     * then the newest finished one, then the newest record. Saved files are not touched.
     */
    private static void mergeDuplicates(SQLiteDatabase db) {
        // Android 10 ships SQLite 3.22 without window functions, so rank in Java.
        var seen = new java.util.HashSet<String>();
        var drop = new ArrayList<String>();
        try (Cursor cursor = db.rawQuery("SELECT id, url, work_id FROM tasks ORDER BY CASE WHEN state IN "
                + "('queued','server','saving','paused') THEN 0 WHEN state = 'finished' THEN 1 ELSE 2 END, id DESC", null)) {
            while (cursor.moveToNext()) {
                String work = cursor.getString(2);
                String key = work.isEmpty() ? "url:" + cursor.getString(1) : work;
                if (!seen.add(key)) drop.add(Long.toString(cursor.getLong(0)));
            }
        }
        for (String id : drop) db.delete("tasks", "id = ?", new String[]{id});
    }

    private static void createOriginalAssets(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE original_assets (name TEXT PRIMARY KEY, uri TEXT NOT NULL, "
                + "published INTEGER NOT NULL DEFAULT 0)");
    }

    record Task(long id, String url, String state, String note, int progress, String title, DownloadMode mode,
                int extras, String author, String resultUri, long doneBytes, long totalBytes, long speed,
                long durationMs, int imageCount, String workId, int liveCount, int videoCount, String selection,
                long finishedAt, String files, String authorId) {
        boolean active() {
            return QUEUED.equals(state) || RESOLVING.equals(state) || SAVING.equals(state);
        }

        boolean pending() { return active() || PAUSED.equals(state); }

        /** Frames that are neither 实况 nor video. */
        int stillCount() { return Math.max(0, imageCount - liveCount - videoCount); }

        boolean gallery() { return imageCount > 0; }

        /** The full work link once the work is known: unlike a short share link it does not expire. */
        String link() {
            return workId.isEmpty() ? url : "https://www.douyin.com/" + (gallery() ? "note/" : "video/") + workId;
        }
    }

    /** Returns the new task id, or -1 when the link already has an unfinished task. */
    long add(String url, String workId, DownloadMode mode, int extras, String selection) {
        ContentValues value = new ContentValues();
        value.put("url", url);
        value.put("work_id", workId);
        value.put("state", QUEUED);
        value.put("mode", mode.key);
        value.put("extras", extras);
        value.put("selection", selection);
        return getWritableDatabase().insertWithOnConflict("tasks", null, value, SQLiteDatabase.CONFLICT_IGNORE);
    }

    /** The existing record for a link or work: unfinished first, then finished, then the newest other record. */
    Task find(String url, String workId) {
        String where = workId.isEmpty() ? "url = ?" : "(url = ? OR work_id = ?)";
        String[] args = workId.isEmpty() ? new String[]{url} : new String[]{url, workId};
        List<Task> found = list(where, args, "CASE WHEN " + ACTIVE + " OR state = 'paused' THEN 0 "
                + "WHEN state = 'finished' THEN 1 ELSE 2 END, id DESC", "1");
        return found.isEmpty() ? null : found.get(0);
    }

    /** Runs an existing record again with new settings instead of adding a second record for the same work. */
    boolean requeue(long id, DownloadMode mode, int extras, String selection) {
        ContentValues value = new ContentValues();
        value.put("state", QUEUED);
        value.put("mode", mode.key);
        value.put("extras", extras);
        value.put("selection", selection);
        value.put("note", "");
        value.put("progress", -1);
        value.put("done_bytes", 0);
        value.put("speed", 0);
        // Records saved before the time was stored still count as downloaded once.
        getWritableDatabase().execSQL("UPDATE tasks SET finished_at = 1 WHERE id = ? AND state = 'finished' "
                + "AND finished_at = 0", new Object[]{id});
        return getWritableDatabase().updateWithOnConflict("tasks", value,
                "id = ? AND state IN ('finished','failed','canceled')", new String[]{Long.toString(id)},
                SQLiteDatabase.CONFLICT_IGNORE) == 1;
    }

    /**
     * Records which work a task resolved to. A short link can turn out to be a work that is already
     * in the queue: then this task is dropped and false is returned. Older finished or failed records
     * of the same work are removed, so each work keeps one record.
     */
    boolean claimWork(long id, String workId) {
        SQLiteDatabase db = getWritableDatabase();
        String[] args = {workId, Long.toString(id)};
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM tasks WHERE work_id = ? AND id != ? AND ("
                + ACTIVE + " OR state = 'paused')", args)) {
            if (cursor.moveToFirst()) {
                db.delete("tasks", "id = ?", new String[]{Long.toString(id)});
                return false;
            }
        }
        ContentValues value = new ContentValues();
        value.put("work_id", workId);
        db.update("tasks", value, "id = ?", new String[]{Long.toString(id)});
        db.delete("tasks", "work_id = ? AND id != ? AND NOT (" + ACTIVE + " OR state = 'paused')", args);
        return true;
    }

    /** A finished record of this work other than {@code exceptId}, or null. */
    Task finishedOf(String workId, long exceptId) {
        List<Task> found = list("work_id = ? AND id != ? AND state = 'finished'",
                new String[]{workId, Long.toString(exceptId)}, "id DESC", "1");
        return found.isEmpty() ? null : found.get(0);
    }

    /** Removes a task that turned out to repeat a work that is already saved. */
    void discard(long id) {
        getWritableDatabase().delete("tasks", "id = ?", new String[]{Long.toString(id)});
    }

    Task task(long id) {
        List<Task> found = list("id = ?", new String[]{Long.toString(id)}, null, "1");
        return found.isEmpty() ? null : found.get(0);
    }

    List<Task> tasks() {
        String pending = "(" + ACTIVE + " OR state = 'paused')";
        // Waiting downloads first, then failures that were never saved, then everything by its latest download.
        // A work being downloaded again keeps its place until it finishes, then moves up.
        String waiting = "(" + pending + " AND finished_at = 0)";
        String failed = "(state IN ('failed','canceled') AND finished_at = 0)";
        return list(null, "CASE WHEN " + waiting + " THEN 0 WHEN " + failed + " THEN 1 ELSE 2 END, "
                + "CASE WHEN " + waiting + " THEN id END, "
                + "CASE WHEN finished_at > 1 THEN finished_at ELSE 0 END DESC, id DESC", null);
    }

    Task next() {
        List<Task> active = list(ACTIVE, null, "id ASC", "1");
        return active.isEmpty() ? null : active.get(0);
    }

    private List<Task> list(String where, String sort, String limit) {
        return list(where, null, sort, limit);
    }

    private List<Task> list(String where, String[] args, String sort, String limit) {
        List<Task> tasks = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("tasks",
                new String[]{"id", "url", "state", "note", "progress", "title", "mode", "extras", "author", "result_uri",
                        "done_bytes", "total_bytes", "speed", "duration_ms", "image_count", "work_id", "live_count",
                        "video_count", "selection", "finished_at", "files", "author_id"},
                where, args, null, null, sort, limit)) {
            while (cursor.moveToNext()) tasks.add(new Task(cursor.getLong(0), cursor.getString(1), cursor.getString(2),
                    cursor.getString(3), cursor.getInt(4), cursor.getString(5), DownloadMode.read(cursor.getString(6)),
                    cursor.getInt(7), cursor.getString(8), cursor.getString(9), cursor.getLong(10), cursor.getLong(11),
                    cursor.getLong(12), cursor.getLong(13), cursor.getInt(14), cursor.getString(15), cursor.getInt(16),
                    cursor.getInt(17), cursor.getString(18), cursor.getLong(19), cursor.getString(20), cursor.getString(21)));
        }
        return tasks;
    }

    boolean isActive(long id) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT 1 FROM tasks WHERE id = ? AND " + ACTIVE, new String[]{Long.toString(id)})) {
            return cursor.moveToFirst();
        }
    }

    void status(long id, String state, String note, int progress) {
        ContentValues value = new ContentValues();
        value.put("state", state);
        value.put("note", note);
        value.put("progress", progress);
        value.put("speed", 0);
        if (FINISHED.equals(state)) value.put("finished_at", System.currentTimeMillis());
        updateActive(id, value);
    }

    /** Byte-level progress of the file being saved; speed is in bytes per second. */
    void transfer(long id, String note, int progress, long done, long total, long speed) {
        ContentValues value = new ContentValues();
        value.put("state", SAVING);
        value.put("note", note);
        value.put("progress", progress);
        value.put("done_bytes", done);
        value.put("total_bytes", total);
        value.put("speed", speed);
        updateActive(id, value);
    }

    void setWork(long id, String title, String author, String authorId, long durationMs, int imageCount, int liveCount, int videoCount) {
        ContentValues value = new ContentValues();
        value.put("title", title);
        value.put("author", author);
        value.put("author_id", authorId);
        value.put("duration_ms", durationMs);
        value.put("image_count", imageCount);
        value.put("live_count", liveCount);
        value.put("video_count", videoCount);
        updateActive(id, value);
    }

    /** {@code uri} is the main file; {@code files} lists every saved file of the work. */
    void setResult(long id, String uri, java.util.Collection<String> files) {
        ContentValues value = new ContentValues();
        value.put("result_uri", uri);
        value.put("files", String.join("\n", files));
        updateActive(id, value);
    }

    private void updateActive(long id, ContentValues value) {
        getWritableDatabase().update("tasks", value, "id = ? AND " + ACTIVE, new String[]{Long.toString(id)});
    }

    boolean retry(long id) {
        ContentValues value = new ContentValues();
        value.put("state", QUEUED);
        value.put("note", "");
        value.put("progress", -1);
        value.put("done_bytes", 0);
        return getWritableDatabase().updateWithOnConflict("tasks", value, "id = ? AND state IN ('failed','paused','canceled')",
                new String[]{Long.toString(id)}, SQLiteDatabase.CONFLICT_IGNORE) == 1;
    }

    void cancel(long id) {
        // Cancelling the re-download of a saved work leaves it saved: the earlier files are still there.
        getWritableDatabase().execSQL("UPDATE tasks SET state = 'finished', note = '', progress = 100 "
                + "WHERE id = ? AND finished_at > 0 AND (" + ACTIVE + " OR state = 'paused')", new Object[]{id});
        ContentValues value = new ContentValues();
        value.put("state", CANCELED);
        value.put("note", "已取消");
        value.put("progress", -1);
        getWritableDatabase().update("tasks", value, "id = ? AND (" + ACTIVE + " OR state = 'paused')",
                new String[]{Long.toString(id)});
    }

    void pause(long id) { status(id, PAUSED, "已暂停", -1); }

    /** Updates what a record points at after the user deleted one of its files. */
    void setSaved(long id, String main, java.util.Collection<String> files) {
        ContentValues value = new ContentValues();
        value.put("result_uri", main);
        value.put("files", String.join("\n", files));
        getWritableDatabase().update("tasks", value, "id = ?", new String[]{Long.toString(id)});
    }

    /** Files already sorted into "author/work" folders tell the author id of records made before it was stored. */
    private static void fillAuthorIds(SQLiteDatabase db) {
        var folder = java.util.regex.Pattern.compile("(?:.*_)?(\\d{6,})");
        try (Cursor cursor = db.rawQuery("SELECT id, work_id, result_uri FROM tasks", null)) {
            while (cursor.moveToNext()) {
                var parts = android.net.Uri.parse(cursor.getString(2)).getPathSegments();
                if (parts.size() < 3 || cursor.getString(1).isEmpty()
                        || !parts.get(parts.size() - 2).endsWith(cursor.getString(1))) continue;
                var match = folder.matcher(parts.get(parts.size() - 3));
                if (!match.matches()) continue;
                ContentValues value = new ContentValues();
                value.put("author_id", match.group(1));
                db.update("tasks", value, "id = ?", new String[]{cursor.getString(0)});
            }
        }
    }

    void deleteRecord(long id) {
        getWritableDatabase().delete("tasks", "id = ? AND NOT (" + ACTIVE + " OR state = 'paused')",
                new String[]{Long.toString(id)});
    }

    record StoredAsset(String uri, boolean published) {}

    StoredAsset storedAsset(String name) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT uri, published FROM original_assets WHERE name = ?", new String[]{name})) {
            return cursor.moveToFirst() ? new StoredAsset(cursor.getString(0), cursor.getInt(1) != 0) : null;
        }
    }

    void saveAssetUri(String name, String uri) {
        ContentValues value = new ContentValues();
        value.put("name", name);
        value.put("uri", uri);
        getWritableDatabase().insertWithOnConflict("original_assets", null, value, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Follows a moved file: its saved-asset entry, keyed by the folder it is in, points at the new place. */
    void moveAsset(String from, String to, String oldFolder, String newFolder) {
        var moved = new java.util.HashMap<String, String>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT name FROM original_assets WHERE uri = ?", new String[]{from})) {
            while (cursor.moveToNext()) {
                String name = cursor.getString(0);
                moved.put(name, name.endsWith(":" + oldFolder)
                        ? name.substring(0, name.length() - oldFolder.length()) + newFolder : name);
            }
        }
        for (var entry : moved.entrySet()) {
            forgetAssetUri(entry.getKey());
            saveAssetUri(entry.getValue(), to);
            markPublished(entry.getValue());
        }
    }

    /**
     * Adds exported records that are not here yet; returns how many were added and skipped. Saved paths under the
     * exporting save folder are moved under {@code root} when the file is not at its old place.
     */
    int[] importRecords(List<java.util.Map<String, String>> records, String root) {
        SQLiteDatabase db = getWritableDatabase();
        int added = 0;
        int skipped = 0;
        db.beginTransaction();
        try {
            for (var record : records) {
                String url = record.getOrDefault("url", "");
                String workId = record.getOrDefault("work_id", "");
                if (url.isEmpty() || find(url, workId) != null) {
                    skipped++;
                    continue;
                }
                String state = record.getOrDefault("state", "");
                // Nothing starts downloading just because it was imported.
                if (!java.util.Set.of("finished", "failed", "canceled", "paused").contains(state)) state = PAUSED;
                ContentValues value = new ContentValues();
                value.put("url", url);
                value.put("state", state);
                for (String field : new String[]{"work_id", "title", "author", "author_id", "note", "selection"}) {
                    value.put(field, record.getOrDefault(field, ""));
                }
                value.put("mode", DownloadMode.read(record.getOrDefault("mode", "")).key);
                for (String field : new String[]{"extras", "duration_ms", "image_count", "live_count", "video_count",
                        "finished_at"}) {
                    value.put(field, number(record.get(field)));
                }
                String from = record.getOrDefault("root", "");
                value.put("result_uri", relocate(record.getOrDefault("result_uri", ""), from, root));
                var files = new java.util.ArrayList<String>();
                for (String link : record.getOrDefault("files", "").split("\n")) {
                    if (!link.isEmpty()) files.add(relocate(link, from, root));
                }
                value.put("files", String.join("\n", files));
                if (db.insertWithOnConflict("tasks", null, value, SQLiteDatabase.CONFLICT_IGNORE) == -1) skipped++;
                else added++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return new int[]{added, skipped};
    }

    private static long number(String value) {
        try {
            return value == null || value.isEmpty() ? 0 : Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private static String relocate(String link, String from, String to) {
        android.net.Uri uri = android.net.Uri.parse(link);
        String path = uri.getPath();
        if (!"file".equals(uri.getScheme()) || path == null || from.isEmpty() || from.equals(to)
                || new java.io.File(path).isFile() || !path.startsWith(from + "/")) return link;
        return android.net.Uri.fromFile(new java.io.File(to + path.substring(from.length()))).toString();
    }

    void forgetAssetUri(String name) {
        getWritableDatabase().delete("original_assets", "name = ?", new String[]{name});
    }

    void markPublished(String name) {
        ContentValues value = new ContentValues();
        value.put("published", 1);
        getWritableDatabase().update("original_assets", value, "name = ?", new String[]{name});
    }
}
