package com.mercemay.douyindownloader;

import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.util.Locale;

final class MediaScreens {
    private static final String HOME = "https://www.douyin.com/";
    /** Run before the page's own scripts: a desktop platform without a touch screen. */
    private static final String DESKTOP_PLATFORM = "(function(){"
            + "var d=function(o,k,v){try{Object.defineProperty(o,k,{get:function(){return v},configurable:true})}catch(e){}};"
            + "d(Navigator.prototype,'platform','Win32');d(Navigator.prototype,'maxTouchPoints',0);"
            + "d(Screen.prototype,'width',1920);"
            + "d(Screen.prototype,'height',1080);d(Screen.prototype,'availWidth',1920);"
            + "d(Screen.prototype,'availHeight',1040);try{delete window.ontouchstart;delete Window.prototype.ontouchstart;"
            + "delete document.ontouchstart;}catch(e){}})();";
    /** The page declares a phone-width viewport, which hides the scan-to-sign-in panel; lay it out as a desktop. */
    private static final String DESKTOP_VIEWPORT = "(function(){var m=document.querySelector('meta[name=viewport]');"
            + "if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}"
            + "m.content='width=1280,user-scalable=yes,minimum-scale=0.1,maximum-scale=8';})()";

    /** The sign-in page; its only job is to leave a Douyin session cookie behind. */
    static void login(MainActivity activity) {
        var container = new FrameLayout(activity);
        var web = new WebView(activity);
        container.addView(web, new FrameLayout.LayoutParams(-1, -1));
        var page = new DownloadPage(activity, "登录抖音", container, null);
        var settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
        CookieManager.getInstance().setAcceptCookie(true);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            WebSettingsCompat.setUserAgentMetadata(settings,
                    new UserAgentMetadata.Builder().setMobile(false).setPlatform("Windows").build());
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, DESKTOP_PLATFORM, java.util.Set.of("https://*.douyin.com"));
        }
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(DESKTOP_VIEWPORT, null);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri target = request.getUrl();
                boolean work = !DouyinSource.links(target.toString()).isEmpty();
                if (trusted(target) && !(work && request.hasGesture())) return false;
                if (request.hasGesture() && "https".equalsIgnoreCase(target.getScheme())) {
                    if (work) activity.openDouyin(target.toString(), "");
                    else activity.openBrowser(target.toString());
                }
                return true;
            }
        });
        page.onPause = web::onPause;
        page.onReveal = web::onResume;
        page.onClose = () -> {
            web.stopLoading();
            container.removeView(web);
            web.destroy();
            CookieManager.getInstance().flush();
        };
        page.show();
        web.loadUrl(HOME);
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
