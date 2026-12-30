package com.example.webtoapk;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> uploadMessage;
    private final static int FILECHOOSER_RESULTCODE = 100;

    // ==========================================
    // 【唯一必改项】把下面的网址替换成你的目标网址
    // ==========================================
    private static final String TARGET_URL = "https://card.chows.indevs.in";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true); // 开启本地存储，防止 Vue/React 等现代网页白屏
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new BlobDownloadBridge(), "AndroidBlobDownloader");

        // 1. 拦截特殊协议（支持微信/支付宝H5支付、拨号等）与内部网页跳转
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false; // 正常网页在 App 内打开
                }
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    startActivity(intent);
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        // 2. 支持网页内 <input type="file"> 上传图片/相册文件
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (uploadMessage != null) {
                    uploadMessage.onReceiveValue(null);
                }
                uploadMessage = filePathCallback;
                Intent intent = fileChooserParams.createIntent();
                try {
                    startActivityForResult(intent, FILECHOOSER_RESULTCODE);
                } catch (Exception e) {
                    uploadMessage = null;
                    return false;
                }
                return true;
            }
        });

        // 3. 支持网页内点击下载链接（blob 走 JS 桥接落盘并带错误回传，直链走 DownloadManager + 外部浏览器兜底）
        webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url == null || url.isEmpty()) return;

            if (url.startsWith("blob:")) {
                String suggestedName = URLUtil.guessFileName(url, contentDisposition, mimetype);
                String safeMime = (mimetype == null) ? "" : mimetype;
                String js = "(function() {" +
                        "try {" +
                        "  fetch('" + escapeJs(url) + "')" +
                        "    .then(function(r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.blob(); })" +
                        "    .then(function(blob) {" +
                        "      var reader = new FileReader();" +
                        "      reader.onloadend = function() {" +
                        "        var res = reader.result || '';" +
                        "        var idx = res.indexOf(',');" +
                        "        var base64 = idx >= 0 ? res.slice(idx + 1) : '';" +
                        "        if (!base64) { AndroidBlobDownloader.onError('empty base64'); return; }" +
                        "        AndroidBlobDownloader.saveBase64(base64, '" + escapeJs(suggestedName) + "', blob.type || '" + escapeJs(safeMime) + "');" +
                        "      };" +
                        "      reader.onerror = function() { AndroidBlobDownloader.onError('FileReader error'); };" +
                        "      reader.readAsDataURL(blob);" +
                        "    })" +
                        "    .catch(function(err) { AndroidBlobDownloader.onError(String(err)); });" +
                        "} catch (e) { AndroidBlobDownloader.onError(String(e)); }" +
                        "})();";
                webView.evaluateJavascript(js, null);
                Toast.makeText(this, "正在处理下载...", Toast.LENGTH_SHORT).show();
                return;
            }

            try {
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null && !cookies.isEmpty()) {
                    request.addRequestHeader("Cookie", cookies);
                }
                if (userAgent != null && !userAgent.isEmpty()) {
                    request.addRequestHeader("User-Agent", userAgent);
                }
                String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
                request.setMimeType(mimetype);
                request.allowScanningByMediaScanner();
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);

                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(request);
                    Toast.makeText(this, "开始下载：" + fileName, Toast.LENGTH_SHORT).show();
                    return;
                }
            } catch (Exception e) {
                Toast.makeText(this, "系统下载器不可用，尝试外部打开", Toast.LENGTH_SHORT).show();
            }

            openInExternalBrowser(url);
        });

        webView.loadUrl(TARGET_URL);
    }

    private void openInExternalBrowser(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "无法处理该下载链接", Toast.LENGTH_SHORT).show();
        }
    }

    private String escapeJs(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private class BlobDownloadBridge {
        @JavascriptInterface
        public void onError(String message) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "下载失败：" + message, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface
        public void saveBase64(String base64Data, String fileName, String mimeType) {
            runOnUiThread(() -> {
                if (base64Data == null || base64Data.isEmpty()) {
                    Toast.makeText(MainActivity.this, "导出数据为空，无法保存", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    byte[] bytes = Base64.decode(base64Data, Base64.DEFAULT);
                    String safeName = (fileName == null || fileName.trim().isEmpty())
                            ? "download.bin"
                            : fileName.replaceAll("[\\\\/:*?\"<>|]", "_");
                    String effectiveMime = (mimeType == null || mimeType.trim().isEmpty())
                            ? "application/octet-stream"
                            : mimeType;

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                        values.put(MediaStore.Downloads.MIME_TYPE, effectiveMime);
                        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                        if (uri != null) {
                            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                                if (os != null) os.write(bytes);
                            }
                            Toast.makeText(MainActivity.this, "已保存到下载目录：" + safeName, Toast.LENGTH_LONG).show();
                            return;
                        }
                    }

                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(bytes);
                    }
                    Toast.makeText(MainActivity.this, "已保存到下载目录：" + safeName, Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        if (requestCode == FILECHOOSER_RESULTCODE) {
            if (uploadMessage == null) return;
            uploadMessage.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, intent));
            uploadMessage = null;
        }
    }

    // 4. 拦截手机物理返回键：优先网页后退，到底后才退出 App
    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
