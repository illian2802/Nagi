package app.nagi.browser;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.SafeBrowsingResponse;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class MainActivity extends Activity {
    private static final String HOME_URL = "nagi://newtab";
    private static final String PREFS = "nagi_profile";
    private static final String ANDROID_KEY_ALIAS = "nagi-firebase-refresh-token";
    private static final String[] AD_HOSTS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "adservice.google.fr", "adnxs.com", "adsrvr.org",
            "adform.net", "taboola.com", "outbrain.com", "imasdk.googleapis.com",
            "connect.facebook.net", "pixel.facebook.com", "scorecardresearch.com"
    };

    private final ArrayList<BrowserTab> tabs = new ArrayList<>();
    private final ArrayList<String> recentlyClosed = new ArrayList<>();
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private FrameLayout root;
    private WebView toolbar;
    private long nextTabId = 1;
    private int activeIndex = -1;
    private boolean popoverOpen;
    private boolean accountBusy;
    private String accountMessage = "";
    private String accountEmail = "";
    private String accountUid = "";
    private String idToken = "";
    private String refreshToken = "";
    private JSONObject firebaseConfig;
    private BroadcastReceiver downloadReceiver;

    private static final class BrowserTab {
        final long id;
        final WebView view;
        String title = "New tab";
        String url = HOME_URL;
        boolean loading;
        boolean isHome = true;

        BrowserTab(long id, WebView view) {
            this.id = id;
            this.view = view;
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(20, 44, 59));
        getWindow().setNavigationBarColor(Color.rgb(16, 25, 30));
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(true);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        setInitialPreferences();
        loadFirebaseConfig();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(245, 248, 248));
        setContentView(root);
        installToolbar();
        registerDownloads();
        restoreAccountSession();

        String initial = getPreferences().optBoolean("restore_last_page", true)
                ? getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_page", HOME_URL)
                : HOME_URL;
        createTab(initial == null ? HOME_URL : initial, false);
    }

    private void setInitialPreferences() {
        android.content.SharedPreferences store = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!store.contains("settings")) {
            JSONObject initial = new JSONObject();
            try {
                initial.put("language", "en");
                initial.put("search_engine", "google");
                initial.put("ad_blocking", true);
                initial.put("restore_last_page", true);
                initial.put("dark_mode", false);
                initial.put("vpn_country", "fastest");
            } catch (JSONException ignored) { }
            store.edit().putString("settings", initial.toString())
                    .putString("bookmarks", "[]").putString("history", "[]")
                    .putString("downloads", "[]").apply();
        }
    }

    private void installToolbar() {
        toolbar = new WebView(this);
        toolbar.setBackgroundColor(Color.TRANSPARENT);
        toolbar.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        toolbar.setVerticalScrollBarEnabled(false);
        toolbar.setHorizontalScrollBarEnabled(false);
        toolbar.getSettings().setJavaScriptEnabled(true);
        toolbar.getSettings().setDomStorageEnabled(true);
        toolbar.getSettings().setDefaultTextEncodingName("UTF-8");
        toolbar.addJavascriptInterface(new ToolbarBridge(), "ipc");

        String css = readAsset("toolbar.css");
        String html = readAsset("toolbar.html").replace("/* NAGI_STYLES */", css + mobileToolbarCss());
        html = html.replace("<head>", "<head><script>" + readAsset("i18n.js") + "</script>");
        toolbar.loadDataWithBaseURL("https://nagi.local/toolbar/", html, "text/html", "UTF-8", null);
        root.addView(toolbar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(108), android.view.Gravity.TOP));
    }

    private String mobileToolbarCss() {
        return "\n@media(max-width:600px){"
                + ".toolbar-surface{height:108px!important;padding:4px 8px 8px!important}"
                + ".tab-row{height:34px!important;gap:4px!important}.brand{flex:0 0 28px!important}"
                + ".brand-name{display:none!important}.tab-item{min-width:76px!important}"
                + ".nav-row{height:52px!important;gap:2px!important;padding-top:2px!important}"
                + ".nav-row [data-action=forward],.nav-row [data-action=home],.star-button,#history-button,#downloads-button,#account-toolbar-button,#vpn-toolbar-button{display:none!important}"
                + ".address-wrap{margin-left:2px!important;min-width:90px!important;height:40px!important}"
                + ".address-engine{display:none!important}.shield-button{width:36px!important;padding:0!important;justify-content:center!important}"
                + ".shield-label{display:none!important}.popover{right:7px!important;width:calc(100vw - 14px)!important;max-height:calc(100% - 112px)!important}"
                + ".panel-tabs{overflow-x:auto;white-space:nowrap}.panel-tab{flex:0 0 auto}"
                + "}\n";
    }

    private String mobileHomeCss() {
        return "\n@media(max-width:620px){.page{width:auto;min-height:100%;margin:0;padding:30px 18px 22px}"
                + ".masthead{gap:9px;font-size:12px}.hero{padding:48px 0 28px}.hero h1{font-size:clamp(34px,10vw,48px);letter-spacing:-.045em}"
                + ".lede{font-size:15px;line-height:1.55}.search{height:54px}.search input{font-size:16px}"
                + ".lower{grid-template-columns:1fr;gap:12px}.home-card{padding:16px}.section-hint{display:none}"
                + ".shortcuts{gap:7px}.shortcut{min-width:0;flex:1;padding:9px 7px}.shortcut-label{font-size:12px}"
                + ".foot{flex-wrap:wrap;gap:8px;font-size:11px}.foot-sep{display:none}}\n";
    }

    private void createTab(String rawUrl, boolean foreground) {
        WebView web = new WebView(this);
        configureWebView(web);
        BrowserTab tab = new BrowserTab(nextTabId++, web);
        tabs.add(tab);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        params.topMargin = dp(108);
        root.addView(web, 0, params);
        if (foreground || activeIndex < 0) activateTab(tabs.size() - 1);
        else web.setVisibility(View.GONE);
        openUrl(tab, rawUrl == null ? HOME_URL : rawUrl);
        syncToolbar(false);
    }

    private void configureWebView(WebView web) {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        web.setBackgroundColor(Color.rgb(245, 248, 248));
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                if (scheme.equals("http") || scheme.equals("https")) return false;
                if (scheme.equals("mailto") || scheme.equals("tel") || scheme.equals("intent")) {
                    try { startActivity(Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)); }
                    catch (Exception ignored) { }
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!getPreferences().optBoolean("ad_blocking", true)) return null;
                String host = request.getUrl().getHost();
                if (isBlockedHost(host)) {
                    WebResourceResponse blocked = new WebResourceResponse("text/plain", "UTF-8", null);
                    if (Build.VERSION.SDK_INT >= 21) {
                        blocked.setStatusCodeAndReasonPhrase(204, "Blocked");
                        blocked.setResponseHeaders(java.util.Collections.emptyMap());
                    }
                    return blocked;
                }
                return null;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap icon) {
                BrowserTab tab = findTab(view);
                if (tab == null) return;
                tab.loading = true;
                if (isWebUrl(url)) { tab.url = url; tab.isHome = false; }
                syncToolbar(true);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                BrowserTab tab = findTab(view);
                if (tab == null) return;
                tab.loading = false;
                if (tab.isHome) {
                    tab.title = "New tab";
                    syncHome(tab);
                } else if (isWebUrl(url)) {
                    tab.url = url;
                    String title = view.getTitle();
                    if (title != null && !title.trim().isEmpty()) tab.title = title.trim();
                    addHistory(tab.title, url);
                }
                persistLastPage();
                syncToolbar(false);
            }

            @Override
            public void onSafeBrowsingHit(WebView view, WebResourceRequest request,
                                          int threatType, SafeBrowsingResponse response) {
                response.backToSafety(true);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                createTab(HOME_URL, true);
                BrowserTab target = tabs.get(activeIndex);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(target.view);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                BrowserTab tab = findTab(view);
                if (tab != null && !tab.isHome && title != null && !title.trim().isEmpty()) {
                    tab.title = title.trim();
                    syncToolbar(false);
                }
            }
        });
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) ->
                startDownload(url, userAgent, contentDisposition, mimeType));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
    }

    private void openUrl(BrowserTab tab, String input) {
        if (tab == null) return;
        String url = resolveInput(input);
        if (HOME_URL.equals(url)) {
            tab.isHome = true;
            tab.url = HOME_URL;
            tab.title = "New tab";
            tab.view.addJavascriptInterface(new HomeBridge(), "ipc");
            String html = readAsset("newtab.html").replace("/* NAGI_STYLES */",
                    readAsset("newtab.css") + mobileHomeCss());
            html = html.replace("<head>", "<head><script>" + readAsset("i18n.js") + "</script>");
            html = html.replace("    search.focus();", "    // Mobile: keep the keyboard closed until the user taps search.");
            tab.view.loadDataWithBaseURL("https://nagi.local/", html, "text/html", "UTF-8", null);
        } else {
            tab.isHome = false;
            tab.view.removeJavascriptInterface("ipc");
            tab.url = url;
            tab.view.loadUrl(url);
        }
        if (activeIndex >= 0 && tabs.get(activeIndex) == tab) syncToolbar(false);
    }

    private String resolveInput(String input) {
        String value = input == null ? "" : input.trim();
        if (HOME_URL.equals(value) || value.isEmpty()) return HOME_URL;
        Uri parsed = Uri.parse(value);
        String scheme = parsed.getScheme();
        if (scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                && parsed.getHost() != null) return parsed.toString();
        if (!value.contains(" ") && value.contains(".")) {
            String candidate = "https://" + value;
            if (Uri.parse(candidate).getHost() != null) return candidate;
        }
        String query;
        try { query = URLEncoder.encode(value, "UTF-8"); }
        catch (Exception e) { query = value; }
        switch (getPreferences().optString("search_engine", "google")) {
            case "duckduckgo": return "https://duckduckgo.com/?q=" + query;
            case "bing": return "https://www.bing.com/search?q=" + query;
            default: return "https://www.google.com/search?q=" + query;
        }
    }

    private void activateTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        activeIndex = index;
        for (int i = 0; i < tabs.size(); i++) tabs.get(i).view.setVisibility(i == index ? View.VISIBLE : View.GONE);
        toolbar.bringToFront();
        syncToolbar(false);
    }

    private void closeTab(long id) {
        int index = indexForId(id);
        if (index < 0) return;
        BrowserTab tab = tabs.remove(index);
        recentlyClosed.add(0, tab.url);
        if (recentlyClosed.size() > 10) recentlyClosed.remove(10);
        root.removeView(tab.view);
        tab.view.stopLoading();
        tab.view.destroy();
        if (tabs.isEmpty()) {
            activeIndex = -1;
            createTab(HOME_URL, true);
        } else {
            int next = index == activeIndex ? Math.max(0, index - 1)
                    : index < activeIndex ? activeIndex - 1 : activeIndex;
            activateTab(next);
        }
    }

    private void syncToolbar(boolean loading) {
        if (toolbar == null) return;
        try {
            JSONArray tabList = new JSONArray();
            for (int i = 0; i < tabs.size(); i++) {
                BrowserTab tab = tabs.get(i);
                tabList.put(new JSONObject().put("id", tab.id).put("label", tab.title)
                        .put("active", i == activeIndex));
            }
            BrowserTab active = activeIndex >= 0 && activeIndex < tabs.size() ? tabs.get(activeIndex) : null;
            boolean bookmarked = active != null && bookmarkIndex(active.url) >= 0;
            JSONObject settings = getPreferences();
            settings.put("version", BuildConfig.VERSION_NAME);
            settings.put("update_repository", "");
            settings.put("update_asset", "Nagi-Android.apk");
            settings.put("ad_blocking_available", true);
            settings.put("account_configured", firebaseConfig != null);
            settings.put("account_signed_in", !refreshToken.isEmpty());
            settings.put("account_email", accountEmail);
            settings.put("account_busy", accountBusy);
            settings.put("account_message", accountMessage);
            settings.put("vpn_platform", "external");
            settings.put("vpn_status", "external");
            settings.put("vpn_connected", false);
            JSONObject state = new JSONObject()
                    .put("tabs", tabList)
                    .put("address", active == null || HOME_URL.equals(active.url) ? "" : active.url)
                    .put("bookmarks", getArray("bookmarks"))
                    .put("history", getArray("history"))
                    .put("downloads", getArray("downloads"))
                    .put("bookmarked", bookmarked)
                    .put("settings", settings)
                    .put("loading", loading)
                    .put("can_go_back", active != null && active.view.canGoBack())
                    .put("can_go_forward", active != null && active.view.canGoForward());
            toolbar.evaluateJavascript("window.nagiSetState && window.nagiSetState(" + state + ");", null);
        } catch (JSONException ignored) { }
    }

    private void syncHome(BrowserTab tab) {
        if (tab == null || !tab.isHome) return;
        try {
            JSONObject state = new JSONObject().put("bookmarks", getArray("bookmarks"))
                    .put("dark_mode", getPreferences().optBoolean("dark_mode", false))
                    .put("language", getPreferences().optString("language", "en"));
            tab.view.evaluateJavascript("window.nagiSetHome && window.nagiSetHome(" + state + ");", null);
        } catch (JSONException ignored) { }
    }

    private void handleToolbarMessage(String raw) {
        try {
            JSONObject message = new JSONObject(raw);
            String action = message.optString("action", "");
            BrowserTab active = activeIndex >= 0 && activeIndex < tabs.size() ? tabs.get(activeIndex) : null;
            switch (action) {
                case "navigate": openUrl(active, message.optString("url", "")); break;
                case "back": if (active != null && active.view.canGoBack()) active.view.goBack(); break;
                case "forward": if (active != null && active.view.canGoForward()) active.view.goForward(); break;
                case "reload": if (active != null) active.view.reload(); break;
                case "home": openUrl(active, HOME_URL); break;
                case "new-tab": createTab(HOME_URL, true); break;
                case "reopen-tab": if (!recentlyClosed.isEmpty()) createTab(recentlyClosed.remove(0), true); break;
                case "close-tab": closeTab(message.optLong("tab_id", active == null ? -1 : active.id)); break;
                case "activate-tab": activateTab(indexForId(message.optLong("tab_id", -1))); break;
                case "bookmark": toggleBookmark(); break;
                case "open-bookmark": openListItem("bookmarks", message.optInt("index", -1), false); break;
                case "open-history": openListItem("history", message.optInt("index", -1), false); break;
                case "open-download": openDownload(message.optInt("index", -1)); break;
                case "open-downloads-folder": openDownloadsFolder(); break;
                case "popover-state": setPopoverOpen(message.optBoolean("open", false)); break;
                case "set-preference": setPreference(message.optString("preference", ""), message.optString("value", "")); break;
                case "clear-history": getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("history", "[]").apply(); syncToolbar(false); break;
                case "open-proton-app": openProton(); break;
                case "open-proton-help": openUrl(active, "https://protonvpn.com/support/android-vpn-setup/"); break;
                case "account-sign-in":
                case "account-sign-up": authenticate(message.optString("email", ""), message.optString("password", ""), action.endsWith("sign-up")); break;
                case "account-password-reset": resetPassword(message.optString("email", "")); break;
                case "account-sync": syncAccount(); break;
                case "account-sign-out": signOut(); break;
                default: break;
            }
        } catch (JSONException ignored) { }
    }

    private void handleHomeMessage(String raw) {
        try {
            JSONObject message = new JSONObject(raw);
            if ("navigate".equals(message.optString("action"))) {
                BrowserTab active = activeIndex >= 0 && activeIndex < tabs.size() ? tabs.get(activeIndex) : null;
                openUrl(active, message.optString("url", ""));
            }
        } catch (JSONException ignored) { }
    }

    private void setPopoverOpen(boolean open) {
        popoverOpen = open;
        if (toolbar == null) return;
        ViewGroup.LayoutParams params = toolbar.getLayoutParams();
        params.height = dp(open ? 0 : 108);
        if (open) params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        toolbar.setLayoutParams(params);
        if (open) toolbar.bringToFront();
    }

    private void setPreference(String key, String value) {
        JSONObject settings = getPreferences();
        try {
            switch (key) {
                case "theme": settings.put("dark_mode", "dark".equals(value)); break;
                case "search_engine":
                    if (value.equals("google") || value.equals("duckduckgo") || value.equals("bing")) settings.put(key, value);
                    break;
                case "ad_blocking": settings.put(key, "on".equals(value)); break;
                case "restore_last_page": settings.put(key, "on".equals(value)); break;
                case "language": settings.put(key, value); break;
                case "vpn_country": settings.put(key, value); break;
                default: return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("settings", settings.toString()).apply();
            syncToolbar(false);
            if (activeIndex >= 0) syncHome(tabs.get(activeIndex));
        } catch (JSONException ignored) { }
    }

    private void toggleBookmark() {
        BrowserTab active = activeIndex >= 0 && activeIndex < tabs.size() ? tabs.get(activeIndex) : null;
        if (active == null || !isWebUrl(active.url)) return;
        JSONArray old = getArray("bookmarks");
        int found = bookmarkIndex(active.url);
        JSONArray next = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            JSONObject item = old.optJSONObject(i);
            if (item != null && i != found) next.put(item);
        }
        if (found < 0) {
            try { next.put(new JSONObject().put("title", active.title).put("url", active.url)); }
            catch (JSONException ignored) { }
        }
        saveArray("bookmarks", next);
        syncToolbar(false);
        if (active.isHome) syncHome(active);
    }

    private int bookmarkIndex(String url) {
        JSONArray bookmarks = getArray("bookmarks");
        for (int i = 0; i < bookmarks.length(); i++) {
            JSONObject item = bookmarks.optJSONObject(i);
            if (item != null && url.equals(item.optString("url"))) return i;
        }
        return -1;
    }

    private void addHistory(String title, String url) {
        if (!isWebUrl(url)) return;
        JSONArray old = getArray("history");
        if (old.length() > 0) {
            JSONObject first = old.optJSONObject(0);
            if (first != null && url.equals(first.optString("url"))) return;
        }
        JSONArray next = new JSONArray();
        try { next.put(new JSONObject().put("title", title).put("url", url).put("visited_at", System.currentTimeMillis())); }
        catch (JSONException ignored) { }
        for (int i = 0; i < old.length() && i < 499; i++) next.put(old.opt(i));
        saveArray("history", next);
    }

    private void openListItem(String list, int index, boolean ignored) {
        JSONArray items = getArray(list);
        JSONObject item = items.optJSONObject(index);
        if (item != null) {
            BrowserTab active = activeIndex < 0 ? null : tabs.get(activeIndex);
            openUrl(active, item.optString("url", ""));
            setPopoverOpen(false);
        }
    }

    private void startDownload(String url, String userAgent, String disposition, String mimeType) {
        try {
            String filename = android.webkit.URLUtil.guessFileName(url, disposition, mimeType);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(filename);
            request.setDescription("Downloading with Nagi");
            request.setMimeType(mimeType);
            request.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename);
            long id = ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(request);
            JSONArray all = getArray("downloads");
            JSONObject item = new JSONObject().put("name", filename).put("url", url).put("path", String.valueOf(id))
                    .put("complete", false).put("success", false);
            JSONArray next = new JSONArray().put(item);
            for (int i = 0; i < all.length() && i < 99; i++) next.put(all.opt(i));
            saveArray("downloads", next);
            syncToolbar(false);
        } catch (Exception error) {
            Toast.makeText(this, "Download could not start", Toast.LENGTH_SHORT).show();
        }
    }

    private void registerDownloads() {
        downloadReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                DownloadManager.Query query = new DownloadManager.Query().setFilterById(id);
                try (android.database.Cursor cursor = manager.query(query)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        boolean success = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL;
                        Uri local = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)) == null ? null
                                : Uri.parse(cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)));
                        JSONArray old = getArray("downloads");
                        JSONArray next = new JSONArray();
                        for (int i = 0; i < old.length(); i++) {
                            JSONObject item = old.optJSONObject(i);
                            if (item != null && String.valueOf(id).equals(item.optString("path"))) {
                                item.put("complete", true).put("success", success).put("path", local == null ? "" : local.toString());
                            }
                            next.put(item);
                        }
                        saveArray("downloads", next);
                        syncToolbar(false);
                    }
                } catch (Exception ignored) { }
            }
        };
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(downloadReceiver, filter);
    }

    private void openDownload(int index) {
        JSONObject item = getArray("downloads").optJSONObject(index);
        if (item == null || !item.optBoolean("complete") || !item.optBoolean("success")) return;
        try {
            Uri uri = Uri.parse(item.optString("path"));
            Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, getContentResolver().getType(uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception ignored) { }
    }

    private void openDownloadsFolder() {
        Intent intent = new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
        try { startActivity(intent); } catch (Exception ignored) { }
    }

    private void openProton() {
        Intent app = getPackageManager().getLaunchIntentForPackage("ch.protonvpn.android");
        try {
            if (app != null) startActivity(app);
            else startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=ch.protonvpn.android")));
        } catch (Exception ignored) { }
    }

    private void persistLastPage() {
        if (activeIndex < 0 || activeIndex >= tabs.size()) return;
        String url = tabs.get(activeIndex).url;
        if (isWebUrl(url)) getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("last_page", url).apply();
    }

    private void loadFirebaseConfig() {
        try { firebaseConfig = new JSONObject(readAsset("firebase-config.json")); }
        catch (Exception ignored) { firebaseConfig = null; }
    }

    private void authenticate(String email, String password, boolean signUp) {
        if (firebaseConfig == null || email.trim().isEmpty() || password.isEmpty()) {
            accountMessage = "Enter a valid email address and a password.";
            syncToolbar(false);
            return;
        }
        accountBusy = true;
        accountMessage = signUp ? "Creating your Nagi account…" : "Signing in to your Nagi account…";
        syncToolbar(false);
        network.execute(() -> {
            String failure = null;
            try {
                String endpoint = signUp ? "accounts:signUp" : "accounts:signInWithPassword";
                JSONObject body = new JSONObject().put("email", email.trim()).put("password", password).put("returnSecureToken", true);
                JSONObject reply = postJson("https://identitytoolkit.googleapis.com/v1/" + endpoint + "?key=" + firebaseConfig.optString("apiKey"), body, null);
                idToken = reply.optString("idToken");
                refreshToken = reply.optString("refreshToken");
                accountUid = reply.optString("localId");
                accountEmail = reply.optString("email", email.trim());
                if (idToken.isEmpty() || refreshToken.isEmpty() || accountUid.isEmpty()) throw new Exception("Firebase returned an incomplete sign-in response.");
                secureStore(refreshToken);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("account_email", accountEmail).putString("account_uid", accountUid).apply();
                syncRemoteSnapshot();
            } catch (Exception error) { failure = friendlyError(error); }
            final String result = failure;
            runOnUiThread(() -> {
                accountBusy = false;
                accountMessage = result == null ? "Nagi account is ready and synced." : result;
                syncToolbar(false);
            });
        });
    }

    private void restoreAccountSession() {
        accountEmail = getSharedPreferences(PREFS, MODE_PRIVATE).getString("account_email", "");
        accountUid = getSharedPreferences(PREFS, MODE_PRIVATE).getString("account_uid", "");
        network.execute(() -> {
            try {
                String saved = secureLoad();
                if (saved == null || firebaseConfig == null) return;
                String data = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(saved, "UTF-8");
                JSONObject reply = postForm("https://securetoken.googleapis.com/v1/token?key=" + firebaseConfig.optString("apiKey"), data);
                idToken = reply.optString("id_token");
                refreshToken = reply.optString("refresh_token", saved);
                accountUid = reply.optString("user_id", accountUid);
                secureStore(refreshToken);
                syncRemoteSnapshot();
                runOnUiThread(() -> { accountMessage = "Account restored."; syncToolbar(false); });
            } catch (Exception error) {
                runOnUiThread(() -> { accountMessage = "Sign in again to restore your account."; syncToolbar(false); });
            }
        });
    }

    private void resetPassword(String email) {
        if (firebaseConfig == null || email.trim().isEmpty()) {
            accountMessage = "Enter your account email first.";
            syncToolbar(false);
            return;
        }
        accountBusy = true;
        accountMessage = "Sending a password reset email…";
        syncToolbar(false);
        network.execute(() -> {
            String failure = null;
            try {
                postJson("https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=" + firebaseConfig.optString("apiKey"),
                        new JSONObject().put("requestType", "PASSWORD_RESET").put("email", email.trim()), null);
            } catch (Exception error) { failure = friendlyError(error); }
            final String result = failure;
            runOnUiThread(() -> { accountBusy = false; accountMessage = result == null ? "Password reset email sent." : result; syncToolbar(false); });
        });
    }

    private void syncAccount() {
        if (refreshToken.isEmpty()) { accountMessage = "Sign in to sync your account."; syncToolbar(false); return; }
        accountBusy = true;
        accountMessage = "Syncing bookmarks and settings…";
        syncToolbar(false);
        network.execute(() -> {
            String failure = null;
            try { syncRemoteSnapshot(); }
            catch (Exception error) { failure = friendlyError(error); }
            final String result = failure;
            runOnUiThread(() -> { accountBusy = false; accountMessage = result == null ? "Bookmarks and settings synced." : result; syncToolbar(false); });
        });
    }

    private void syncRemoteSnapshot() throws Exception {
        if (firebaseConfig == null || idToken.isEmpty() || accountUid.isEmpty()) return;
        String url = firestoreUrl();
        JSONObject remote = getJson(url, idToken, true);
        JSONObject local = new JSONObject().put("bookmarks", getArray("bookmarks")).put("preferences", getPreferences());
        if (remote != null) {
            String payload = remote.optJSONObject("fields") == null ? "" : remote.optJSONObject("fields").optJSONObject("payload") == null ? "" : remote.optJSONObject("fields").optJSONObject("payload").optString("stringValue", "");
            if (!payload.isEmpty()) {
                JSONObject snapshot = new JSONObject(payload);
                JSONArray merged = snapshot.optJSONArray("bookmarks");
                if (merged == null) merged = new JSONArray();
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < merged.length(); i++) { JSONObject b = merged.optJSONObject(i); if (b != null) seen.add(b.optString("url")); }
                JSONArray localBookmarks = local.optJSONArray("bookmarks");
                for (int i = 0; i < localBookmarks.length(); i++) {
                    JSONObject b = localBookmarks.optJSONObject(i);
                    if (b != null && isWebUrl(b.optString("url")) && seen.add(b.optString("url"))) merged.put(b);
                }
                JSONArray bounded = new JSONArray();
                for (int i = Math.max(0, merged.length() - 5000); i < merged.length(); i++) bounded.put(merged.opt(i));
                local.put("bookmarks", bounded);
                JSONObject remotePrefs = snapshot.optJSONObject("preferences");
                if (remotePrefs != null) local.put("preferences", remotePrefs);
                applySyncedPreferences(local.optJSONObject("preferences"));
                saveArray("bookmarks", bounded);
            }
        }
        String patchUrl = url + "&updateMask.fieldPaths=payload";
        JSONObject body = new JSONObject().put("fields", new JSONObject().put("payload", new JSONObject().put("stringValue", local.toString())));
        patchJson(patchUrl, body, idToken);
    }

    private void applySyncedPreferences(JSONObject remote) {
        if (remote == null) return;
        JSONObject settings = getPreferences();
        String[] keys = {"dark_mode", "ad_blocking", "search_engine", "restore_last_page", "language", "vpn_country"};
        for (String key : keys) if (remote.has(key)) {
            try { settings.put(key, remote.get(key)); } catch (JSONException ignored) { }
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("settings", settings.toString()).apply();
    }

    private String firestoreUrl() {
        String project = firebaseConfig.optString("projectId");
        return "https://firestore.googleapis.com/v1/projects/" + project
                + "/databases/(default)/documents/users/" + accountUid + "/sync/state?key=" + firebaseConfig.optString("apiKey");
    }

    private void signOut() {
        idToken = ""; refreshToken = ""; accountUid = ""; accountEmail = "";
        try { secureStore(""); } catch (Exception ignored) { }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("account_email").remove("account_uid").apply();
        accountMessage = "Signed out.";
        syncToolbar(false);
    }

    private JSONObject postJson(String url, JSONObject body, String bearer) throws Exception {
        return request(url, "POST", body.toString(), "application/json", bearer, false);
    }
    private JSONObject patchJson(String url, JSONObject body, String bearer) throws Exception {
        return request(url, "PATCH", body.toString(), "application/json", bearer, false);
    }
    private JSONObject postForm(String url, String body) throws Exception {
        return request(url, "POST", body, "application/x-www-form-urlencoded", null, false);
    }
    private JSONObject getJson(String url, String bearer, boolean allow404) throws Exception {
        return request(url, "GET", null, null, bearer, allow404);
    }

    private JSONObject request(String url, String method, String body, String contentType, String bearer, boolean allow404) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
        if (contentType != null) connection.setRequestProperty("Content-Type", contentType);
        if (body != null) {
            connection.setDoOutput(true);
            try (OutputStream out = connection.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int status = connection.getResponseCode();
        if (allow404 && status == 404) { connection.disconnect(); return null; }
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = "";
        if (input != null) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192]; int read;
            while ((read = input.read(buffer)) != -1) bytes.write(buffer, 0, read);
            input.close(); text = bytes.toString("UTF-8");
        }
        connection.disconnect();
        JSONObject result;
        try { result = text.isEmpty() ? new JSONObject() : new JSONObject(text); }
        catch (JSONException error) { throw new Exception("The server returned an unreadable response."); }
        if (status < 200 || status >= 300) {
            String message = result.optJSONObject("error") == null ? "" : result.optJSONObject("error").optString("message", "");
            if (message.contains("EMAIL_EXISTS")) throw new Exception("An account already uses this email address.");
            if (message.contains("INVALID_PASSWORD") || message.contains("INVALID_LOGIN_CREDENTIALS") || message.contains("EMAIL_NOT_FOUND")) throw new Exception("The email or password is incorrect.");
            if (message.contains("WEAK_PASSWORD")) throw new Exception("Choose a password with at least 6 characters.");
            if (message.contains("INVALID_EMAIL")) throw new Exception("Enter a valid email address.");
            throw new Exception("The request failed (HTTP " + status + "). Check Firebase Authentication and Firestore rules.");
        }
        return result;
    }

    private void secureStore(String value) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore"); keyStore.load(null);
        SecretKey key;
        if (keyStore.containsAlias(ANDROID_KEY_ALIAS)) key = (SecretKey) keyStore.getKey(ANDROID_KEY_ALIAS, null);
        else {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ANDROID_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] packed = new byte[1 + iv.length + encrypted.length]; packed[0] = (byte) iv.length;
        System.arraycopy(iv, 0, packed, 1, iv.length); System.arraycopy(encrypted, 0, packed, 1 + iv.length, encrypted.length);
        String encoded = android.util.Base64.encodeToString(packed, android.util.Base64.NO_WRAP);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("account_token", encoded).apply();
    }

    private String secureLoad() throws Exception {
        String encoded = getSharedPreferences(PREFS, MODE_PRIVATE).getString("account_token", "");
        if (encoded.isEmpty()) return null;
        byte[] packed = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP);
        int ivLength = packed[0] & 0xff;
        byte[] iv = new byte[ivLength]; byte[] encrypted = new byte[packed.length - ivLength - 1];
        System.arraycopy(packed, 1, iv, 0, ivLength); System.arraycopy(packed, 1 + ivLength, encrypted, 0, encrypted.length);
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore"); keyStore.load(null);
        SecretKey key = (SecretKey) keyStore.getKey(ANDROID_KEY_ALIAS, null);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    private String friendlyError(Exception error) {
        String message = error.getMessage();
        if (message == null || message.contains("Unable to resolve host") || message.contains("Failed to connect")) return "Could not reach Firebase. Check your internet connection.";
        return message;
    }

    private JSONObject getPreferences() {
        try { return new JSONObject(getSharedPreferences(PREFS, MODE_PRIVATE).getString("settings", "{}")); }
        catch (JSONException ignored) { return new JSONObject(); }
    }

    private JSONArray getArray(String key) {
        try { return new JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString(key, "[]")); }
        catch (JSONException ignored) { return new JSONArray(); }
    }

    private void saveArray(String key, JSONArray value) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(key, value.toString()).apply();
        if (activeIndex >= 0 && activeIndex < tabs.size() && tabs.get(activeIndex).isHome) syncHome(tabs.get(activeIndex));
    }

    private String readAsset(String name) {
        try (InputStream input = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        } catch (Exception ignored) { return ""; }
    }

    private BrowserTab findTab(WebView view) {
        for (BrowserTab tab : tabs) if (tab.view == view) return tab;
        return null;
    }
    private int indexForId(long id) { for (int i = 0; i < tabs.size(); i++) if (tabs.get(i).id == id) return i; return -1; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private boolean isWebUrl(String value) {
        try { Uri uri = Uri.parse(value); return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) && uri.getHost() != null; }
        catch (Exception ignored) { return false; }
    }
    private boolean isBlockedHost(String host) {
        if (host == null) return false;
        String value = host.toLowerCase(Locale.ROOT);
        for (String blocked : AD_HOSTS) if (value.equals(blocked) || value.endsWith("." + blocked)) return true;
        return false;
    }

    private final class ToolbarBridge {
        @JavascriptInterface public void postMessage(String raw) { runOnUiThread(() -> handleToolbarMessage(raw)); }
    }
    private final class HomeBridge {
        @JavascriptInterface public void postMessage(String raw) { runOnUiThread(() -> handleHomeMessage(raw)); }
    }

    @Override public void onBackPressed() {
        if (popoverOpen && toolbar != null) {
            toolbar.evaluateJavascript("document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}));", null);
            setPopoverOpen(false);
            return;
        }
        if (activeIndex >= 0 && tabs.get(activeIndex).view.canGoBack()) {
            tabs.get(activeIndex).view.goBack(); return;
        }
        if (tabs.size() > 1) { closeTab(tabs.get(activeIndex).id); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() {
        super.onPause();
        if (activeIndex >= 0) persistLastPage();
        for (BrowserTab tab : tabs) tab.view.onPause();
        if (toolbar != null) toolbar.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        for (BrowserTab tab : tabs) tab.view.onResume();
        if (toolbar != null) toolbar.onResume();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (downloadReceiver != null) try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) { }
        for (BrowserTab tab : tabs) { tab.view.stopLoading(); tab.view.destroy(); }
        if (toolbar != null) toolbar.destroy();
        network.shutdown();
    }
}
