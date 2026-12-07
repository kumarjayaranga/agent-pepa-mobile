package app.agentpepa;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.TypedValue;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowInsetsController;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Agent Pepa: her Control Room, full screen, as an app.
 * Opening the app wakes Pepa (Termux runs ~/bin/pepa-up); closing it lets her sleep after 10 minutes
 * (the page stops calling her while the app is in the background).
 * Only Pepa's own page (127.0.0.1:8790) and her desktop viewer (localhost:6085) open inside; other links go to the browser.
 */
public class MainActivity extends Activity {
    static final String BASE = "http://127.0.0.1:8790";
    static final String HOME = BASE + "/";
    static final String RUN_PERM = "com.termux.permission.RUN_COMMAND";
    static final int REQ_PERM = 7, REQ_FILE = 8, REQ_VOICE = 9;
    static final int CYAN = 0xFF6FD6EE, GOLD = 0xFFFFB21E, TEXT = 0xFFE2F1F3, MUTED = 0xFF93B8BE, FRAME = 0xFF0A1213;

    final Handler ui = new Handler(Looper.getMainLooper());
    WebView web;
    View splash;
    TextView status;
    View ring;                    // the emblem's rings on the waking screen
    boolean ringBusy = true;      // they turn while she is waking
    Button retry;
    boolean pageLoaded = false;   // the Control Room has been loaded into the WebView
    int waking = 0;               // increases on each wake attempt; a newer attempt cancels an older one
    ValueCallback<Uri[]> fileCb;
    boolean voiceAsked = false;  // "Hey Pepa" set-up runs once the page is on screen
    int voiceStep = 0;           // 2 = sent him to the overlay setting, 3 = to the battery one: carry on when he comes back

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(FRAME);
        web = new WebView(this);
        setupWeb();
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        splash = buildSplash();
        root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        fullScreen(root);
        check();
        handleIntent(getIntent());
        Glow.start(this);   // screen edges glow while Pepa works, over any app
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleIntent(i);
    }

    /* ---------- "Hey Pepa": switched on from the app; the shortcut and the notification turn it on/off ---------- */
    void handleIntent(Intent i) {
        String a = i == null ? null : i.getAction();
        if (a == null) return;
        if ("app.agentpepa.VOICE_TOGGLE".equals(a)) a = VoiceService.running ? "app.agentpepa.VOICE_OFF" : "app.agentpepa.VOICE_ON";
        SharedPreferences p = VoiceService.prefs(this);
        if ("app.agentpepa.VOICE_ON".equals(a)) {
            p.edit().putBoolean("voice", true).putBoolean("askedMic", false).apply();
            voiceAsked = true;
            voiceSetup();
            Toast.makeText(this, "\"Hey Pepa\" is on", Toast.LENGTH_SHORT).show();
        } else if ("app.agentpepa.VOICE_OFF".equals(a)) {
            p.edit().putBoolean("voice", false).apply();
            stopService(new Intent(this, VoiceService.class));
            Toast.makeText(this, "\"Hey Pepa\" is off", Toast.LENGTH_SHORT).show();
        }
        setIntent(new Intent());
    }

    void voiceSetup() {
        if (!VoiceService.wanted(this)) return;
        SharedPreferences p = VoiceService.prefs(this);
        java.util.List<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(android.Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty() && !p.getBoolean("askedMic", false)) {
            p.edit().putBoolean("askedMic", true).apply();
            requestPermissions(need.toArray(new String[0]), REQ_VOICE);
            return;
        }
        voiceNext();
    }

    void voiceNext() {
        voiceStep = 0;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        if (!VoiceService.running) VoiceService.start(this);
        SharedPreferences p = VoiceService.prefs(this);
        if (!Settings.canDrawOverlays(this) && !p.getBoolean("askedOverlay", false)) {
            p.edit().putBoolean("askedOverlay", true).apply();
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Let Pepa pop up")
                    .setMessage("So \"Hey Pepa\" can open over other apps and the lock screen, turn on "
                            + "\"Display over other apps\" for Agent Pepa on the next screen, then come back.")
                    .setPositiveButton("OPEN SETTING", (d, w) -> {
                        voiceStep = 2;
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    })
                    .setNegativeButton("NOT NOW", (d, w) -> voiceNext())
                    .show();
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName()) && !p.getBoolean("askedBattery", false)) {
            p.edit().putBoolean("askedBattery", true).apply();
            voiceStep = 3;
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) { voiceStep = 0; }
        }
    }

    /* ---------- full screen: no clock/battery bar, no navigation bar (a swipe from the edge shows them for a moment) ---------- */
    void fullScreen(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
            // the keyboard: shrink the page so the message bar sits right above it
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                int ime = ins.getInsets(WindowInsets.Type.ime()).bottom;
                v.setPadding(0, 0, 0, ime);
                return ins;
            });
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) c.hide(WindowInsets.Type.systemBars());
        }
    }

    /** The screen's real shape for the page: rounded-corner radius (top, bottom) and the camera hole's height, in CSS px.
     *  The page keeps its corner keys and dock inside the curve, the way iPhone apps do. */
    void screenShape() {
        if (Build.VERSION.SDK_INT < 31) return;
        WindowInsets wi = getWindow().getDecorView().getRootWindowInsets();
        if (wi == null) return;
        float d = getResources().getDisplayMetrics().density;
        android.view.RoundedCorner tl = wi.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT);
        android.view.RoundedCorner bl = wi.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
        android.view.DisplayCutout cut = wi.getDisplayCutout();
        int top = tl == null ? 0 : Math.round(tl.getRadius() / d), bot = bl == null ? 0 : Math.round(bl.getRadius() / d);
        int hole = cut == null ? 0 : Math.round(cut.getSafeInsetTop() / d);
        web.evaluateJavascript("(function(s){s.setProperty('--corner-t','" + top + "px');s.setProperty('--corner-b','" + bot
                + "px');s.setProperty('--cut-top','" + hole + "px');document.documentElement.classList.add('app')})(document.documentElement.style)", null);
    }

    /* ---------- the page ---------- */
    void setupWeb() {
        WebView.setWebContentsDebuggingEnabled(true);   // only reachable over USB debugging (adb)
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
        s.setTextZoom(100);
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " AgentPepaApp/1");
        web.setBackgroundColor(FRAME);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (isOurs(u)) return false;
                openOutside(u);
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (url != null && url.startsWith(BASE)) { hideSplash(); screenShape(); }
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) { pageLoaded = false; check(); }   // she went to sleep or the page failed: wake her
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    Intent i = p.createIntent();
                    if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(i, REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    cb.onReceiveValue(null);
                    return false;
                }
                return true;
            }
        });

        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            try {
                String name = URLUtil.guessFileName(url, disposition, mime);
                DownloadManager.Request q = new DownloadManager.Request(Uri.parse(url));
                q.setMimeType(mime);
                q.setTitle(name);
                q.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                q.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(q);
                Toast.makeText(this, "Saving " + name + " to Downloads", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Could not download: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    static boolean isOurs(Uri u) {
        String h = u.getHost();
        if (h == null || !"http".equals(u.getScheme())) return false;
        int port = u.getPort();
        boolean local = h.equals("127.0.0.1") || h.equals("localhost");
        return local && (port == 8790 || port == 6085);
    }

    void openOutside(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app can open " + u, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && fileCb != null) {
            Uri[] picked = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    picked = new Uri[n];
                    for (int i = 0; i < n; i++) picked[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    picked = new Uri[]{data.getData()};
                }
            }
            fileCb.onReceiveValue(picked);
            fileCb = null;
        }
    }

    /* ---------- waking Pepa ---------- */
    /** Is her bot answering? (network: never on the main thread) */
    static boolean up() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + "/api/status").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(2500);
            return c.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Show the page if she is up; otherwise wake her. */
    void check() {
        final int token = ++waking;
        new Thread(() -> {
            boolean ok = up();
            ui.post(() -> {
                if (token != waking) return;
                if (ok) showPage();
                else wake();
            });
        }).start();
    }

    void showPage() {
        if (!pageLoaded) {
            pageLoaded = true;
            setStatus("Opening the Control Room…", true);
            web.loadUrl(HOME);
        } else {
            hideSplash();
        }
    }

    void wake() {
        pageLoaded = false;
        showSplash();
        if (checkSelfPermission(RUN_PERM) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Pepa needs your OK to start herself in Termux.\nTap Allow on the next screen.", false);
            requestPermissions(new String[]{RUN_PERM}, REQ_PERM);
            return;
        }
        setStatus("Waking Pepa…", true);
        if (!Bot.startTermux(this)) {   // shared guard with the voice pop-up: a second start while she boots would make two
            setStatus("Termux isn't installed or won't start.\nOpen Termux once, then tap RETRY.", false);
            return;
        }
        final int token = ++waking;
        final long until = System.currentTimeMillis() + 90_000;
        new Thread(() -> {
            while (token == waking && System.currentTimeMillis() < until) {
                if (up()) { ui.post(() -> { if (token == waking) showPage(); }); return; }
                try { Thread.sleep(800); } catch (InterruptedException e) { return; }
                long left = (until - System.currentTimeMillis()) / 1000;
                if (left < 75) ui.post(() -> { if (token == waking) setStatus("Waking Pepa… (her Ubuntu is starting)", true); });
            }
            ui.post(() -> {
                if (token == waking) setStatus("Pepa didn't wake up.\nOpen Termux once (it may have been stopped), then tap RETRY.", false);
            });
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_VOICE) { voiceNext(); return; }
        if (req != REQ_PERM) return;
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
            wake();
        } else if (!shouldShowRequestPermissionRationale(RUN_PERM)) {
            setStatus("To let Pepa start herself, open App info → Permissions → Additional permissions → "
                    + "Run commands in Termux environment → Allow. Then tap RETRY.", false);
            retry.setText("OPEN APP INFO");
            retry.setOnClickListener(v -> {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                retry.setText("RETRY");
                retry.setOnClickListener(w -> wake());
            });
        } else {
            setStatus("Pepa can't start herself without that OK.\nTap RETRY to ask again.", false);
        }
    }

    /* ---------- the waking screen: the first frame of the page's start-up (ui/v6-phone.css "START-UP") ----------
       Same dark backdrop, thin rules and corner marks, the emblem in the same place and size with its rings, the name
       under it: when the page takes over, only the checks appear; nothing jumps. Sizes are in dp = the page's CSS px. */
    static float pbY(float hDp) { return Math.max(58f, Math.min(hDp / 2f - 189f, hDp - 569f)); }   // top of the ring box, like --pb-y

    View buildSplash() {
        final float d = getResources().getDisplayMetrics().density;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final FrameLayout box = new FrameLayout(this) {
            @Override protected void dispatchDraw(Canvas c) {
                int w = getWidth(), h = getHeight();
                float gy = (pbY(h / d) + 102f) * d;
                p.setStyle(Paint.Style.FILL);
                p.setShader(new LinearGradient(0, 0, 0, h, new int[]{0xFF0A1213, 0xFF0B1B20, 0xFF0A1213}, new float[]{0f, .58f, 1f}, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                p.setShader(new RadialGradient(w / 2f, gy, 300f * d, 0x296FD6EE, 0x006FD6EE, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                float[] xs = {.09f, .37f, .72f, .93f}, hs = {.46f, .30f, .26f, .40f};
                for (int i = 0; i < 4; i++) {   // the tall thin rules
                    float rh = h * hs[i], x = w * xs[i];
                    p.setShader(new LinearGradient(0, 0, 0, rh, new int[]{0x33C4E8EE, 0x00C4E8EE, 0x00C4E8EE}, new float[]{0f, .7f, 1f}, Shader.TileMode.CLAMP));
                    c.drawRect(x, 0, x + Math.max(1f, d * .6f), rh, p);
                }
                p.setShader(null);
                // corner marks that follow the screen's own curve
                float rt = 28f, rb = 28f;
                if (Build.VERSION.SDK_INT >= 31 && getRootWindowInsets() != null) {
                    android.view.RoundedCorner tl = getRootWindowInsets().getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT);
                    android.view.RoundedCorner bl = getRootWindowInsets().getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
                    if (tl != null && tl.getRadius() > 0) rt = tl.getRadius() / d;
                    if (bl != null && bl.getRadius() > 0) rb = bl.getRadius() / d;
                }
                float m = 12f * d, len = 30f * d;
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(1f, d * .6f)); p.setColor(0x738CC3CF);
                for (int k = 0; k < 4; k++) {
                    boolean right = (k & 1) == 1, bottom = k > 1;
                    float r = Math.min(len, Math.max(8f, (bottom ? rb : rt) - 12f) * d);
                    float x0 = right ? w - m : m, y0 = bottom ? h - m : m, sx = right ? -1f : 1f, sy = bottom ? -1f : 1f;
                    Path path = new Path();
                    path.moveTo(x0, y0 + sy * len);
                    path.lineTo(x0, y0 + sy * r);
                    path.quadTo(x0, y0, x0 + sx * r, y0);
                    path.lineTo(x0 + sx * len, y0);
                    c.drawPath(path, p);
                }
                super.dispatchDraw(c);
            }
        };
        box.setWillNotDraw(false);
        box.setBackgroundColor(FRAME);
        box.setClickable(true);

        final LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(col, new FrameLayout.LayoutParams(-1, -1));
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int top = Math.round(pbY((b - t) / d) * d);
            if (col.getPaddingTop() != top) col.setPadding(0, top, 0, 0);
        });

        // the emblem with its rings (they turn while she is waking)
        final DashPathEffect ticks = new DashPathEffect(new float[]{3f * d, 9f * d}, 0f);
        final DashPathEffect dashes = new DashPathEffect(new float[]{44f * d, 14f * d, 6f * d, 14f * d}, 0f);
        final Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
        rp.setStyle(Paint.Style.STROKE);
        ring = new View(this) {
            @Override protected void onDraw(Canvas c) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                long t = SystemClock.uptimeMillis();
                rp.setPathEffect(null); rp.setStrokeWidth(3f * d); rp.setColor(0xFF1F4650);
                c.drawCircle(cx, cy, 88f * d, rp);
                c.save(); c.rotate(ringBusy ? (t % 2200L) * 360f / 2200f : 0f, cx, cy);
                rp.setPathEffect(ticks); rp.setStrokeWidth(2f * d); rp.setColor(0xCC6FD6EE);
                c.drawCircle(cx, cy, 99f * d, rp); c.restore();
                c.save(); c.rotate(ringBusy ? -(t % 6000L) * 360f / 6000f : 0f, cx, cy);
                rp.setPathEffect(dashes); rp.setStrokeWidth(1.5f * d); rp.setColor(0xA6FFB21E);
                c.drawCircle(cx, cy, 81f * d, rp); c.restore();
                if (ringBusy && isShown()) postInvalidateOnAnimation();
            }
        };
        FrameLayout core = new FrameLayout(this);
        core.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        ImageView em = new ImageView(this);
        em.setImageResource(R.drawable.emblem);
        core.addView(em, new FrameLayout.LayoutParams(Math.round(196 * d), Math.round(196 * d), Gravity.CENTER));   // this picture has wider empty edges than the page's: 196 here looks like its 150
        col.addView(core, new LinearLayout.LayoutParams(Math.round(204 * d), Math.round(204 * d)));

        TextView name = new TextView(this);
        name.setText("AGENT PEPA");
        name.setTextColor(TEXT);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        name.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        name.setLetterSpacing(0.3f);
        name.setGravity(Gravity.CENTER);
        name.setIncludeFontPadding(false);
        name.setPadding(Math.round(6 * d), Math.round(8 * d), 0, 0);
        col.addView(name);

        TextView sub = new TextView(this);
        sub.setText("FACTORY // CONTROL ROOM");
        sub.setTextColor(MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        sub.setTypeface(Typeface.MONOSPACE);
        sub.setLetterSpacing(0.25f);
        sub.setGravity(Gravity.CENTER);
        sub.setIncludeFontPadding(false);
        sub.setPadding(Math.round(3 * d), Math.round(6 * d), 0, 0);
        col.addView(sub);

        // where the page shows the step it is checking
        status = new TextView(this);
        status.setTextColor(0xFFB9E2EA);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        status.setTypeface(Typeface.MONOSPACE);
        status.setLetterSpacing(0.06f);
        status.setLineSpacing(0f, 1.35f);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Math.round(28 * d), Math.round(24 * d), Math.round(28 * d), 0);
        col.addView(status);

        retry = new Button(this);
        retry.setText("RETRY");
        retry.setTextColor(FRAME);
        retry.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        retry.setBackgroundTintList(ColorStateList.valueOf(GOLD));
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> { Bot.lastStart = 0; wake(); });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Math.round(20 * d);
        col.addView(retry, bp);
        return box;
    }

    void setStatus(String text, boolean busy) {
        status.setText(text);
        ringBusy = busy; ring.setAlpha(busy ? 1f : .45f); ring.invalidate();
        retry.setVisibility(busy ? View.GONE : View.VISIBLE);
    }

    void showSplash() {
        splash.animate().cancel();
        splash.setAlpha(1f);
        splash.setVisibility(View.VISIBLE);
    }

    void hideSplash() {
        if (!voiceAsked) { voiceAsked = true; ui.postDelayed(this::voiceSetup, 1500); }
        if (splash.getVisibility() != View.VISIBLE) return;
        splash.animate().alpha(0f).setDuration(350).withEndAction(() -> splash.setVisibility(View.GONE)).start();
    }

    /* ---------- life cycle: the page only runs while the app is on screen (so Pepa can sleep) ---------- */
    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        web.resumeTimers();
        if (pageLoaded && splash.getVisibility() != View.VISIBLE) check();   // she may have gone to sleep while the app was away
        if (voiceStep >= 2) ui.postDelayed(this::voiceNext, 500);
        else if (voiceAsked && VoiceService.wanted(this) && !VoiceService.running
                && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) VoiceService.start(this);
    }

    @Override
    protected void onPause() {
        web.onPause();
        web.pauseTimers();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (splash.getVisibility() == View.VISIBLE) { moveTaskToBack(true); return; }
        String at = web.getUrl();
        if (at != null && !at.startsWith(BASE)) {   // e.g. the desktop viewer opened on its own: back to the Control Room
            if (web.canGoBack()) web.goBack(); else web.loadUrl(HOME);
            return;
        }
        // inside the page: leave desktop full screen, close the MORE sheet, go back to the console; else leave the app
        web.evaluateJavascript("(function(){try{"
                + "if(document.body.classList.contains('deskfull')&&typeof deskFull==='function'){deskFull(false);return 1}"
                + "var m=document.getElementById('moreSheet');if(m&&m.classList.contains('open')&&typeof moreOpen==='function'){moreOpen(false);return 1}"
                + "if(document.body.classList.contains('ops')){document.body.classList.remove('ops');return 1}"
                + "if(location.hash&&location.hash!=='#console'){location.hash='#console';return 1}"
                + "}catch(e){}return 0})()", r -> {
            if (!"1".equals(r)) moveTaskToBack(true);
        });
    }
}
