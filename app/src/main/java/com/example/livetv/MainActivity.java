package com.example.livetv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {

    // ===================== 设置区 =====================
    /** 无上师电视台 YouTube 直播频道 (Live SupremeMasterTV) */
    static final String CHANNEL_ID = "UC2dULJJ_G6TTNjsunSxP7ag";

    /** 左边「放大镜」：只把最左边那行繁体中文字幕放大，直播画面本身大小不变。
     *  遥控器：上/下 = 字幕大小，左/右 = 对准字幕位置，确定 = 开/关放大镜。会自动记住。 */
    static final float DEFAULT_MAG_SCALE = 1.8f;   // 放大倍数
    static final float DEFAULT_MAG_X = 0.05f;      // 繁体字幕在画面左边的位置（画面宽度的比例）
    // =================================================

    static final String ORIGIN = "https://livetv.local";
    static final String FALLBACK_URL = "https://m.youtube.com/watch?v=ZzWBpGwKoaI";

    static final long CHECK_EVERY_MS = 30000;   // 每 30 秒检查一次
    static final long STALL_LIMIT_MS = 90000;   // 超过 90 秒没在播放就重新载入

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View customView;

    private boolean fallback = false;   // true = 改用 YouTube 手机网页播放
    private int embedFails = 0;
    private int fallbackStalls = 0;
    private long lastPlaying;

    private float magScale;
    private float magX;
    private boolean magOn;

    private boolean askedHome = false;

    /** 播放画面是否正显示在最前面（给背景服务判断用） */
    static volatile boolean visible = false;

    private int backTaps = 0;
    private long firstBackTap = 0;

    // ---------- 生命周期 ----------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(false);   // 遥控器方向键不会点到网页上的东西
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        KeepAliveService.start(this);
        magScale = getPreferences(MODE_PRIVATE).getFloat("magScale2", DEFAULT_MAG_SCALE);
        magX = getPreferences(MODE_PRIVATE).getFloat("magX2", DEFAULT_MAG_X);
        magOn = getPreferences(MODE_PRIVATE).getBoolean("magOn", true);
        setupWebView();
        showWebViewVersion();
    }

    /** 开启时在画面下方显示 WebView 版本，方便排查问题 */
    private void showWebViewVersion() {
        String ver = "未知";
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) ver = p.versionName;
            }
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "WebView 版本：" + ver, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        loadPlayer();
        handler.removeCallbacks(watchdog);
        handler.postDelayed(watchdog, CHECK_EVERY_MS);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        hideSystemBars();
        web.onResume();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                askToBeHome();
            }
        }, 8000);
    }

    /** 本 App 是不是电视的「主页」 */
    private boolean isDefaultHome() {
        Intent h = new Intent(Intent.ACTION_MAIN);
        h.addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = getPackageManager()
                .resolveActivity(h, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    /** 还不是主页的话，询问要不要设为主页（开机、待机唤醒都会直接进到这里） */
    private void askToBeHome() {
        if (askedHome || isFinishing() || isDefaultHome()) return;
        askedHome = true;
        new android.app.AlertDialog.Builder(this)
                .setTitle("开机自动播放")
                .setMessage("要让电视一开机就直接播放，请把「无上师电视台」设为主页。\n\n"
                        + "按「去设定」后，在列表里选「无上师电视台」。")
                .setPositiveButton("去设定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        openHomeSettings();
                    }
                })
                .setNegativeButton("以后再说", null)
                .show();
    }

    private void openHomeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
            return;
        } catch (Exception ignored) {
        }
        try {
            // 没有主页设定画面的电视：直接叫出「选择主页」
            Intent h = new Intent(Intent.ACTION_MAIN);
            h.addCategory(Intent.CATEGORY_HOME);
            startActivity(Intent.createChooser(h, "选择主页"));
            return;
        } catch (Exception ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        // 离开画面（例如进入设置）时停止播放，回来时重新载入
        handler.removeCallbacksAndMessages(null);
        web.loadUrl("about:blank");
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (web != null) {
            root.removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---------- WebView ----------

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // 允许有声自动播放
        s.setSupportMultipleWindows(false);             // 不开新窗口
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "Android");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return blockNavigation(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return blockNavigation(request.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                // 网络断线：10 秒后重试
                scheduleReload(10000);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (fallback) view.evaluateJavascript(fullscreenJs(), null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public Bitmap getDefaultVideoPoster() {
                // 去掉部分电视上的灰色播放图标
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                customView = view;
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
            }

            @Override
            public void onHideCustomView() {
                if (customView != null) {
                    root.removeView(customView);
                    customView = null;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }
        });
    }

    /** 只允许停留在 YouTube，点到其他链接一律挡下，不会跳走 */
    private boolean blockNavigation(String url) {
        if (!fallback) return true;   // 嵌入播放模式：完全不允许换页
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        boolean ok = scheme.startsWith("http")
                && (host.equals("youtube.com") || host.endsWith(".youtube.com")
                || host.endsWith(".google.com"));
        return !ok;
    }

    private void loadPlayer() {
        handler.removeCallbacks(reloadTask);
        lastPlaying = SystemClock.elapsedRealtime();
        if (embedFails >= 2) {
            loadFallback();
            return;
        }
        fallback = false;
        String html = readAsset("player.html")
                .replace("__CHANNEL__", CHANNEL_ID)
                .replace("__ORIGIN__", ORIGIN)
                .replace("__MAG_ON__", magOn ? "true" : "false")
                .replace("__MAG_SCALE__", String.valueOf(magScale))
                .replace("__MAG_X__", String.valueOf(magX));
        web.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "utf-8", null);
    }

    private void loadFallback() {
        fallback = true;
        fallbackStalls = 0;
        lastPlaying = SystemClock.elapsedRealtime();
        web.loadUrl(FALLBACK_URL);
    }

    private final Runnable reloadTask = new Runnable() {
        @Override
        public void run() {
            loadPlayer();
        }
    };

    private void scheduleReload(long delayMs) {
        handler.removeCallbacks(reloadTask);
        handler.postDelayed(reloadTask, delayMs);
    }

    // ---------- 看门狗：卡住、断线、直播中断时自动恢复 ----------

    static final String CHECK_JS =
            "(function(){var v=document.querySelector('video');"
            + "if(!v)return '0';"
            + "if(v.paused){try{v.play();}catch(e){}return '0';}"
            + "return '1';})()";

    private String fullscreenJs() {
        return "(function(){var s=document.getElementById('livetv-style');"
                + "if(!s){s=document.createElement('style');s.id='livetv-style';document.head.appendChild(s);}"
                + "s.textContent='video{position:fixed!important;top:0!important;left:0!important;"
                + "width:100vw!important;height:100vh!important;z-index:2147483647!important;"
                + "background:#000!important;object-fit:contain!important}';})()";
    }

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!fallback) {
                if (SystemClock.elapsedRealtime() - lastPlaying > STALL_LIMIT_MS) {
                    embedFails++;
                    loadPlayer();
                }
            } else {
                web.evaluateJavascript(fullscreenJs(), null);
                web.evaluateJavascript(CHECK_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if ("\"1\"".equals(v)) {
                            fallbackStalls = 0;
                        } else if (++fallbackStalls >= 4) {
                            loadFallback();
                        }
                    }
                });
            }
            handler.postDelayed(this, CHECK_EVERY_MS);
        }
    };

    /** 网页里的播放器回报状态 */
    class Bridge {
        @JavascriptInterface
        public void state(final String s) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if ("1".equals(s)) {                 // 正在播放
                        lastPlaying = SystemClock.elapsedRealtime();
                        embedFails = 0;
                    } else if ("0".equals(s)) {          // 直播结束
                        scheduleReload(30000);
                    }
                }
            });
        }

        @JavascriptInterface
        public void error(final String code) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    // 不允许嵌入 / 播放器载入失败 → 改用 YouTube 手机网页
                    embedFails = 2;
                    loadFallback();
                }
            });
        }
    }

    // ---------- 遥控器 ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        switch (k) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
                return super.dispatchKeyEvent(e);   // 音量、电源照常
            case KeyEvent.KEYCODE_DPAD_UP:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0.1f, 0f);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(-0.1f, 0f);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0f, -0.005f);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0f, 0.005f);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getAction() == KeyEvent.ACTION_UP) toggleMag();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (e.getAction() == KeyEvent.ACTION_UP) onBackTap();
                return true;
            default:
                return true;   // 其他按键（换台、暂停等）全部忽略
        }
    }

    /** 上下键调整字幕放大倍数（1.0～3.0），左右键微调对准位置 */
    private void changeMag(float dScale, float dX) {
        if (!magOn) return;
        magScale = Math.round((magScale + dScale) * 10f) / 10f;
        if (magScale < 1.0f) magScale = 1.0f;
        if (magScale > 3.0f) magScale = 3.0f;
        magX = Math.round((magX + dX) * 1000f) / 1000f;
        if (magX < 0f) magX = 0f;
        if (magX > 0.3f) magX = 0.3f;
        getPreferences(MODE_PRIVATE).edit()
                .putFloat("magScale2", magScale).putFloat("magX2", magX).apply();
        if (!fallback) web.evaluateJavascript("layout(" + magScale + "," + magX + ")", null);
        Toast.makeText(this, "字幕放大 " + magScale + " 倍　位置 " + Math.round(magX * 1000) / 10f + "%",
                Toast.LENGTH_SHORT).show();
    }

    /** 确定键：开 / 关左边的字幕放大镜 */
    private void toggleMag() {
        magOn = !magOn;
        getPreferences(MODE_PRIVATE).edit().putBoolean("magOn", magOn).apply();
        Toast.makeText(this, magOn ? "字幕放大：开" : "字幕放大：关", Toast.LENGTH_SHORT).show();
        loadPlayer();
    }

    /** 隐藏出口：4 秒内连按返回键 5 次，打开「选择主页」，可改回电视原本的主页 */
    private void onBackTap() {
        long now = SystemClock.elapsedRealtime();
        if (now - firstBackTap > 4000) {
            firstBackTap = now;
            backTaps = 0;
        }
        backTaps++;
        if (backTaps >= 5) {
            backTaps = 0;
            openHomeSettings();   // 可改回电视原本的主页
        } else if (backTaps >= 3) {
            Toast.makeText(this, "再按 " + (5 - backTaps) + " 次返回键，可更换主页", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- 工具 ----------

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private String readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
