package com.mercemay.douyindownloader;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Checks GitHub Releases for a newer Douyin Downloader and offers the APK. */
final class Updates {
    private static final String LATEST = "https://api.github.com/repos/MerceMay/DouyinDownloader/releases/latest";
    private static final String PAGE = "https://github.com/MerceMay/DouyinDownloader/releases/latest";
    static final String SOURCE = "https://github.com/MerceMay/DouyinDownloader";
    static final String AUTHOR = "https://github.com/MerceMay";
    private static final String CHECKED = "update_checked";
    private static final long DAY = 24L * 60 * 60 * 1000;

    record Release(String version, String notes, String apk) {}

    private Updates() {}

    static String current(MainActivity activity) {
        try {
            return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException exception) {
            return "0";
        }
    }

    /** On launch, at most once a day; stays quiet unless a newer version exists. */
    static void checkDaily(MainActivity activity) {
        var prefs = QueuePreferences.prefs(activity);
        long now = System.currentTimeMillis();
        if (now - prefs.getLong(CHECKED, 0) < DAY) return;
        prefs.edit().putLong(CHECKED, now).apply();
        check(activity, false);
    }

    /** From settings: always reports the result. */
    static void check(MainActivity activity, boolean manual) {
        if (manual) Toast.makeText(activity, "正在检查更新", Toast.LENGTH_SHORT).show();
        var network = DownloadNetwork.read(activity);
        new Thread(() -> {
            Release release;
            try {
                release = fetch(network);
            } catch (IOException | JSONException | IllegalArgumentException exception) {
                release = null;
            }
            Release found = release;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (found == null) {
                    if (manual) Toast.makeText(activity, "无法连接 GitHub，请稍后重试", Toast.LENGTH_SHORT).show();
                } else if (newer(found.version(), current(activity))) {
                    offer(activity, found);
                } else if (manual) {
                    Toast.makeText(activity, "已是最新版本 " + current(activity), Toast.LENGTH_SHORT).show();
                }
            });
        }, "update-check").start();
    }

    private static Release fetch(DownloadNetwork network) throws IOException, JSONException {
        Proxy proxy = DownloadNetwork.parseProxy(network.proxy());
        URL url = new URL(LATEST);
        var connection = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
        try {
            connection.setConnectTimeout(network.timeout() * 1000);
            connection.setReadTimeout(network.timeout() * 1000);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + connection.getResponseCode());
            }
            byte[] body;
            try (var input = connection.getInputStream()) {
                body = input.readNBytes(512 * 1024);
            }
            JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));
            String apk = "";
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                if (asset.optString("name").endsWith(".apk")) apk = asset.optString("browser_download_url");
            }
            return new Release(json.getString("tag_name").replaceFirst("^v", ""), json.optString("body"), apk);
        } finally {
            connection.disconnect();
        }
    }

    /** Compares dotted versions numerically: 0.10.0 is newer than 0.9.3. */
    static boolean newer(String candidate, String installed) {
        String[] a = candidate.split("\\.");
        String[] b = installed.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? number(a[i]) : 0;
            int y = i < b.length ? number(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int number(String part) {
        String digits = part.replaceAll("\\D.*$", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    private static void offer(MainActivity activity, Release release) {
        String notes = release.notes().replaceAll("(?m)^SHA-256:.*$", "").strip();
        new MaterialAlertDialogBuilder(activity).setTitle("新版本 " + release.version())
                .setMessage(notes.isEmpty() ? "当前版本 " + current(activity) : notes)
                .setNegativeButton("以后再说", null)
                .setPositiveButton("下载", (dialog, which) -> open(activity,
                        release.apk().isEmpty() ? PAGE : release.apk()))
                .show();
    }

    private static void open(MainActivity activity, String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException exception) {
            Toast.makeText(activity, "手机上没有浏览器", Toast.LENGTH_SHORT).show();
        }
    }
}
