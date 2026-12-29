package com.mercemay.douyindownloader;

import android.content.Context;
import android.webkit.CookieManager;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;

record DownloadNetwork(int timeout, int retries, String proxy, boolean proxyMedia, boolean sharper,
                         boolean fallback) {
    static final ThreadLocal<DownloadNetwork> ACTIVE = new ThreadLocal<>();

    static DownloadNetwork read(Context context) {
        var prefs = QueuePreferences.prefs(context);
        return new DownloadNetwork(prefs.getInt("request_timeout", 20), prefs.getInt("request_retries", 5),
                proxyEnabled(prefs) ? prefs.getString("network_proxy", "") : "", prefs.getBoolean("proxy_media", false),
                prefs.getBoolean("prefer_sharper", true), prefs.getBoolean("original_fallback", true));
    }

    /** An address saved before there was a switch counts as switched on. */
    static boolean proxyEnabled(android.content.SharedPreferences prefs) {
        return prefs.getBoolean("proxy_on", !prefs.getString("network_proxy", "").isEmpty());
    }

    static Proxy parseProxy(String value) {
        if (value.isBlank()) return null;
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getPort() < 1 || uri.getPort() > 65535
                || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))) {
            throw new IllegalArgumentException();
        }
        Proxy.Type type = switch (uri.getScheme().toLowerCase(java.util.Locale.ROOT)) {
            case "http" -> Proxy.Type.HTTP;
            case "socks5" -> Proxy.Type.SOCKS;
            default -> throw new IllegalArgumentException();
        };
        return new Proxy(type, InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
    }

    Proxy forUrl(URI uri) {
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        boolean metadata = uri.getPath().contains("/aweme/v1/aweme/detail/")
                || host.equals("v.douyin.com") || host.equals("www.iesdouyin.com");
        return metadata || proxyMedia ? parseProxy(proxy) : null;
    }

    String cookie(URI uri) {
        String host = uri.getHost();
        if (!("www.douyin.com".equalsIgnoreCase(host) || "api.amemv.com".equalsIgnoreCase(host)
                || "www.iesdouyin.com".equalsIgnoreCase(host))) return null;
        try {
            return CookieManager.getInstance().getCookie(uri.toString());
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
