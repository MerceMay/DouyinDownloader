package com.mercemay.douyindownloader;

import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Signs in with cookies copied from a desktop browser. Accepts a Cookie request header ("a=1; b=2"), the
 * "copy as cURL" command of the browser tools, a cookies.txt file, or the JSON that cookie extensions export.
 */
final class CookieImport {
    private CookieImport() {}

    static Map<String, String> parse(String text) {
        var cookies = new LinkedHashMap<String, String>();
        String input = text == null ? "" : text.strip();
        if (input.startsWith("curl ")) input = fromCurl(input);
        if (input.startsWith("{")) input = "[" + input + "]";
        if (input.startsWith("[")) {
            try {
                JSONArray list = new JSONArray(input);
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    // Some tools wrap the list: {"cookies": [...]}.
                    JSONArray wrapped = item == null ? null : item.optJSONArray("cookies");
                    if (wrapped != null) {
                        cookies.putAll(parse(wrapped.toString()));
                        continue;
                    }
                    if (item != null && douyin(item.optString("domain"))) {
                        put(cookies, item.optString("name"), item.optString("value"));
                    }
                }
            } catch (JSONException invalid) {
                cookies.clear();
            }
        } else if (input.indexOf('\t') >= 0) {
            for (String line : input.split("\n")) {
                String row = line.strip().replaceFirst("^#HttpOnly_", "");
                String[] fields = row.split("\t");
                if (!row.startsWith("#") && fields.length >= 7 && douyin(fields[0])) put(cookies, fields[5], fields[6]);
            }
        } else {
            for (String field : input.replaceFirst("(?i)^cookie:", "").split("[;\n]")) {
                int split = field.indexOf('=');
                if (split > 0) put(cookies, field.substring(0, split), field.substring(split + 1));
            }
        }
        return cookies;
    }

    /** The cookie header of a copied cURL command, in the bash or the Windows cmd quoting. */
    private static String fromCurl(String command) {
        String plain = command.replace("^\\^\"", "\"").replace("^", "");
        var header = java.util.regex.Pattern.compile(
                "(?is)(?:-H|--header)\\s+\\$?(['\"])cookie:\\s*(.*?)\\1|(?:-b|--cookie)\\s+\\$?(['\"])(.*?)\\3").matcher(plain);
        if (!header.find()) return "";
        return header.group(2) != null ? header.group(2) : header.group(4);
    }

    static boolean signedIn(Map<String, String> cookies) {
        return cookies.containsKey("sessionid");
    }

    /** Stores the cookies for douyin.com, replacing the current web session. */
    static void apply(Map<String, String> cookies, Runnable done) {
        CookieManager manager = CookieManager.getInstance();
        manager.setAcceptCookie(true);
        manager.removeAllCookies(removed -> {
            cookies.forEach((name, value) -> manager.setCookie("https://www.douyin.com/", name + "=" + value
                    + (name.startsWith("__Host-") ? "" : "; Domain=.douyin.com")
                    + "; Path=/; Max-Age=31536000; Secure"));
            manager.flush();
            done.run();
        });
    }

    private static boolean douyin(String domain) {
        return domain.isEmpty() || domain.equals("douyin.com") || domain.endsWith(".douyin.com");
    }

    private static void put(Map<String, String> cookies, String name, String value) {
        String key = name.strip();
        String content = value.strip();
        if (!key.isEmpty() && !content.isEmpty() && !key.contains(" ")) cookies.put(key, content);
    }
}
