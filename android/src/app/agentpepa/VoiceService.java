package app.agentpepa;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.regex.Pattern;

/**
 * "Hey Pepa": listens all the time (offline, Vosk, nothing leaves the phone) for the wake words, then opens the overlay.
 * Vosk's small English model has no word "pepa", so it listens for "hey pepper" / "hey peppa", which is how it hears her name.
 */
public class VoiceService extends Service {
    static final String TAG = "PepaVoice";
    static final String CH = "pepa_voice", CH_REPLY = "pepa_reply", CH_BOOT = "pepa_boot";
    static final int NID = 41, NID_REPLY = 42, NID_BOOT = 43;
    static final String A_STOP = "app.agentpepa.VOICE_STOP", A_PAUSE = "app.agentpepa.VOICE_PAUSE",
            A_RESUME = "app.agentpepa.VOICE_RESUME", A_AWAIT = "app.agentpepa.VOICE_AWAIT";
    static final String MODEL_ASSET = "vosk-model", MODEL_DIR = "vosk-model-small-en-us-0.15";
    static final String GRAMMAR = "[\"hey pepper\", \"hey peppa\", \"okay pepper\", \"okay peppa\", \"a pepper\", "
            + "\"pepper\", \"peppa\", \"hey\", \"okay\", \"[unk]\"]";
    static final Pattern WAKE = Pattern.compile("\\b(hey|okay) (pepper|peppa)\\b");
    /** "Pepa" said on its own (a whole utterance, nothing else heard), sure enough not to be a stray sound. */
    static boolean loneName(JSONObject res) {
        String t = res.optString("text").replace("[unk]", "").trim();
        if (!t.equals("pepper") && !t.equals("peppa")) return false;
        org.json.JSONArray w = res.optJSONArray("result");
        if (w == null || w.length() != 1) return false;
        JSONObject one = w.optJSONObject(0);
        double len = one.optDouble("end", 0) - one.optDouble("start", 0);   // a name, not a long smeared noise
        return one.optDouble("conf", 0) >= 0.45 && len >= 0.2 && len <= 1.4;
    }
    static final int RATE = 16000;

    static volatile boolean running = false;
    static volatile Model model;              // shared with the overlay (it can use it if Google's recognizer is missing)
    static final Object modelLock = new Object();

