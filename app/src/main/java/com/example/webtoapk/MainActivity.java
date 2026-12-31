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
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new BlobDownloadBridge(), "AndroidBlobDownloader");

        // 1. 拦截特殊协议与注入 Blob 捕获脚本
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectBlobHook(view);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false;
                }
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    startActivity(intent);
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        // 2. 支持网页内 <input type="file"> 上传图片/相册/文件
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView,
                                             ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (uploadMessage != null) {
                    uploadMessage.onReceiveValue(null);
                    uploadMessage = null;
                }
                uploadMessage = filePathCallback;

                Intent intent = buildFileChooserIntent(fileChooserParams);
                try {
                    startActivityForResult(intent, FILECHOOSER_RESULTCODE);
                } catch (Exception e) {
                    clearUploadMessage();
                    Toast.makeText(MainActivity.this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });

        // 3. 普通直链走 DownloadManager；blob 走外部浏览器兜底（正常情况下已被 Hook 提前接管）
        webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url == null || url.isEmpty()) return;

            if (url.startsWith("blob:")) {
                openInExternalBrowser(url);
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
            } catch (Exception ignored) {
            }

            openInExternalBrowser(url);
        });

        webView.loadUrl(TARGET_URL);
    }

    private Intent buildFileChooserIntent(FileChooserParams params) {
        Intent contentIntent = new Intent(Intent.ACTION_GET_CONTENT);
        contentIntent.addCategory(Intent.CATEGORY_OPENABLE);

        String[] acceptTypes = (params != null) ? params.getAcceptTypes() : null;
        String mimeType = "*/*";
        if (acceptTypes != null && acceptTypes.length > 0) {
            StringBuilder sb = new StringBuilder();
            for (String t : acceptTypes) {
                if (t != null && !t.trim().isEmpty()) {
                    if (sb.length() > 0) sb.append(",");
                    sb.append(t.trim());
                }
            }
            if (sb.length() > 0) {
                mimeType = sb.toString();
            }
        }
        contentIntent.setType(mimeType.contains(",") ? "*/*" : mimeType);

        if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
            contentIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }

        Intent chooser = Intent.createChooser(contentIntent, "选择文件");
        if (params != null) {
            try {
                Intent systemIntent = params.createIntent();
                if (systemIntent != null && systemIntent.resolveActivity(getPackageManager()) != null) {
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{systemIntent});
                }
            } catch (Exception ignored) {
            }
        }
        return chooser;
    }

    private void clearUploadMessage() {
        if (uploadMessage != null) {
            try {
                uploadMessage.onReceiveValue(null);
            } catch (Exception ignored) {
            }
            uploadMessage = null;
        }
    }

    private void injectBlobHook(WebView view) {
        String js = "(function() {" +
                "if (window.__blobHookInstalled) return;" +
                "window.__blobHookInstalled = true;" +
                "const blobMap = new Map();" +
                "const origCreate = URL.createObjectURL;" +
                "URL.createObjectURL = function(obj) {" +
                "  const u = origCreate.apply(this, arguments);" +
                "  try { if (obj instanceof Blob) blobMap.set(u, obj); } catch (e) {}" +
                "  return u;" +
                "};" +
                "const origClick = HTMLAnchorElement.prototype.click;" +
                "HTMLAnchorElement.prototype.click = function() {" +
                "  const href = this.href || '';" +
                "  const fname = this.download || 'download.bin';" +
                "  if (href.startsWith('blob:') && blobMap.has(href)) {" +
                "    const blob = blobMap.get(href);" +
                "    const reader = new FileReader();" +
                "    reader.onloadend = function() {" +
                "      const res = reader.result || '';" +
                "      const idx = res.indexOf(',');" +
                "      const b64 = idx >= 0 ? res.slice(idx + 1) : '';" +
                "      if (b64 && window.AndroidBlobDownloader) {" +
                "        AndroidBlobDownloader.saveBase64(b64, fname, blob.type || 'application/octet-stream');" +
                "      }" +
                "    };" +
                "    reader.readAsDataURL(blob);" +
                "    return;" +
                "  }" +
                "  return origClick.apply(this, arguments);" +
                "};" +
                "})();";
        view.evaluateJavascript(js, null);
    }

    private void openInExternalBrowser(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "无法处理该下载链接", Toast.LENGTH_SHORT).show();
        }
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
        super.onActivityResult(requestCode, resultCode, intent);
        if (requestCode == FILECHOOSER_RESULTCODE) {
            if (uploadMessage == null) return;

            Uri[] results = null;
            if (resultCode == RESULT_OK && intent != null) {
                String dataString = intent.getDataString();
                if (dataString != null) {
                    results = new Uri[]{Uri.parse(dataString)};
                } else if (intent.getClipData() != null) {
                    int count = intent.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = intent.getClipData().getItemAt(i).getUri();
                    }
                }
                if (results == null) {
                    results = WebChromeClient.FileChooserParams.parseResult(resultCode, intent);
                }
            }

            uploadMessage.onReceiveValue(results);
            uploadMessage = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            clearUploadMessage();
            super.onBackPressed();
        }
    }
}
