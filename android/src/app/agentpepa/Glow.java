package app.agentpepa;

import android.animation.ValueAnimator;
import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;

/**
 * Edge glow: while Pepa is working (her bot says "busy"), the screen edges glow in her colours, over any app,
 * so the owner can see she's on it even after she has left her own screen. (2026-12-06)
 * Cyan on the top and left, gold on the bottom and right, like the logo's two halves. Pulses gently.
 * It never takes touches (and stays at 0.8 opacity, so Android lets taps through to the app below).
 * Needs "Display over other apps". Off switch: rish -c "am broadcast -n app.agentpepa/.CmdReceiver -a app.agentpepa.GLOW --ez on false"
 */
final class Glow {
    static final String TAG = "PepaGlow";
    static final int CYAN = 0xFF6FD6EE, GOLD = 0xFFFFB21E;
    private static Thread poller;
    private static View view;
    private static ValueAnimator pulse;
    private static volatile boolean busy = false;

    private Glow() { }

    static boolean enabled(Context c) { return VoiceService.prefs(c).getBoolean("edgeGlow", true); }

    static void setEnabled(Context c, boolean on) {
        VoiceService.prefs(c).edit().putBoolean("edgeGlow", on).apply();
        if (on) start(c); else new Handler(Looper.getMainLooper()).post(() -> hide(true));
    }

    /** Starts the watcher once per process (safe to call many times). */
    static synchronized void start(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (poller != null && poller.isAlive()) return;
        poller = new Thread(() -> watch(c), "pepa-glow");
        poller.setDaemon(true);
        poller.start();
    }

    private static void watch(Context c) {
        Handler main = new Handler(Looper.getMainLooper());
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        while (true) {
            long wait = 1500;
            try {
                boolean want = false;
                if (!enabled(c)) wait = 10_000;
                else if (!pm.isInteractive() || km.isKeyguardLocked()) wait = 4000;   // screen off / locked: nothing to show
                else {
                    String s = Bot.get("/api/status", 2500);
                    if (s == null) wait = 6000;                                     // bot asleep: check less often
                    else want = s.contains("\"busy\": true") || s.contains("\"busy\":true");
                }
                if (want != busy) {
                    busy = want;
                    final boolean on = want;
                    main.post(() -> { if (on) show(c); else hide(false); });
                }
            } catch (Throwable t) {
                Log.w(TAG, "watch: " + t);
            }
            try { Thread.sleep(wait); } catch (InterruptedException e) { return; }
        }
    }

    private static void show(Context c) {
        if (view != null || !Settings.canDrawOverlays(c)) return;
        try {
            WindowManager wm = c.getSystemService(WindowManager.class);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.alpha = 0.8f;   // Android 12+: an overlay above 0.8 would block taps to the app under it
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            lp.setTitle("Pepa edge glow");
            View v = new EdgeView(c);
            v.setAlpha(0f);
            wm.addView(v, lp);
            view = v;
            pulse = ValueAnimator.ofFloat(0.45f, 1f);
            pulse.setDuration(1300);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.setInterpolator(new AccelerateDecelerateInterpolator());
            pulse.addUpdateListener(a -> { if (view != null) view.setAlpha((float) a.getAnimatedValue()); });
            pulse.start();
        } catch (Exception e) {
            Log.w(TAG, "show: " + e);
            view = null;
        }
    }

    private static void hide(boolean now) {
        final View v = view;
        if (v == null) return;
        view = null;
        if (pulse != null) { pulse.cancel(); pulse = null; }
        Runnable gone = () -> {
            try { v.getContext().getSystemService(WindowManager.class).removeViewImmediate(v); } catch (Exception ignored) { }
        };
        if (now) gone.run();
        else v.animate().alpha(0f).setDuration(450).withEndAction(gone).start();
    }

    /** Four soft gradients from the edges inward, with a bright 2 px line on the very edge. */
    static final class EdgeView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float t, line;

        EdgeView(Context c) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            t = 26 * d;
            line = 2 * d;
            setLayerType(LAYER_TYPE_HARDWARE, null);
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            edge(cv, 0, 0, w, t, 0, 0, 0, t, CYAN);              // top
            edge(cv, 0, 0, t, h, 0, 0, t, 0, CYAN);              // left
            edge(cv, 0, h - t, w, h, 0, h, 0, h - t, GOLD);      // bottom
            edge(cv, w - t, 0, w, h, w, 0, w - t, 0, GOLD);      // right
            p.setShader(null);
            p.setColor(CYAN);
            cv.drawRect(0, 0, w, line, p);
            cv.drawRect(0, 0, line, h, p);
            p.setColor(GOLD);
            cv.drawRect(0, h - line, w, h, p);
            cv.drawRect(w - line, 0, w, h, p);
        }

        private void edge(Canvas cv, float l, float tp, float r, float b, float x0, float y0, float x1, float y1, int col) {
            int soft = (col & 0x00FFFFFF) | 0xC0000000;
            p.setShader(new LinearGradient(x0, y0, x1, y1, new int[]{soft, (col & 0x00FFFFFF) | 0x40000000, col & 0x00FFFFFF},
                    new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(l, tp, r, b, p);
        }
    }
}