    final Object lock = new Object();
    volatile boolean paused = false, quit = false;
    volatile long pausedAt = 0;
    Thread loop;
    PowerManager.WakeLock wl;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("pepa", MODE_PRIVATE); }
    static boolean wanted(Context c) { return prefs(c).getBoolean("voice", true); }

    /** Start from a visible screen (Android won't let a microphone service start from the background). */
    static void start(Context c) {
        prefs(c).edit().putBoolean("voice", true).apply();
        if (c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        try { c.startForegroundService(new Intent(c, VoiceService.class)); } catch (Exception e) { Log.w(TAG, "start: " + e); }
    }

    static void send(Context c, String action) {
        if (!running && !A_AWAIT.equals(action)) return;
        try { c.startService(new Intent(c, VoiceService.class).setAction(action)); } catch (Exception e) { Log.w(TAG, action + ": " + e); }
    }

    /** The panel closed before her answer came. reopen: it was pushed away (not closed by him), so bring it back. */
    static void sendAwait(Context c, long after, boolean reopen) {
        if (!running) return;
        try {
            c.startService(new Intent(c, VoiceService.class).setAction(A_AWAIT).putExtra("after", after).putExtra("reopen", reopen));
        } catch (Exception e) { Log.w(TAG, "await: " + e); }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        channels(this);
        try {
            startForeground(NID, listening(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (Exception e) {   // no mic permission, or Android restarted us in the background
            Log.w(TAG, "foreground: " + e);
            remindOff(this);
            stopSelf();
            return;
        }
        running = true;
        Glow.start(this);   // screen edges glow while Pepa works (also when the Control Room is closed)
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentPepa:wake-word");
        wl.acquire();
        loop = new Thread(this::listen, "pepa-wake");
        loop.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (A_STOP.equals(a)) {
            prefs(this).edit().putBoolean("voice", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (A_PAUSE.equals(a)) setPaused(true);
        else if (A_RESUME.equals(a)) setPaused(false);
        else if (A_AWAIT.equals(a)) awaitReply(intent.getLongExtra("after", System.currentTimeMillis() - 60_000), intent.getBooleanExtra("reopen", false));
        return START_STICKY;
    }

    void setPaused(boolean p) {
        synchronized (lock) {
            paused = p;
            if (p) pausedAt = System.currentTimeMillis();
            lock.notifyAll();
        }
    }

    @Override
    public void onDestroy() {
        quit = true;
        running = false;
        synchronized (lock) { lock.notifyAll(); }
        if (wl != null && wl.isHeld()) wl.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    /* ---------- the listening loop ---------- */
    void listen() {
        Recognizer rec = null;
        AudioRecord ar = null;
        try {
            Model m = loadModel(this);
            rec = new Recognizer(m, RATE, GRAMMAR);
            rec.setWords(true);   // word confidences: a lone "Pepa" must be a clear one
            short[] buf = new short[RATE / 10];   // 100 ms
            long cool = 0;
            while (!quit) {
                if (paused) {
                    if (ar != null) { stopRec(ar); ar = null; }
                    synchronized (lock) {
                        while (paused && !quit) {
                            lock.wait(5000);
                            // the overlay normally resumes us; if it never opened (or died), carry on by ourselves
                            if (paused && !VoiceActivity.alive && System.currentTimeMillis() - pausedAt > 8000) paused = false;
                        }
                    }
                    rec.reset();
                    cool = System.currentTimeMillis() + 700;
                    continue;
                }
                if (ar == null) {
                    ar = openRec();
                    if (ar == null) { synchronized (lock) { lock.wait(3000); } continue; }
                }
                int n = ar.read(buf, 0, buf.length);
                if (n <= 0) { stopRec(ar); ar = null; continue; }
                boolean fin = rec.acceptWaveForm(buf, n);
                JSONObject res = fin ? new JSONObject(rec.getResult()) : null;
                String heard = fin ? res.optString("text") : new JSONObject(rec.getPartialResult()).optString("partial");
                if (fin && !heard.isEmpty()) Log.d(TAG, "wake heard: " + res);
                if (!heard.isEmpty() && System.currentTimeMillis() > cool && (WAKE.matcher(heard).find() || (fin && loneName(res)))) {
                    Log.i(TAG, "wake: " + heard);
                    rec.reset();
                    stopRec(ar); ar = null;
                    setPaused(true);
                    wake();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "listen failed", t);
            if (!quit) notifyProblem("Hey Pepa stopped: " + t.getMessage());
        } finally {
            if (ar != null) stopRec(ar);
            if (rec != null) rec.close();
        }
        if (!quit) stopSelf();
    }

    AudioRecord openRec() {
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE) * 2);
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) { ar.release(); return null; }
            ar.startRecording();
            return ar;
        } catch (Exception e) {
            Log.w(TAG, "mic: " + e);
            return null;
        }
    }

    static void stopRec(AudioRecord ar) {
        try { ar.stop(); } catch (Exception ignored) { }
        ar.release();
    }

    /** Heard "Hey Pepa": buzz and open the overlay (also over the lock screen). */
    void wake() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(40, 180));
        } catch (Exception ignored) { }
        Intent i = new Intent(this, VoiceActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("wake", true);
        if (Settings.canDrawOverlays(this)) {
            try { startActivity(i); return; } catch (Exception e) { Log.w(TAG, "open overlay: " + e); }
        }
        // without "Display over other apps" Android blocks the pop-up; a full-screen notification is the fallback
        PendingIntent pi = PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH_REPLY)
                .setSmallIcon(R.drawable.ic_mic).setContentTitle("Pepa is listening").setContentText("Tap to talk")
                .setCategory(Notification.CATEGORY_CALL).setFullScreenIntent(pi, true).setContentIntent(pi).setAutoCancel(true)
                .setTimeoutAfter(10_000).build();
        nm().notify(NID_REPLY, n);
    }

    /* ---------- a reply that comes after the overlay closed ---------- */
    volatile int awaitGen = 0;   // only the newest watcher runs

    void awaitReply(final long after, final boolean reopen) {
        final int gen = ++awaitGen;
        new Thread(() -> {
            long start = System.currentTimeMillis(), until = start + 20 * 60_000;
            long seen = after;
            while (System.currentTimeMillis() < until && !quit && gen == awaitGen) {
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                if (VoiceActivity.alive) continue;   // a panel is open (he cut in again): it says the answer itself
                String body = Bot.get("/api/messages?after=" + seen, 6000);
                if (body == null) continue;
                try {
                    JSONArray ms = new JSONObject(body).getJSONArray("messages");
                    StringBuilder said = new StringBuilder();
                    boolean unlockedAsk = false;
                    for (int k = 0; k < ms.length(); k++) {
                        JSONObject m = ms.getJSONObject(k);
                        seen = Math.max(seen, m.getLong("id"));
                        if ("pepa".equals(m.optString("role")) && m.optString("source").startsWith("voice")
                                && !"quick".equals(m.optString("kind"))            // "got it, working on it" isn't the answer
                                && m.getLong("id") > VoiceActivity.shownUpTo) {    // a panel already said this one
                            if (said.length() > 0) said.append("\n\n");
                            said.append(m.optString("text"));
                            if ("voice".equals(m.optString("source"))) unlockedAsk = true;
                        }
                    }
                    if (said.length() == 0 || gen != awaitGen) continue;
                    // she went off to check something and the panel got pushed away: come back and say it
                    // (not if he closed it himself, not if it's very late, not on a locked phone for an unlocked question)
                    boolean lockedNow = ((android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE)).isKeyguardLocked();
                    if (reopen && System.currentTimeMillis() - start < 5 * 60_000 && Settings.canDrawOverlays(this)
                            && !VoiceActivity.alive && !(unlockedAsk && lockedNow)) {
                        try {
                            startActivity(new Intent(this, VoiceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    .putExtra("resume", after));
                            return;
                        } catch (Exception e) { Log.w(TAG, "reopen: " + e); }
                    }
                    notifyReply(said.toString(), unlockedAsk);
                    return;
                } catch (Exception ignored) { }
            }
        }, "pepa-await").start();
    }

    void notifyReply(String text, boolean privateOne) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String plain = VoiceActivity.speakable(text, 2000);
        nm().notify(NID_REPLY, new Notification.Builder(this, CH_REPLY)
                .setSmallIcon(R.drawable.ic_mic).setContentTitle("Pepa answered").setContentText(plain)
                .setStyle(new Notification.BigTextStyle().bigText(plain)).setContentIntent(pi).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                // on the lock screen: only that she answered, never what (unless he asked with the phone locked)
                .setPublicVersion(privateOne ? new Notification.Builder(this, CH_REPLY).setSmallIcon(R.drawable.ic_mic)
                        .setContentTitle("Pepa answered").setContentText("Unlock to see it").build() : null)
                .build());
    }

    void notifyProblem(String text) {
        nm().notify(NID_REPLY, new Notification.Builder(this, CH_REPLY).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Agent Pepa").setContentText(text).setAutoCancel(true).build());
    }

    NotificationManager nm() { return (NotificationManager) getSystemService(NOTIFICATION_SERVICE); }

    Notification listening() {
        PendingIntent open = PendingIntent.getActivity(this, 3, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent talk = PendingIntent.getActivity(this, 4,
                new Intent(this, VoiceActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent off = PendingIntent.getService(this, 5, new Intent(this, VoiceService.class).setAction(A_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_mic).setContentTitle("Say \"Hey Pepa\"")
                .setContentText("Listening on this phone only (offline)").setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "TALK NOW", talk).build())
                .addAction(new Notification.Action.Builder(null, "TURN OFF", off).build())
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
    }

    /** Hey Pepa had to stop: one tap on this turns it back on (from the app, which is allowed to start the mic). */
    static void remindOff(Context c) {
        if (!wanted(c)) return;
        channels(c);
        Intent on = new Intent(c, MainActivity.class).setAction("app.agentpepa.VOICE_ON").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 6, on, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(NID_BOOT, new Notification.Builder(c, CH_BOOT)
                .setSmallIcon(R.drawable.ic_mic).setContentTitle("Turn \"Hey Pepa\" back on")
                .setContentText("It stopped listening (phone restart or Android). Tap to start it again.")
                .setContentIntent(pi).setAutoCancel(true).build());
    }

    static void channels(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel a = new NotificationChannel(CH, "Hey Pepa (listening)", NotificationManager.IMPORTANCE_LOW);
        a.setShowBadge(false);
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(new NotificationChannel(CH_REPLY, "Pepa's answers", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CH_BOOT, "Turn Hey Pepa back on", NotificationManager.IMPORTANCE_DEFAULT));
    }

    /* ---------- the speech model: packed in the app, copied out once ---------- */
    static Model loadModel(Context c) throws Exception {
        synchronized (modelLock) {
            if (model != null) return model;
            File dir = new File(c.getFilesDir(), MODEL_DIR);
            File ok = new File(dir, ".copied");
            if (!ok.exists()) {
                deleteTree(dir);
                copyAssets(c.getAssets(), MODEL_ASSET, dir);
                if (!ok.createNewFile()) throw new java.io.IOException("can't mark the model copied");
            }
            model = new Model(dir.getAbsolutePath());
            return model;
        }
    }

    static void copyAssets(AssetManager am, String path, File dest) throws Exception {
        String[] kids = am.list(path);
        if (kids == null || kids.length == 0) {
            dest.getParentFile().mkdirs();
            try (InputStream in = am.open(path); OutputStream out = new FileOutputStream(dest)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
            return;
        }
        dest.mkdirs();
        for (String k : kids) copyAssets(am, path + "/" + k, new File(dest, k));
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
