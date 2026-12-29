package com.mercemay.douyindownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Asks Douyin whether the stored cookies still belong to a signed-in account, and whose. */
final class AccountCheck {
    private static final String INFO = "https://www.douyin.com/passport/account/info/v2/?aid=6383";

    enum State { NONE, VALID, EXPIRED, UNKNOWN }

    private AccountCheck() {}

    /** The line shown on the account card, from the last check. */
    static String summary(Context context) {
        if (!MediaScreens.hasSession()) return "未登录";
        SharedPreferences prefs = QueuePreferences.prefs(context);
        String name = prefs.getString("account_name", "");
        return switch (state(prefs)) {
            case VALID -> name.isEmpty() ? "已登录" : name + " · 已登录";
            case EXPIRED -> "登录已失效，请重新导入 Cookie";
            default -> "已导入 Cookie（还没校验成功）";
        };
    }

    static State state(SharedPreferences prefs) {
        try {
            return State.valueOf(prefs.getString("account_state", State.UNKNOWN.name()));
        } catch (IllegalArgumentException stale) {
            return State.UNKNOWN;
        }
    }

    static void forget(Context context) {
        QueuePreferences.prefs(context).edit().remove("account_state").remove("account_name")
                .remove("account_avatar").apply();
    }

    private static final long DAY = 24L * 60 * 60 * 1000;

    /** Keeps the cookies Douyin hands back, so a session it extends stays extended here too. */
    private static void store(HttpURLConnection connection) {
        var headers = connection.getHeaderFields().get("set-cookie") != null
                ? connection.getHeaderFields().get("set-cookie") : connection.getHeaderFields().get("Set-Cookie");
        if (headers == null) return;
        CookieManager manager = CookieManager.getInstance();
        for (String header : headers) manager.setCookie("https://www.douyin.com/", header);
        manager.flush();
    }

    /** On launch, at most once a day: refreshes the cookies and notices an expired sign-in. */
    static void checkDaily(Context context) {
        SharedPreferences prefs = QueuePreferences.prefs(context);
        long now = System.currentTimeMillis();
        if (!MediaScreens.hasSession() || now - prefs.getLong("account_checked", 0) < DAY) return;
        prefs.edit().putLong("account_checked", now).apply();
        boolean wasValid = state(prefs) == State.VALID;
        verify(context, state -> {
            if (wasValid && state == State.EXPIRED) {
                android.widget.Toast.makeText(context.getApplicationContext(), "抖音登录已失效，请重新登录或导入 Cookie",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    static void verify(Context context, Consumer<State> done) {
        Context app = context.getApplicationContext();
        String cookie = CookieManager.getInstance().getCookie("https://www.douyin.com/");
        if (!MediaScreens.hasSession()) {
            forget(app);
            done.accept(State.NONE);
            return;
        }
        var network = DownloadNetwork.read(app);
        new Thread(() -> {
            State state = State.UNKNOWN;
            String name = "";
            String avatar = "";
            try {
                Proxy proxy = DownloadNetwork.parseProxy(network.proxy());
                URL url = new URL(INFO);
                var connection = (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
                try {
                    connection.setInstanceFollowRedirects(false);
                    connection.setConnectTimeout(network.timeout() * 1000);
                    connection.setReadTimeout(network.timeout() * 1000);
                    connection.setRequestProperty("User-Agent", DouyinSource.USER_AGENT);
                    connection.setRequestProperty("Referer", DouyinSource.REFERER);
                    connection.setRequestProperty("Cookie", cookie);
                    byte[] body;
                    try (var input = connection.getInputStream()) {
                        body = input.readNBytes(256 * 1024);
                    }
                    store(connection);
                    JSONObject json = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    JSONObject data = json.optJSONObject("data");
                    if (data != null && "success".equals(json.optString("message"))
                            && !data.optString("user_id", "0").equals("0")) {
                        state = State.VALID;
                        name = data.optString("screen_name", data.optString("name"));
                        avatar = data.optString("avatar_url");
                    } else if (data != null && data.optInt("error_code") == 13) {
                        state = State.EXPIRED;
                    }
                } finally {
                    connection.disconnect();
                }
            } catch (IOException | JSONException | IllegalArgumentException unreachable) {
                AppLog.add(app, "账号校验", "", "无法校验 Cookie", unreachable);
            }
            var edit = QueuePreferences.prefs(app).edit().putString("account_state", state.name());
            if (state == State.VALID) edit.putString("account_name", name).putString("account_avatar", avatar);
            if (state == State.EXPIRED) edit.remove("account_name").remove("account_avatar");
            edit.apply();
            State result = state;
            new Handler(Looper.getMainLooper()).post(() -> done.accept(result));
        }, "account-check").start();
    }
}
