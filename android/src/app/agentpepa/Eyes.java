package app.agentpepa;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Fast eyes and hands (2026-12-06): an accessibility service, so Pepa knows what is on screen at once
 * (no `uiautomator dump`, no screenshot) and can tap, swipe and type directly. The owner turns it on himself in
 * Settings > Accessibility; nothing here (and nothing Pepa runs) may switch it on for him.
 *
 * Her bot talks to it on 127.0.0.1:8791 (this phone only), POST /do with a JSON body and the secret in the
 * X-Pepa-Token header. The secret is only handed out through CmdReceiver (shell user only: rish / adb).
 * Red lines enforced HERE, whatever the caller does: nothing while the phone is locked or the screen is off;
 * password boxes are blanked and never typed into; banking and payment apps are not read or touched
 * (only Back / Home work there). Screen text is never written to the log.
 *
 * The screen comes back in the same XML shape as `uiautomator dump`, so pepa-do's parser reads both.
 */
public class Eyes extends AccessibilityService {
    static final String TAG = "PepaEyes";
    static final int PORT = 8791;
    static volatile Eyes me;
    private static final Set<String> MONEY = new HashSet<>(Arrays.asList("sampath", "hnb", "nsb", "boc", "peoplesbank",
            "seylan", "ndb", "dfcc", "frimi", "genie", "ezcash", "mcash", "paypal", "binance", "coinbase", "revolut",
            "wise", "combank", "lankapay", "upay", "paisa", "crypto"));

    private volatile String topActivity = "";
    private ServerSocket server;
    private ExecutorService pool;

