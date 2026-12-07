package app.agentpepa;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Talking to Pepa's bot on this phone (127.0.0.1:8790). Network calls: never on the main thread. */
final class Bot {
    static final String BASE = "http://127.0.0.1:8790";
    static final String RUN_PERM = "com.termux.permission.RUN_COMMAND";
    static long lastStart = 0;

    private Bot() { }

    static boolean up() {
        try { return get("/api/status", 2500) != null; } catch (Exception e) { return false; }
    }

    /** GET a path; the body, or null if it didn't answer 200. */
    static String get(String path, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(readMs);
            if (c.getResponseCode() != 200) return null;
            return read(c.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static boolean postJson(String path, String json) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
            return c.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** POST raw bytes (a camera frame to /api/upload). Returns the reply body, or null. */
    static String postBytes(String path, byte[] b, String type) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(10000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", type);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
            if (c.getResponseCode() != 200) return null;
            return read(c.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** Ask Termux to run ~/bin/pepa-up --background (it returns at once if she is already up). */
    static boolean startTermux(Context ctx) {
        if (ctx.checkSelfPermission(RUN_PERM) != PackageManager.PERMISSION_GRANTED) return false;
        if (System.currentTimeMillis() - lastStart < 60_000) return true;   // already asked: a second start would make two
        lastStart = System.currentTimeMillis();
        Intent i = new Intent("com.termux.RUN_COMMAND");
        i.setClassName("com.termux", "com.termux.app.RunCommandService");
        i.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/home/bin/pepa-up");
        i.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"--background"});
        i.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
        i.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
        try {
            ctx.startForegroundService(i);
            return true;
        } catch (Exception e) {
            try { ctx.startService(i); return true; } catch (Exception e2) { return false; }
        }
    }

    /** Make sure she is up, waking her if needed. Blocks up to ~90 s. */
    static boolean ensureUp(Context ctx, Runnable onWaking) {
        if (up()) return true;
        if (onWaking != null) onWaking.run();
        if (!startTermux(ctx)) return false;
        long until = System.currentTimeMillis() + 90_000;
        while (System.currentTimeMillis() < until) {
            if (up()) return true;
            try { Thread.sleep(800); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    static String jsonStr(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': break;
                case '\t': b.append(' '); break;
                default:
                    if (ch < 0x20) b.append(' ');
                    else b.append(ch);
            }
        }
        return b.append('"').toString();
    }
}
