package com.mercemay.douyindownloader;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class HistoryExport {
    private static final int CSV = 61;
    private static final int JSON = 62;
    private static final int LOG = 63;

    /** Saves files/error.log, the failure and fallback report written by the download service. */
    static void chooseLog(Activity activity) {
        if (!new java.io.File(activity.getFilesDir(), "error.log").isFile()) {
            Toast.makeText(activity, "暂无日志", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "DouyinDownloader-error.log");
        try {
            activity.startActivityForResult(file, LOG);
        } catch (android.content.ActivityNotFoundException exception) {
            Toast.makeText(activity, "系统没有可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    static void choose(Activity activity) {
        new MaterialAlertDialogBuilder(activity).setTitle("导出下载记录")
                .setItems(new String[]{"CSV 表格", "JSON 文件"}, (dialog, index) -> {
                    boolean csv = index == 0;
                    Intent file = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(csv ? "text/csv" : "application/json")
                            .putExtra(Intent.EXTRA_TITLE, csv ? "抖音下载记录.csv" : "抖音下载记录.json");
                    try {
                        activity.startActivityForResult(file, csv ? CSV : JSON);
                    } catch (android.content.ActivityNotFoundException exception) {
                        Toast.makeText(activity, "系统没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    static void write(Activity activity, int request, Uri uri) {
        if (uri == null || request != CSV && request != JSON && request != LOG) return;
        new Thread(() -> {
            String message;
            try (var output = activity.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException();
                if (request == LOG) {
                    output.write(java.nio.file.Files.readAllBytes(new java.io.File(activity.getFilesDir(), "error.log").toPath()));
                    activity.runOnUiThread(() -> Toast.makeText(activity, "日志已导出", Toast.LENGTH_SHORT).show());
                    return;
                }
                List<QueueDb.Task> tasks = QueueDb.get(activity).tasks();
                String text = request == CSV ? csv(tasks) : json(tasks);
                output.write(text.getBytes(StandardCharsets.UTF_8));
                message = "下载记录已导出";
            } catch (IOException | org.json.JSONException | SecurityException exception) {
                message = "下载记录导出失败";
            }
            String result = message;
            activity.runOnUiThread(() -> Toast.makeText(activity, result, Toast.LENGTH_SHORT).show());
        }, "history-export").start();
    }

    private static String csv(List<QueueDb.Task> tasks) {
        StringBuilder out = new StringBuilder("\uFEFF标题,作者,链接,状态,画质,详情\r\n");
        for (var task : tasks) {
            out.append(String.join(",", cell(task.title()), cell(task.author()), cell(task.url()),
                    cell(task.state()), cell(task.mode().key), cell(task.note()))).append("\r\n");
        }
        return out.toString();
    }

    private static String cell(String value) {
        String trimmed = value.stripLeading();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String json(List<QueueDb.Task> tasks) throws org.json.JSONException {
        JSONArray data = new JSONArray();
        for (var task : tasks) data.put(new JSONObject().put("title", task.title()).put("author", task.author())
                .put("url", task.url()).put("status", task.state()).put("download_mode", task.mode().key)
                .put("details", task.note()));
        return data.toString(2);
    }

    private HistoryExport() {}
}