    /** The secret her bot must send. Made once, kept in the app's private settings. */
    static String token(Context c) {
        SharedPreferences p = VoiceService.prefs(c);
        String t = p.getString("eyesToken", null);
        if (t == null) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            t = Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            p.edit().putString("eyesToken", t).apply();
        }
        return t;
    }

    static boolean money(String pkg) {
        if (pkg == null) return false;
        for (String seg : pkg.toLowerCase().split("[.\\s_-]+")) {
            if (seg.isEmpty()) continue;
            if (seg.contains("bank") || seg.contains("wallet") || seg.startsWith("pay") || seg.endsWith("pay") || MONEY.contains(seg)) return true;
        }
        return false;
    }

    @Override
    protected void onServiceConnected() {
        startServer();
        me = this;
        Log.i(TAG, "on");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.getPackageName() != null && e.getClassName() != null) {
            String cls = e.getClassName().toString();
            if (cls.contains("Activity") || cls.startsWith(e.getPackageName().toString())) topActivity = e.getPackageName() + "/" + cls;
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(android.content.Intent i) {
        stopServer();
        return super.onUnbind(i);
    }

    @Override
    public void onDestroy() {
        stopServer();
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- the small local server */
    private synchronized void startServer() {
        stopServer();
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 8);
            server = s;
        } catch (Exception e) {
            Log.w(TAG, "server: " + e);
            return;
        }
        pool = Executors.newSingleThreadExecutor();   // one request at a time: actions never overlap
        final ServerSocket s = server;
        final ExecutorService p = pool;
        Thread t = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    final Socket c = s.accept();
                    p.execute(() -> serve(c));
                } catch (Exception e) {
                    break;
                }
            }
        }, "pepa-eyes");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void stopServer() {
        if (me == this) me = null;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        server = null;
        if (pool != null) pool.shutdownNow();
        pool = null;
    }

    private void serve(Socket c) {
        try {
            c.setSoTimeout(4000);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int b, tail = 0;
            while (head.size() < 8192 && (b = in.read()) >= 0) {
                head.write(b);
                tail = ((tail << 8) | b);
                if (tail == 0x0D0A0D0A) break;
            }
            String[] lines = head.toString("ISO-8859-1").split("\r\n");
            String tok = "";
            int len = 0;
            for (String l : lines) {
                int k = l.indexOf(':');
                if (k < 0) continue;
                String name = l.substring(0, k).trim().toLowerCase(), val = l.substring(k + 1).trim();
                if (name.equals("x-pepa-token")) tok = val;
                else if (name.equals("content-length")) len = Integer.parseInt(val);
            }
            if (lines.length == 0 || !lines[0].startsWith("POST /do ")) { reply(c, 404, "{\"ok\":false,\"err\":\"not found\"}"); return; }
            if (!MessageDigest.isEqual(tok.getBytes(StandardCharsets.UTF_8), token(this).getBytes(StandardCharsets.UTF_8))) {
                reply(c, 403, "{\"ok\":false,\"err\":\"token\"}");
                return;
            }
            if (len < 0 || len > 262144) { reply(c, 400, "{\"ok\":false,\"err\":\"size\"}"); return; }
            byte[] body = new byte[len];
            int got = 0;
            while (got < len) {
                int n = in.read(body, got, len - got);
                if (n < 0) break;
                got += n;
            }
            JSONObject q = new JSONObject(new String(body, 0, got, StandardCharsets.UTF_8));
            reply(c, 200, handle(q).toString());
        } catch (Throwable t) {
            Log.w(TAG, "serve: " + t.getClass().getSimpleName());
            try { reply(c, 500, "{\"ok\":false,\"err\":\"error\"}"); } catch (Exception ignored) { }
        } finally {
            try { c.close(); } catch (Exception ignored) { }
        }
    }

    private static void reply(Socket c, int code, String json) throws Exception {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        OutputStream o = c.getOutputStream();
        o.write(("HTTP/1.1 " + code + " X\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        o.write(b);
        o.flush();
    }

    /* ---------------------------------------------------------------- one request */
    private JSONObject handle(JSONObject q) throws Exception {
        String op = q.optString("op", "look");
        JSONObject r = new JSONObject();
        boolean locked = ((KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE)).isKeyguardLocked();
        boolean awake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).isInteractive();
        r.put("locked", locked).put("asleep", !awake);
        if (locked || !awake) return r.put("ok", false).put("err", locked ? "locked" : "asleep");   // nothing from a locked phone

        String pkg = pkgOf(getRootInActiveWindow());
        String err = null;
        long min = Math.min(5000, q.optLong("min", 350)), max = Math.min(8000, q.optLong("max", 2500));
        boolean inMoney = money(pkg);
        if (inMoney && !op.equals("look") && !op.equals("key")) err = "money";
        else switch (op) {
            case "look":
                min = 0; max = 0;
                break;
            case "wait":
                break;
            case "tap":
                err = gesture(q.getDouble("x"), q.getDouble("y"), q.getDouble("x"), q.getDouble("y"), 60);
                break;
            case "long":
                err = gesture(q.getDouble("x"), q.getDouble("y"), q.getDouble("x"), q.getDouble("y"), 900);
                break;
            case "swipe":
                err = gesture(q.getDouble("x1"), q.getDouble("y1"), q.getDouble("x2"), q.getDouble("y2"), Math.max(80, Math.min(3000, q.optLong("ms", 350))));
                break;
            case "key": {
                String k = q.optString("k");
                int g = k.equals("back") ? GLOBAL_ACTION_BACK : k.equals("home") ? GLOBAL_ACTION_HOME : k.equals("recents") ? GLOBAL_ACTION_RECENTS : -1;
                if (g < 0 || (inMoney && g == GLOBAL_ACTION_RECENTS)) err = "key";
                else if (!performGlobalAction(g)) err = "key refused";
                break;
            }
            case "text":
                err = text(q.optString("text"), q.optBoolean("clear"));
                break;
            case "enter":
                err = enter();
                break;
            default:
                err = "unknown op";
        }
        if (err == null && max > 0) {
            SystemClock.sleep(min);
            settle(max - min);
        }
        state(r);
        r.put("ok", err == null);
        if (err != null) r.put("err", err);
        return r;
    }

    private static String pkgOf(AccessibilityNodeInfo n) {
        return n == null || n.getPackageName() == null ? "" : n.getPackageName().toString();
    }

    /** Wait until two reads of the screen in a row are the same (or the time is up). */
    private void settle(long max) {
        long t0 = SystemClock.uptimeMillis();
        int last = sig();
        while (SystemClock.uptimeMillis() - t0 < max) {
            SystemClock.sleep(180);
            int now = sig();
            if (now == last) return;
            last = now;
        }
    }

    private int sig() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return 0;
        StringBuilder sb = new StringBuilder(8192);
        dump(root, sb, 0, new int[1]);
        return sb.toString().hashCode();
    }

    private void state(JSONObject r) throws Exception {
        AccessibilityNodeInfo root = null;
        for (int i = 0; i < 4 && root == null; i++) {
            root = getRootInActiveWindow();
            if (root == null) SystemClock.sleep(150);
        }
        String pkg = pkgOf(root);
        boolean kb = false;
        try {
            for (AccessibilityWindowInfo w : getWindows()) if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) kb = true;
        } catch (Exception ignored) { }
        String act = topActivity.startsWith(pkg + "/") ? topActivity.substring(pkg.length() + 1) : "";
        r.put("pkg", pkg).put("act", act).put("kb", kb);
        if (money(pkg)) { r.put("money", true).put("xml", ""); return; }   // never read a banking / payment app
        DisplayMetrics dm = new DisplayMetrics();
        getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(dm);
        StringBuilder sb = new StringBuilder(32768);
        sb.append("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\"><node text=\"\" resource-id=\"\" class=\"screen\" package=\"")
                .append(esc(pkg)).append("\" content-desc=\"\" bounds=\"[0,0][").append(dm.widthPixels).append(',').append(dm.heightPixels).append("]\">");
        if (root != null) dump(root, sb, 0, new int[1]);
        sb.append("</node></hierarchy>");
        r.put("xml", sb.toString());
    }

    private static void dump(AccessibilityNodeInfo n, StringBuilder sb, int depth, int[] count) {
        if (n == null || depth > 70 || count[0] > 3000) return;
        count[0]++;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        boolean pw = n.isPassword();
        sb.append("<node text=\"").append(pw ? "" : esc(n.getText()))
                .append("\" resource-id=\"").append(esc(n.getViewIdResourceName()))
                .append("\" class=\"").append(esc(n.getClassName()))
                .append("\" package=\"").append(esc(n.getPackageName()))
                .append("\" content-desc=\"").append(pw ? "" : esc(n.getContentDescription()))
                .append("\" checkable=\"").append(n.isCheckable()).append("\" checked=\"").append(n.isChecked())
                .append("\" clickable=\"").append(n.isClickable()).append("\" long-clickable=\"").append(n.isLongClickable())
                .append("\" scrollable=\"").append(n.isScrollable()).append("\" focused=\"").append(n.isFocused())
                .append("\" selected=\"").append(n.isSelected()).append("\" password=\"").append(pw)
                .append("\" bounds=\"[").append(b.left).append(',').append(b.top).append("][").append(b.right).append(',').append(b.bottom).append("]\">");
        int kids = n.getChildCount();
        for (int i = 0; i < kids; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null && c.isVisibleToUser()) dump(c, sb, depth + 1, count);
        }
        sb.append("</node>");
    }

    /** XML attribute text: escaped, no control characters, no broken emoji halves, not endless. */
    private static String esc(CharSequence s) {
        if (s == null) return "";
        int n = Math.min(s.length(), 600);
        StringBuilder o = new StringBuilder(n + 8);
        for (int i = 0; i < n; i++) {
            char ch = s.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) { o.append(ch).append(s.charAt(++i)); }
                continue;
            }
            if (Character.isLowSurrogate(ch) || ch == 0xFFFE || ch == 0xFFFF) continue;
            switch (ch) {
                case '&': o.append("&amp;"); break;
                case '<': o.append("&lt;"); break;
                case '>': o.append("&gt;"); break;
                case '"': o.append("&quot;"); break;
                case '\n': case '\r': case '\t': o.append(' '); break;
                default: if (ch >= 0x20) o.append(ch);
            }
        }
        return o.toString();
    }

    /* ---------------------------------------------------------------- hands */
    private String gesture(double x1, double y1, double x2, double y2, long ms) throws InterruptedException {
        if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return "off screen";
        Path p = new Path();
        p.moveTo((float) x1, (float) y1);
        if (x1 != x2 || y1 != y2) p.lineTo((float) x2, (float) y2);
        GestureDescription g = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build();
        final CountDownLatch done = new CountDownLatch(1);
        final boolean[] ok = {false};
        boolean sent = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { ok[0] = true; done.countDown(); }
            @Override public void onCancelled(GestureDescription d) { done.countDown(); }
        }, null);
        if (!sent) return "gesture refused";
        done.await(ms + 3000, TimeUnit.MILLISECONDS);
        return ok[0] ? null : "gesture cancelled";
    }

    private String text(String text, boolean clear) {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null) return "no box has the cursor";
        if (f.isPassword()) return "password";   // never: the owner types passwords, PINs and codes himself
        CharSequence cur = f.getText();
        String base = (clear || cur == null || (Build.VERSION.SDK_INT >= 26 && f.isShowingHintText())) ? "" : cur.toString();
        String all = base + text;
        Bundle a = new Bundle();
        a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, all);
        if (!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)) return "box refused the text";
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, all.length());
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, all.length());
        f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
        return null;
    }

    private String enter() {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null) return "no box has the cursor";
        if (Build.VERSION.SDK_INT >= 30 && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) return null;
        return "enter refused";
    }
}
