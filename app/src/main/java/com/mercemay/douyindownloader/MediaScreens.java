package com.mercemay.douyindownloader;

import android.net.Uri;
import android.view.MenuItem;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.util.Locale;

final class MediaScreens {
    private static final String HOME = "https://www.douyin.com/";

    static void browse(MainActivity activity, String start, boolean account) {
        var container = new FrameLayout(activity);
        var web = new WebView(activity);
        container.addView(web, new FrameLayout.LayoutParams(-1, -1));
        var page = new DownloadPage(activity, "抖音网页", container, null);
        var settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
        CookieManager.getInstance().setAcceptCookie(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !trusted(request.getUrl());
            }
        });
        if (!account) {
            var add = page.toolbar.getMenu().add("添加作品");
            add.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            add.setOnMenuItemClickListener(item -> {
                String url = web.getUrl();
                if (DouyinSource.links(url).isEmpty()) Toast.makeText(activity, "请先打开一条作品", Toast.LENGTH_SHORT).show();
                else activity.useBrowserLink(url);
                return true;
            });
        }
        page.onPause = web::onPause;
        page.onReveal = web::onResume;
        page.onClose = () -> {
            web.stopLoading();
            container.removeView(web);
            web.destroy();
            CookieManager.getInstance().flush();
        };
        page.show();
        web.loadUrl(start == null || !trusted(Uri.parse(start)) ? HOME : start);
    }

    private static boolean trusted(Uri uri) {
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
        host = host.toLowerCase(Locale.ROOT);
        return host.equals("douyin.com") || host.endsWith(".douyin.com")
                || host.equals("iesdouyin.com") || host.endsWith(".iesdouyin.com");
    }

    static boolean hasSession() {
        String cookies = CookieManager.getInstance().getCookie(HOME);
        if (cookies == null) return false;
        for (String field : cookies.split(";")) {
            String value = field.trim();
            if (value.startsWith("sessionid=") && value.length() > "sessionid=".length()) return true;
        }
        return false;
    }
}
