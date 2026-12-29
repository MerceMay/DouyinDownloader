package com.mercemay.douyindownloader;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class HistoryExport {
    private static final int CSV = 61;
    private static final int JSON = 62;
    private static final int LOG = 63;
    private static final int IMPORT = 71;
    private static final int VERSION = 1;

    /** Saves the diagnostic log, see {@link AppLog}. */
    static void chooseLog(Activity activity) {
        if (!AppLog.file(activity).isFile()) {
            Toast.makeText(activity, "暂无日志", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "DouyinDownloader.log");
        try {
            activity.startActivityForResult(file, LOG);
        } catch (android.content.ActivityNotFoundException exception) {
            Toast.makeText(activity, "系统没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** Asks where to save the records; {@link #write} fills the file in. */
    static void pick(Activity activity, boolean csv) {
        Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(csv ? "text/csv" : "application/json")
                .putExtra(Intent.EXTRA_TITLE, csv ? "抖音下载记录.csv" : "抖音下载记录.json");
        try {
            activity.startActivityForResult(file, csv ? CSV : JSON);
        } catch (android.content.ActivityNotFoundException exception) {
            Toast.makeText(activity, "系统没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    static void pickImport(Activity activity) {
        Intent file = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/csv",
                        "text/comma-separated-values", "application/octet-stream"});
        try {
            activity.startActivityForResult(file, IMPORT);
        } catch (android.content.ActivityNotFoundException exception) {
            Toast.makeText(activity, "系统没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private static void read(Activity activity, Uri uri) {
        new Thread(() -> {
            String message;
            try (var input = activity.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                byte[] bytes = input.readNBytes(50_000_001);
                if (bytes.length > 50_000_000) throw new IOException();
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.startsWith("\uFEFF")) text = text.substring(1);
                boolean json = text.stripLeading().startsWith("{") || text.stripLeading().startsWith("[");
                int[] result = QueueDb.get(activity).importRecords(json ? fromJson(text) : fromCsv(text),
                        StorageTarget.root(activity).getPath());
                message = "导入 " + result[0] + " 条记录" + (result[1] > 0 ? "，跳过 " + result[1] + " 条已有或无效的" : "");
            } catch (IOException | org.json.JSONException | RuntimeException exception) {
                message = "导入失败，请选择本软件导出的 CSV 或 JSON 文件";
            }
            String result = message;
            activity.runOnUiThread(() -> {
                Toast.makeText(activity, result, Toast.LENGTH_LONG).show();
                if (activity instanceof MainActivity main) main.reloadQueue();
            });
        }, "history-import").start();
    }

    static void write(Activity activity, int request, Uri uri) {
        if (request == IMPORT && uri != null) {
            read(activity, uri);
            return;
        }
        if (uri == null || request != CSV && request != JSON && request != LOG) return;
        new Thread(() -> {
            String message;
            try (var output = activity.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException();
                if (request == LOG) {
                    output.write(AppLog.report(activity).getBytes(StandardCharsets.UTF_8));
                    activity.runOnUiThread(() -> Toast.makeText(activity, "日志已导出", Toast.LENGTH_SHORT).show());
                    return;
                }
                List<QueueDb.Task> tasks = QueueDb.get(activity).tasks();
                String root = StorageTarget.root(activity).getPath();
                String text = request == CSV ? csv(tasks, root) : json(tasks, root);
                output.write(text.getBytes(StandardCharsets.UTF_8));
                message = "下载记录已导出";
            } catch (IOException | org.json.JSONException | SecurityException exception) {
                message = "下载记录导出失败";
            }
            String result = message;
            activity.runOnUiThread(() -> Toast.makeText(activity, result, Toast.LENGTH_SHORT).show());
        }, "history-export").start();
    }

    /** The columns of an exported record, the same in CSV and JSON. "root" is the save folder they were saved under. */
    private static final String[] FIELDS = {"url", "work_id", "title", "author", "author_id", "state", "note", "mode",
            "extras", "selection", "duration_ms", "image_count", "live_count", "video_count", "finished_at",
            "result_uri", "files", "root"};

    /** Column names of the CSV and JSON written before 0.15.0, and what they are called now. */
    private static final Map<String, String> OLD_NAMES = Map.of("标题", "title", "作者", "author", "链接", "url",
            "状态", "state", "画质", "mode", "详情", "note", "status", "state", "download_mode", "mode",
            "details", "note");

    private static String[] values(QueueDb.Task task, String root) {
        return new String[]{task.url(), task.workId(), task.title(), task.author(), task.authorId(), task.state(),
                task.note(), task.mode().key, Integer.toString(task.extras()), task.selection(),
                Long.toString(task.durationMs()), Integer.toString(task.imageCount()),
                Integer.toString(task.liveCount()), Integer.toString(task.videoCount()),
                Long.toString(task.finishedAt()), task.resultUri(), task.files(), root};
    }

    private static String csv(List<QueueDb.Task> tasks, String root) {
        StringBuilder out = new StringBuilder("\uFEFF").append(String.join(",", FIELDS)).append("\r\n");
        for (var task : tasks) {
            String[] values = values(task, root);
            for (int i = 0; i < values.length; i++) out.append(i == 0 ? "" : ",").append(cell(values[i]));
            out.append("\r\n");
        }
        return out.toString();
    }

    /** Spreadsheets run a cell that starts like a formula, so it gets a quote mark that {@link #plain} removes. */
    private static boolean guarded(String value) {
        String trimmed = value.stripLeading();
        return !trimmed.isEmpty() && "=+-@'".indexOf(trimmed.charAt(0)) >= 0;
    }

    private static String cell(String value) {
        if (guarded(value)) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String plain(String value) {
        return value.startsWith("'") && guarded(value.substring(1)) ? value.substring(1) : value;
    }

    private static String json(List<QueueDb.Task> tasks, String root) throws org.json.JSONException {
        JSONArray data = new JSONArray();
        for (var task : tasks) {
            String[] values = values(task, root);
            var record = new JSONObject();
            for (int i = 0; i < FIELDS.length; i++) record.put(FIELDS[i], values[i]);
            data.put(record);
        }
        return new JSONObject().put("version", VERSION).put("records", data).toString(2);
    }

    private static List<Map<String, String>> fromJson(String text) throws org.json.JSONException {
        String body = text.stripLeading();
        JSONArray data = body.startsWith("[") ? new JSONArray(body) : new JSONObject(body).getJSONArray("records");
        var records = new ArrayList<Map<String, String>>();
        for (int i = 0; i < data.length(); i++) {
            JSONObject item = data.getJSONObject(i);
            var record = new HashMap<String, String>();
            for (String field : FIELDS) record.put(field, item.optString(field, ""));
            // Exports made before 0.15.0 named some fields differently.
            for (var old : OLD_NAMES.entrySet()) {
                if (item.has(old.getKey())) record.put(old.getValue(), item.optString(old.getKey(), ""));
            }
            records.add(record);
        }
        return records;
    }

    /** Reads quoted cells, which may hold commas, quotes and line breaks. The first row names the columns. */
    private static List<Map<String, String>> fromCsv(String text) throws IOException {
        var rows = new ArrayList<List<String>>();
        var row = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') cell.append(text.charAt(++i));
                else quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == ',' || c == '\n') {
                row.add(plain(cell.toString()));
                cell.setLength(0);
                if (c == '\n') {
                    rows.add(row);
                    row = new ArrayList<>();
                }
            } else if (c != '\r') cell.append(c);
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(plain(cell.toString()));
            rows.add(row);
        }
        if (!rows.isEmpty()) rows.get(0).replaceAll(name -> OLD_NAMES.getOrDefault(name, name));
        if (rows.isEmpty() || !rows.get(0).contains("url")) throw new IOException("不是导出的记录");
        var records = new ArrayList<Map<String, String>>();
        for (var values : rows.subList(1, rows.size())) {
            var record = new HashMap<String, String>();
            for (int i = 0; i < values.size() && i < rows.get(0).size(); i++) record.put(rows.get(0).get(i), values.get(i));
            records.add(record);
        }
        return records;
    }

    private HistoryExport() {}
}
