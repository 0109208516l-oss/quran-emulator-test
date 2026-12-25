package com.instinct.v2fun;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.browser.customtabs.CustomTabsIntent;

import java.util.Locale;

public class MainActivity extends Activity {
    private static final String HOME_URL = "https://v2fun.ai";
    private static final String STATE_WEBVIEW = "v2fun.webview";
    private static final int FILE_CHOOSER_REQUEST = 4217;

    private FrameLayout root;
    private FrameLayout webContent;
    private WebView webView;
    private WebView popupWebView;
    private ProgressBar progress;
    private View offlinePanel;
    private ValueCallback<Uri[]> fileCallback;
    private boolean pageWasLoaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureSystemBars();
        buildInterface();
        webView = new WebView(this);
        webView.setBackgroundColor(Color.WHITE);
        webContent.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        configureWebView(webView);

        if (savedInstanceState != null) {
            Bundle webState = savedInstanceState.getBundle(STATE_WEBVIEW);
            if (webState != null && webView.restoreState(webState) != null) {
                pageWasLoaded = true;
            } else {
                webView.loadUrl(HOME_URL);
            }
        } else {
            webView.loadUrl(HOME_URL);
        }
    }

    private void configureSystemBars() {
        Window window = getWindow();
        window.setStatusBarColor(Color.WHITE);
        window.setNavigationBarColor(Color.WHITE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
    }

    private void buildInterface() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        root.setFocusableInTouchMode(true);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), 0, dp(8), 0);
        bar.setBackgroundColor(Color.WHITE);
        TextView brand = new TextView(this);
        brand.setText("V2FUN");
        brand.setTextColor(Color.rgb(30, 30, 30));
        brand.setTextSize(18);
        brand.setTypeface(null, android.graphics.Typeface.BOLD);
        bar.addView(brand, new LinearLayout.LayoutParams(0, dp(56), 1f));

        Button browser = new Button(this);
        browser.setText("Browser");
        browser.setTextSize(12);
        browser.setContentDescription("Open V2FUN in browser");
        browser.setMinWidth(dp(72));
        browser.setOnClickListener(v -> openInBrowser(Uri.parse(HOME_URL)));
        bar.addView(browser, new LinearLayout.LayoutParams(dp(80), dp(48)));

        Button reload = new Button(this);
        reload.setText("↻");
        reload.setTextSize(24);
        reload.setContentDescription("Reload page");
        reload.setMinWidth(dp(48));
        reload.setPadding(0, 0, 0, 0);
        reload.setOnClickListener(v -> reloadPage());
        bar.addView(reload, new LinearLayout.LayoutParams(dp(48), dp(48)));
        column.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgress(0);
        progress.setIndeterminate(false);
        progress.setVisibility(View.GONE);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.rgb(103, 80, 164)));
        column.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        webContent = new FrameLayout(this);
        column.addView(webContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout offline = new LinearLayout(this);
        offline.setOrientation(LinearLayout.VERTICAL);
        offline.setGravity(Gravity.CENTER);
        offline.setPadding(dp(28), dp(24), dp(28), dp(24));
        offline.setBackgroundColor(Color.WHITE);
        TextView message = new TextView(this);
        message.setText("No internet connection");
        message.setTextColor(Color.rgb(35, 35, 35));
        message.setTextSize(19);
        message.setGravity(Gravity.CENTER);
        offline.addView(message, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView detail = new TextView(this);
        detail.setText("Check your connection, then tap Retry.");
        detail.setTextColor(Color.DKGRAY);
        detail.setTextSize(15);
        detail.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailParams.topMargin = dp(10);
        offline.addView(detail, detailParams);
        Button retry = new Button(this);
        retry.setText("Retry");
        retry.setOnClickListener(v -> reloadPage());
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(14);
        offline.addView(retry, retryParams);
        offlinePanel = offline;
        offline.setVisibility(View.GONE);
        webContent.addView(offline, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    private void configureWebView(WebView view) {
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(view, true);

        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView current, WebResourceRequest request) {
                if (request.isForMainFrame()) {
                    return routeNavigation(current, request.getUrl(), request.hasGesture());
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView current, String url) {
                return routeNavigation(current, Uri.parse(url), true);
            }

            @Override
            public void onPageStarted(WebView current, String url, android.graphics.Bitmap favicon) {
                if (current == popupWebView && !"about:blank".equalsIgnoreCase(url)) {
                    current.setVisibility(View.VISIBLE);
                }
                if (current == webView) {
                    progress.setProgress(0);
                    progress.setVisibility(View.VISIBLE);
                    offlinePanel.setVisibility(View.GONE);
                }
            }

            @Override
            public void onPageFinished(WebView current, String url) {
                if (current == webView) {
                    pageWasLoaded = true;
                    progress.setProgress(100);
                    progress.setVisibility(View.GONE);
                }
                CookieManager.getInstance().flush();
            }

            @Override
            public void onReceivedError(WebView current, WebResourceRequest request, WebResourceError error) {
                if (current == webView && request.isForMainFrame()) {
                    android.util.Log.e("V2FUNWebView", "main-frame load error code=" + error.getErrorCode());
                    showOfflineMessage();
                }
            }
        });

        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView current, int newProgress) {
                if (current == webView) {
                    progress.setProgress(newProgress);
                    if (newProgress < 100) progress.setVisibility(View.VISIBLE);
                    else progress.setVisibility(View.GONE);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView current, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent chooser;
                try {
                    chooser = params.createIntent();
                    chooser.addCategory(Intent.CATEGORY_OPENABLE);
                    chooser.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                            params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                    if (chooser.getType() == null || chooser.getType().isEmpty()) chooser.setType("*/*");
                    startActivityForResult(chooser, FILE_CHOOSER_REQUEST);
                    return true;
                } catch (RuntimeException e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "No file picker is available.", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }

            @Override
            public boolean onCreateWindow(WebView current, boolean isDialog, boolean isUserGesture,
                                          Message resultMsg) {
                closePopupWindow();
                WebView popup = new WebView(MainActivity.this);
                popup.setBackgroundColor(Color.WHITE);
                popup.setVisibility(View.INVISIBLE);
                popupWebView = popup;
                webContent.addView(popup, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                configureWebView(popup);

                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onCloseWindow(WebView window) {
                if (window == popupWebView) closePopupWindow();
            }
        });

        view.setDownloadListener(downloadListener);
    }

    private final DownloadListener downloadListener = (url, userAgent, contentDisposition, mimeType, contentLength) -> {
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(downloadName(contentDisposition, url));
            request.setDescription("Downloading from V2FUN");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setAllowedOverMetered(true);
            request.setAllowedOverRoaming(false);
            request.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            if (mimeType != null && !mimeType.isEmpty()) request.setMimeType(mimeType);
            String name = sanitizeFileName(downloadName(contentDisposition, url));
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "V2FUN/" + name);
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            manager.enqueue(request);
            Toast.makeText(this, "Download started", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not start download", Toast.LENGTH_SHORT).show();
        }
    };

    private boolean routeNavigation(WebView source, Uri uri, boolean userGesture) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (isGoogleAuthUri(uri)) {
            if (source == popupWebView) source.setVisibility(View.GONE);
            showGoogleSignInMessage();
            return true;
        }
        if ((scheme.equals("https") || scheme.equals("http")) && isV2FunHost(uri.getHost())) return false;
        if (scheme.equals("about") || scheme.equals("javascript") || scheme.equals("blob") || scheme.equals("data")) return false;
        if ((scheme.equals("http") || scheme.equals("https")) && !userGesture) return false;
        try {
            if (scheme.equals("intent")) {
                Intent intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                if (intent.resolveActivity(getPackageManager()) != null) startActivity(intent);
                else {
                    String fallback = intent.getStringExtra("browser_fallback_url");
                    if (fallback != null) startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(fallback)));
                }
            } else if (scheme.equals("http") || scheme.equals("https") || scheme.equals("mailto") || scheme.equals("tel")) {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            }
        } catch (Exception e) {
            Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private boolean isGoogleAuthUri(Uri uri) {
        String host = uri.getHost();
        String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
        return host != null && (host.equalsIgnoreCase("accounts.google.com")
                || (host.equalsIgnoreCase("google.com") && (path.contains("oauth") || path.contains("signin")))
                || host.equalsIgnoreCase("oauth2.googleapis.com"));
    }

    private void showGoogleSignInMessage() {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("Google sign-in")
                .setMessage("Google sign-in must be completed in your phone's browser. The browser and app do not share sign-in sessions. To stay signed in inside the app, use email and password.")
                .setPositiveButton("Open V2FUN in browser", (dialog, which) -> openInBrowser(Uri.parse(HOME_URL)))
                .setNegativeButton("Continue with email/password", (dialog, which) -> {
                    if (popupWebView != null) closePopupWindow();
                    if (webView != null) webView.setVisibility(View.VISIBLE);
                })
                .setOnCancelListener(dialog -> {
                    if (popupWebView != null) closePopupWindow();
                    if (webView != null) webView.setVisibility(View.VISIBLE);
                })
                .show();
    }

    private void openInBrowser(Uri uri) {
        try {
            new CustomTabsIntent.Builder().build().launchUrl(this, uri);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Exception ignored) {
                Toast.makeText(this, "No browser is available.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private boolean isV2FunHost(String host) {
        return host != null && (host.equalsIgnoreCase("v2fun.ai") || host.toLowerCase(Locale.ROOT).endsWith(".v2fun.ai"));
    }

    private void closePopupWindow() {
        if (popupWebView == null) return;
        WebView oldPopup = popupWebView;
        popupWebView = null;
        oldPopup.stopLoading();
        webContent.removeView(oldPopup);
        oldPopup.destroy();
        if (webView != null) webView.setVisibility(View.VISIBLE);
    }

    private void reloadPage() {
        offlinePanel.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        if (webView.getUrl() == null) webView.loadUrl(HOME_URL);
        else webView.reload();
    }

    private void showOfflineMessage() {
        progress.setVisibility(View.GONE);
        offlinePanel.setVisibility(View.VISIBLE);
    }

    private String downloadName(String contentDisposition, String url) {
        String guessed = "download";
        try {
            String fromHeader = android.webkit.URLUtil.guessFileName(url, contentDisposition, null);
            if (fromHeader != null && !fromHeader.trim().isEmpty()) guessed = fromHeader;
        } catch (Exception ignored) { }
        return guessed;
    }

    private String sanitizeFileName(String name) {
        String safe = name == null ? "download" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        return safe.isEmpty() ? "download" : safe;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != FILE_CHOOSER_REQUEST || fileCallback == null) return;
        Uri[] results = null;
        if (resultCode == Activity.RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) results[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(results);
        fileCallback = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (webView != null) {
            Bundle webState = new Bundle();
            webView.saveState(webState);
            outState.putBundle(STATE_WEBVIEW, webState);
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (popupWebView != null && popupWebView.getVisibility() == View.VISIBLE) {
            if (popupWebView.canGoBack()) popupWebView.goBack();
            else closePopupWindow();
        } else if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        if (popupWebView != null) closePopupWindow();
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
        }
        super.onDestroy();
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
