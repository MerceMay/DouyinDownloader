package com.mercemay.douyindownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The diagnostic log users attach to issues. Entries are kept for {@link #DAYS} days and at most
 * {@link #LIMIT} characters, and never contain cookies or the query part of an address.
 */
final class AppLog {
    static final int DAYS = 7;
    static final int LIMIT = 200 * 1024;
    private static final int TRACE_LINES = 6;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern ENTRY = Pattern.compile("(?m)^\\[(\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d)] ");
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>]+");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)\\b(sessionid(_ss)?|sid_tt|sid_guard|uid_tt(_ss)?|passport_csrf_token|ttwid|msToken|odin_tt)=[^;\\s]+");

    private AppLog() {}

    static File file(Context context) {
        return new File(context.getFilesDir(), "app.log");
    }

    static synchronized void add(Context context, String level, String workId, String message, Throwable error) {
        var text = new StringBuilder("[").append(LocalDateTime.now().format(STAMP)).append("] ").append(level);
        if (workId != null && !workId.isEmpty()) text.append(" work=").append(workId);
        text.append(' ').append(message).append('\n');
        if (error != null) {
            String[] trace = android.util.Log.getStackTraceString(error).split("\n");
            for (int i = 0; i < Math.min(TRACE_LINES, trace.length); i++) text.append(trace[i]).append('\n');
        }
        String entry = clean(text.toString());
        android.util.Log.w("DouyinDownloader", entry);
        File file = file(context);
        try {
            String old = file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
            Files.write(file.toPath(), trim(old + entry, LocalDateTime.now()).getBytes(StandardCharsets.UTF_8));
            new File(context.getFilesDir(), "error.log").delete(); // Unbounded log of earlier versions.
        } catch (IOException ignored) {
            // The log is best effort.
        }
    }

    /** Drops entries older than the retention period, then the oldest ones until the size limit holds. */
    static String trim(String log, LocalDateTime now) {
        List<Integer> starts = new ArrayList<>();
        Matcher match = ENTRY.matcher(log);
        String oldest = now.minusDays(DAYS).format(STAMP);
        while (match.find()) if (match.group(1).compareTo(oldest) >= 0) starts.add(match.start());
        if (starts.isEmpty()) return "";
        for (int start : starts) if (log.length() - start <= LIMIT) return log.substring(start);
        return log.substring(log.length() - LIMIT);
    }

    /** Removes cookies, and cuts addresses down to the host; work pages and share links keep their path. */
    static String clean(String text) {
        Matcher match = URL.matcher(SECRET.matcher(text).replaceAll("$1=***"));
        var out = new StringBuffer();
        while (match.find()) {
            String url = match.group();
            int path = url.indexOf('/', url.indexOf("//") + 2);
            String kept = path < 0 ? url : url.substring(0, path);
            if (url.matches("https://(www\\.douyin\\.com/(video|note)/\\d+|v\\.douyin\\.com/).*")) kept = url.split("\\?")[0];
            match.appendReplacement(out, Matcher.quoteReplacement(kept));
        }
        match.appendTail(out);
        return out.toString();
    }

    /** What gets exported: the app and device, the settings that change behaviour, then the entries. */
    static String report(Context context) throws IOException {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        String version;
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException exception) {
            version = "?";
        }
        String header = "Douyin Downloader " + version + "\nAndroid " + Build.VERSION.RELEASE + " (API "
                + Build.VERSION.SDK_INT + "), " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nquality=" + QueuePreferences.defaultMode(context).key
                + " prefer_sharper=" + prefs.getBoolean("prefer_sharper", true)
                + " timeout=" + prefs.getInt("request_timeout", 20) + "s retries=" + prefs.getInt("request_retries", 5)
                + " proxy=" + (DownloadNetwork.proxyEnabled(prefs) && !prefs.getString("network_proxy", "").isEmpty())
                + " signed_in=" + MediaScreens.hasSession()
                + " original_fallback=" + prefs.getBoolean("original_fallback", true)
                + " wifi_only=" + prefs.getBoolean("wifi_only", false)
                + " dedup=" + prefs.getBoolean("dedup", true)
                + "\nEntries older than " + DAYS + " days are removed.\n\n";
        return header + new String(Files.readAllBytes(file(context).toPath()), StandardCharsets.UTF_8);
    }
}
