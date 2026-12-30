package com.swp.bridge;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 幕启样式工坊（内嵌页面）：
 * 加载 assets/studio/style_studio.html（离线、无网络权限）。页面导出样式包 zip 时通过
 * StarfallStudio.importZip(name, base64) 把 zip 交给本 Activity，直接写入场景包的
 * StyleProvider 并切换使用，随后回调页面 window.__studioImported(json)。
 */
public class StudioActivity extends Activity {
    private static final String TAG = "StarfallStudio";
    private static final String PROVIDER = "content://com.swp.starfall.scene.styles";
    private static final int REQ_FILES = 2001;
    /** MainActivity 选中 .tendies 后转交本页自动解析时携带的 content uri。 */
    public static final String EXTRA_TENDIES_URI = "tendies_uri";
    /** 模块当前实际使用的深浅色（由 App 内主题模式解析后传入，而不是系统深浅色）。 */
    public static final String EXTRA_DARK = "studio_dark";
    /** 模块是否开启了「全局流光」背景，开启时页面使用极光渐变 + 毛玻璃卡片。 */
    public static final String EXTRA_GLOW = "studio_glow";

    private WebView web;
    private ValueCallback<Uri[]> pendingFiles;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile byte[] pendingTendies;
    private volatile String pendingTendiesName;
    private boolean pageReady;
    private boolean tendiesOpened;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 工坊页面跟随模块 App 的设置（深浅色 + 全局流光），而不是系统深浅色：
        // 浅色底 #F2F2F2 / 深色纯黑；流光模式下底色改为极光渐变基色并让卡片半透明（HTML 侧用 CSS 复刻）。
        boolean sysNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        Intent intent = getIntent();
        boolean night = intent != null && intent.hasExtra(EXTRA_DARK)
                ? intent.getBooleanExtra(EXTRA_DARK, sysNight) : sysNight;
        boolean glow = intent != null && intent.getBooleanExtra(EXTRA_GLOW, false);
        final int bg = night ? (glow ? 0xFF0B1020 : 0xFF000000) : (glow ? 0xFFF5F3F8 : 0xFFF2F2F2);
        final boolean darkTheme = night;
        try {
            // 与 Compose 其余页面一致的 edge-to-edge：内容铺到状态栏/导航栏下方，由根布局按 insets 留白
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            WindowInsetsController ic = getWindow().getInsetsController();
            if (ic != null) {
                int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ic.setSystemBarsAppearance(darkTheme ? 0 : lightBars, lightBars);
            }
        } catch (Throwable ignored) {
        }
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
        });
        try {
            web = new WebView(this);
            WebSettings ws = web.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setAllowFileAccess(true);
            ws.setAllowContentAccess(true);
            try {
                ws.setAllowFileAccessFromFileURLs(true);
            } catch (Throwable ignored) {
            }
            try {
                ws.setAllowUniversalAccessFromFileURLs(false);
            } catch (Throwable ignored) {
            }
            ws.setUseWideViewPort(false);
            ws.setLoadWithOverviewMode(false);
            ws.setTextZoom(100);
            web.setBackgroundColor(bg);
            web.addJavascriptInterface(new Bridge(), "StarfallStudio");
            web.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    pageReady = true;
                    tryOpenPendingTendies();
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri u = request == null ? null : request.getUrl();
                    if (u == null || "file".equals(u.getScheme())) return false;
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u));
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            });
            web.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                                 FileChooserParams params) {
                    if (pendingFiles != null) {
                        try {
                            pendingFiles.onReceiveValue(null);
                        } catch (Throwable ignored) {
                        }
                        pendingFiles = null;
                    }
                    pendingFiles = callback;
                    try {
                        Intent i = params.createIntent();
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                        }
                        startActivityForResult(Intent.createChooser(i, "选择图片"), REQ_FILES);
                    } catch (Throwable t) {
                        Log.w(TAG, "file chooser failed", t);
                        pendingFiles = null;
                        try {
                            callback.onReceiveValue(null);
                        } catch (Throwable ignored) {
                        }
                        return false;
                    }
                    return true;
                }
            });
            // 通过 hash 传入主题与流光模式，HTML 在解析 CSS 前同步读取，避免首帧闪烁
            web.loadUrl("file:///android_asset/studio/style_studio.html#theme="
                    + (night ? "dark" : "light") + "&glow=" + (glow ? "1" : "0"));
            handleTendiesIntent();
            root.addView(web, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            Log.e(TAG, "webview init failed", t);
            Toast.makeText(this, "无法打开创作页面：" + t, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        setContentView(root);
    }

    private void handleTendiesIntent() {
        Intent it = getIntent();
        String us = it == null ? null : it.getStringExtra(EXTRA_TENDIES_URI);
        if (us == null || us.isEmpty()) return;
        final Uri uri = Uri.parse(us);
        String nm = uri.getLastPathSegment();
        if (nm != null) {
            int k = Math.max(nm.lastIndexOf('/'), nm.lastIndexOf(':'));
            if (k >= 0) nm = nm.substring(k + 1);
            try {
                nm = java.net.URLDecoder.decode(nm, "UTF-8");
            } catch (Throwable ignored) {
            }
        }
        pendingTendiesName = (nm == null || nm.isEmpty()) ? "import.tendies" : nm;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("无法读取文件");
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int r;
                    long total = 0;
                    while ((r = in.read(buf)) > 0) {
                        total += r;
                        if (total > 128L * 1024 * 1024) throw new Exception("文件过大（>128MB）");
                        bos.write(buf, 0, r);
                    }
                    in.close();
                    pendingTendies = bos.toByteArray();
                    Log.i(TAG, "pending tendies " + pendingTendiesName + " bytes=" + pendingTendies.length);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            tryOpenPendingTendies();
                        }
                    });
                } catch (final Throwable t) {
                    Log.w(TAG, "read tendies failed", t);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(StudioActivity.this, "读取 .tendies/.tendiex 失败：" + t.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "studio-tendies").start();
    }

    private void tryOpenPendingTendies() {
        if (!pageReady || tendiesOpened || pendingTendies == null || web == null) return;
        tendiesOpened = true;
        try {
            web.evaluateJavascript("window.__studioOpenTendies && window.__studioOpenTendies()", null);
        } catch (Throwable t) {
            Log.w(TAG, "open tendies js failed", t);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILES || pendingFiles == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                result = new Uri[n];
                for (int i = 0; i < n; i++) {
                    result[i] = data.getClipData().getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        try {
            pendingFiles.onReceiveValue(result);
        } catch (Throwable ignored) {
        }
        pendingFiles = null;
    }

    @Override
    protected void onDestroy() {
        if (pendingFiles != null) {
            try {
                pendingFiles.onReceiveValue(null);
            } catch (Throwable ignored) {
            }
            pendingFiles = null;
        }
        try {
            if (web != null) {
                web.loadUrl("about:blank");
                web.destroy();
            }
        } catch (Throwable ignored) {
        }
        web = null;
        super.onDestroy();
    }

    /** 供页面调用的桥接（JS 线程回调，耗时操作自己开线程）。 */
    private class Bridge {
        @JavascriptInterface
        public void log(String msg) {
            Log.i(TAG, "JS " + msg);
        }

        @JavascriptInterface
        public void close() {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    setResult(RESULT_OK);
                    finish();
                }
            });
        }

        @JavascriptInterface
        public int pendingTendiesSize() {
            byte[] b = pendingTendies;
            return b == null ? 0 : b.length;
        }

        @JavascriptInterface
        public String pendingTendiesName() {
            String n = pendingTendiesName;
            return n == null ? "import.tendies" : n;
        }

        @JavascriptInterface
        public String readPendingTendies(int offset, int len) {
            byte[] b = pendingTendies;
            if (b == null || offset < 0 || len <= 0 || offset >= b.length) return "";
            int n = Math.min(len, b.length - offset);
            return Base64.encodeToString(b, offset, n, Base64.NO_WRAP);
        }

        @JavascriptInterface
        public void clearPendingTendies() {
            pendingTendies = null;
        }

        /**
         * 工坊导入 .tendies 时遇到 WebView 解不了的图片（HEIC/HEIF）就交给这里：
         * 用系统 BitmapFactory（Android 8+ 支持 HEIF）解码，压成 JPEG/PNG 再还给页面。
         * 返回 "J:<base64>"（无透明通道用 JPEG）或 "P:<base64>"（有 alpha 用 PNG）；失败返回空串。
         */
        @JavascriptInterface
        public String decodeImageBase64(String base64) {
            try {
                byte[] data = Base64.decode(base64, Base64.DEFAULT);
                Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length);
                if (bm == null) return "";
                int w = bm.getWidth(), h = bm.getHeight();
                int max = Math.max(w, h);
                if (max > 2048) {
                    float k = 2048f / max;
                    Bitmap sc = Bitmap.createScaledBitmap(bm, Math.max(1, Math.round(w * k)),
                            Math.max(1, Math.round(h * k)), true);
                    if (sc != bm) { bm.recycle(); bm = sc; }
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                boolean alpha = bm.hasAlpha();
                Bitmap.CompressFormat fmt = alpha ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG;
                boolean ok = bm.compress(fmt, alpha ? 100 : 92, bos);
                bm.recycle();
                if (!ok || bos.size() == 0) return "";
                return (alpha ? "P:" : "J:") + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } catch (Throwable t) {
                Log.w(TAG, "decodeImageBase64 failed", t);
                return "";
            }
        }

        @JavascriptInterface
        public void importZip(final String filename, final String base64) {
            Log.i(TAG, "importZip " + filename + " b64len=" + (base64 == null ? 0 : base64.length()));
            if (base64 == null || base64.isEmpty()) {
                deliver("{\"ok\":false,\"msg\":\"样式包为空\"}");
                return;
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String result;
                    try {
                        byte[] zip = Base64.decode(base64, Base64.DEFAULT);
                        ContentResolver cr = getContentResolver();
                        OutputStream out = cr.openOutputStream(Uri.parse(PROVIDER + "/import"), "w");
                        if (out == null) throw new Exception("场景包未响应导入请求");
                        out.write(zip);
                        out.close();
                        Bundle res = cr.call(Uri.parse(PROVIDER), "import_commit", null, null);
                        JSONObject o = new JSONObject();
                        if (res != null && res.getBoolean("ok", false)) {
                            String id = res.getString("id", "");
                            String name = res.getString("name", id);
                            Bundle sel = cr.call(Uri.parse(PROVIDER), "select", id, null);
                            boolean selected = sel != null && sel.getBoolean("ok", false);
                            o.put("ok", true);
                            o.put("id", id);
                            o.put("name", name);
                            o.put("selected", selected);
                            Log.i(TAG, "import ok id=" + id + " name=" + name
                                    + " selected=" + selected + " bytes=" + zip.length);
                        } else {
                            o.put("ok", false);
                            o.put("msg", res == null ? "场景包未响应" : res.getString("error", "导入失败"));
                        }
                        result = o.toString();
                    } catch (Throwable t) {
                        Log.w(TAG, "import failed", t);
                        try {
                            JSONObject o = new JSONObject();
                            o.put("ok", false);
                            o.put("msg", String.valueOf(t.getMessage() == null ? t : t.getMessage()));
                            result = o.toString();
                        } catch (Throwable e) {
                            result = "{\"ok\":false,\"msg\":\"导入失败\"}";
                        }
                    }
                    final String r = result;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            deliver(r);
                        }
                    });
                }
            }, "studio-import").start();
        }
    }

    private void deliver(String json) {
        WebView w = web;
        if (w == null) return;
        try {
            w.evaluateJavascript("window.__studioImported && window.__studioImported("
                    + JSONObject.quote(json) + ")", null);
        } catch (Throwable t) {
            Log.w(TAG, "evaluateJavascript failed", t);
        }
    }
}
