package app.agentpepa;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.ToneGenerator;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Recognizer;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;

/**
 * "Hey Pepa": a live voice conversation with her, in a Code Lyoko panel over whatever is on screen (lock screen too).
 * One conversation per panel: he talks, she answers out loud, it listens again, until he goes quiet or says bye.
 */
public class VoiceActivity extends Activity {
    static final String TAG = "PepaVoice";
    static final int CYAN = 0xFF6FD6EE, GOLD = 0xFFFFB21E, GREEN = 0xFF5DFFB0, RED = 0xFFFF6B6B, ORANGE = 0xFFFF8A3D,
            TEXT = 0xFFE2F1F3, MUTED = 0xFF93B8BE, DIM = 0xFF5E8890, PEPA_TX = 0xFFCFEFF6;
    static final int REQ_MIC = 21;
    static volatile boolean alive = false;
    static volatile long shownUpTo = 0;
    static java.lang.ref.WeakReference<VoiceActivity> me = new java.lang.ref.WeakReference<>(null);

    /** Her bot wants to see the screen under the panel: go away for now (not "closed by him", so it comes back with her answer). */
    static boolean stepAside() {
        final VoiceActivity v = me.get();
        if (v == null || !alive) return false;
        v.ui.post(() -> { v.closedByUser = false; v.stopBarge(); v.releaseRecognizer(); v.stopVoice(); v.finish(); });
        return true;
    }   // newest of her messages a panel has shown (the reply watcher skips those)
    volatile long lastFromPepa = 0;

    enum St { LISTEN, SEND, WAIT, SPEAK, IDLE, ERROR }

    final Handler ui = new Handler(Looper.getMainLooper());
    float dp;
    Orb orb;
    TextView tag, hint;
    LinearLayout chat;
    ScrollView scroll;
    Button again;
    TextView liveSaid;            // what he's saying right now (partial words)
    SpeechRecognizer sr;
    TextToSpeech tts;
    boolean ttsReady = false;
    volatile St st = St.IDLE;
    int run = 0;                  // each listen/send has a number; an older one stops when a newer one starts
    volatile long seen = 0;                // conversation cursor: her messages after this id are answers to this conversation
    boolean pending = false;      // he said something and her answer hasn't come yet
    long sentAt = 0;
    boolean fillerSaid = false, lastSinhala = false;
    int turns = 0;
    boolean locked = false, closedByUser = false, unlocking = false, englishOnly = false, closing = false;
    long listenStart = 0;
    Thread poller, vosk;
    volatile boolean voskStop = false;
    final ArrayDeque<String> toSay = new ArrayDeque<>();
    Thread barge;                 // while she talks: listens for "Hey Pepa" so he can cut in
    volatile boolean bargeStop = true;
    AudioFocusRequest focus;
    // the camera: he points it at something and asks; she gets a frame from when he started and one from when he finished
    static final int REQ_CAM = 22;
    TextureView camView;
    LinearLayout camBar, panelV;
    Button camKey;
    boolean camOn = false, camFront = false;
    CameraDevice camDev;
    CameraCaptureSession camSess;
    HandlerThread camThread;
    Handler camH;
    Size camSize;
    // the camera stays part of the conversation: a panel reopened soon after (he looked at the app, said "Hey Pepa"
    // again) comes back with it on, the same way round. Turning it off himself ends that.
    static long camLast = 0;
    static boolean camLastFront = false;
    volatile int camGen = 0;      // each open has a number; a close or a newer open makes older ones stale
    volatile boolean camOpening = false;
    int camTries = 0;
    Bitmap shotStart;             // the frame from when he started talking
    boolean camBoth = false, torch = false;   // both sides per question; the back light
    float zoom = 1f;
    CameraCharacteristics camChar;
    CaptureRequest.Builder camReq;
    Runnable afterPreview;        // run once the next preview is live (taking the other side's picture)
    Bitmap otherShot;             // both cameras: the latest picture from the side that isn't live
    ImageView pip;
    TextView pipTag;
    String pendingLook;           // she asked to look (LOOK:): done once she has spoken
    int autoLooks = 0;
    long shotStartAt = 0;

    /** Same as the Control Room: no clock/battery bar, no navigation bar over the panel (a swipe from the edge shows them). */
    void hideBars() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setDecorFitsSystemWindows(false);
        android.view.WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(android.view.WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        alive = true;
        me = new java.lang.ref.WeakReference<>(this);
        dp = getResources().getDisplayMetrics().density;
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        VoiceService.send(this, VoiceService.A_PAUSE);   // the wake listener lets go of the mic while we talk
        setContentView(build());
        hideBars();
        locked = keyguard().isKeyguardLocked();
        if (!locked && System.currentTimeMillis() - camLast < 180000
                && checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            camFront = camLastFront;
            camStart();
        }
        tts = new TextToSpeech(this, s -> {
            ttsReady = s == TextToSpeech.SUCCESS;
            Log.i(TAG, "tts init " + s);
            if (!ttsReady) return;
            tts.setAudioAttributes(speech());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) {
                    if (id.startsWith("syn:")) { Utt u = synth.remove(id); if (u != null) playQ.add(u); }
                    else ui.post(() -> spoke(id));
                }
                @Override public void onError(String id) { failed(id); }
                @Override public void onError(String id, int code) { Log.w(TAG, "tts error " + code); failed(id); }
                void failed(String id) {
                    if (!id.startsWith("syn:")) { ui.post(() -> spoke(id)); return; }
                    Utt u = synth.remove(id);   // couldn't make the sound file: just say it the plain way
                    if (u != null && u.gen == voiceGen) tts.speak(u.text, TextToSpeech.QUEUE_ADD, new Bundle(), u.id);
                }
            });
            if (!toSay.isEmpty() && st != St.SPEAK) speakNext();
        });
        startPlayer();
        if (Voiceprint.learned(this)) Voiceprint.preload(this);
        if (!handleIntent(getIntent())) startListening();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (handleIntent(i)) return;
        if (st != St.SEND && st != St.WAIT && st != St.SPEAK) startListening();   // "Hey Pepa" again while it's open
    }

    /** Coming back with an answer (from the listener service), or the fixed voice check over USB. */
    boolean handleIntent(Intent i) {
        long resume = i.getLongExtra("resume", 0);
        if (resume > 0) {   // only a conversation cursor comes in: the answer itself is read from her bot
            seen = resume;
            pending = true;
            sentAt = System.currentTimeMillis();
            turns = Math.max(turns, 1);
            state(St.WAIT, "BACK WITH YOUR ANSWER");
            startPoller();
            return true;
        }
        String test = i.getStringExtra("voicetest");
        if ("vpforget".equals(test)) { Voiceprint.forgetFile(this); Log.i(TAG, "vpforget: done, learned=" + Voiceprint.learned(this)); finish(); return true; }
        if ("vpgate".equals(test)) {   // test only: a made-up voiceprint, then one forced "someone talking" during her speech
            new Thread(() -> {
                Voiceprint vp = Voiceprint.get(this);
                if (vp != null) {
                    float[] x = new float[VoiceService.RATE * 6];
                    java.util.Random r = new java.util.Random(2);
                    for (int k = 0; k < x.length; k++) x[k] = (float) (Math.sin(k * 0.031) * 2500 + r.nextGaussian() * 500);
                    Log.i(TAG, "vpgate: fake print consistency " + vp.learn(x, x.length));
                }
                fakeTrigger = true;
                ui.post(() -> {
                    String[] l = {"This is a test of the voice check. I am going to keep talking while someone else seems to talk.",
                            "If it works, I should go quieter for a moment and then carry on at full volume."};
                    for (String y : l) { addPepa(y, null); toSay.add(y); }
                    closing = true;
                    if (ttsReady) speakNext();
                });
            }, "vpgate").start();
            return true;
        }
        if ("vp".equals(test)) {   // check the voiceprint model: loads, and how long a 1.5 s check takes on this phone
            new Thread(() -> {
                long t0 = System.currentTimeMillis();
                Voiceprint vp = Voiceprint.get(this);
                long t1 = System.currentTimeMillis();
                if (vp != null) {
                    float[] x = new float[VoiceService.RATE * 3 / 2];
                    java.util.Random r = new java.util.Random(1);
                    for (int k = 0; k < x.length; k++) x[k] = (float) (Math.sin(k * 0.05) * 3000 + r.nextGaussian() * 300);
                    float[] e = vp.embed(x, 0, x.length);
                    long t2 = System.currentTimeMillis();
                    Log.i(TAG, "vp test: load=" + (t1 - t0) + "ms embed1.5s=" + (t2 - t1) + "ms dim=" + (e == null ? -1 : e.length) + " learned=" + vp.hasMine()
                            + " score=" + vp.score(x, 0, x.length));
                } else Log.i(TAG, "vp test: model failed");
                ui.post(this::finish);
            }, "vp-test").start();
            return true;
        }
        if ("long".equals(test)) {   // a longer check: several sentences in both languages, to see she never cuts herself off
            String[] l = {"Okay the owner, this is a longer voice check, so I am going to keep talking for a little while.",
                    "මම දැන් සිංහලෙන් කතා කරනවා, මගේම කටහඬ අහලා මම නවතින්නේ නැද්ද කියලා බලන්න.",
                    "If you talk over me now, I should stop right away and listen to you.",
                    "හරි, මේ පරීක්ෂාව ඉවරයි. ස්තූතියි!"};
            for (String x : l) { addPepa(x, null); toSay.add(x); }
            closing = true;
            if (ttsReady) speakNext();
            return true;
        }
        if (test != null) {
            addPepa("si".equals(test) ? "ආයුබෝවන්. මේ Pepa ගේ කටහඬ පරීක්ෂාවයි." : "Hello. This is Pepa's voice check.", null);
            toSay.add("si".equals(test) ? "ආයුබෝවන්. මේ Pepa ගේ කටහඬ පරීක්ෂාවයි." : "Hello. This is Pepa's voice check.");
            closing = true;
            if (ttsReady) speakNext();
            return true;
        }
        return false;
    }

    @Override
    public void onBackPressed() { closedByUser = true; finish(); }

    @Override
    protected void onStop() {
        super.onStop();
        // the panel never lingers behind other things (but waking the screen from off can stop it once: ignore that)
        boolean on = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).isInteractive();
        if (!isChangingConfigurations() && !unlocking && on) finish();
    }

    // the camera is let go whenever the panel isn't in front (another app, the screen going off, closing)
    @Override
    protected void onPause() {
        super.onPause();
        camClose();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (camOn && keyguard().isKeyguardLocked()) camStop();
        else if (camOn && camView.isAvailable()) camOpen();
    }

    @Override
    protected void onDestroy() {
        // a panel reopened quickly is already up: this old one must not hand the mic back to the wake listener under it
        boolean last = me == null || me.get() == null || me.get() == this;
        if (last) alive = false;
        if (camOn && !closing) { camLast = System.currentTimeMillis(); camLastFront = camFront; }
        camClose();
        if (camThread != null) camThread.quitSafely();
        dead = true;
        stopBarge();
        if (hear != null && (barge == null || !barge.isAlive())) hear.close();
        stopCapture();
        if (sr != null) sr.destroy();
        stopVoice();
        if (tts != null) tts.shutdown();
        dropFocus();
        // her answer is still coming: if something else pushed the panel away (she opened an app to check), it comes back
        // with the answer; if he closed it himself, he gets a notification instead
        if (pending && seen > 0) VoiceService.sendAwait(this, seen, !closedByUser);
        if (last) VoiceService.send(this, VoiceService.A_RESUME);
        else VoiceService.send(this, VoiceService.A_PAUSE);
        super.onDestroy();
    }

    KeyguardManager keyguard() { return (KeyguardManager) getSystemService(KEYGUARD_SERVICE); }

    static AudioAttributes speech() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    /* =================== the look: a Code Lyoko interface panel =================== */
    View build() {
        FrameLayout root = new FrameLayout(this);
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x22000000, 0x88000000, 0xE6000000}));
        shade.setOnClickListener(v -> { closedByUser = true; finish(); });
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        // the live camera fills the screen above the panel (what he sees there is exactly what she gets)
        camView = new TextureView(this);
        camView.setVisibility(View.GONE);
        final android.view.ScaleGestureDetector pinch = new android.view.ScaleGestureDetector(this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(android.view.ScaleGestureDetector g) { setZoom(zoom * g.getScaleFactor()); return true; }
        });
        camView.setOnTouchListener((v, e) -> { pinch.onTouchEvent(e); return true; });   // pinch zooms; a tap must not close the panel
        camView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { if (camOn) camOpen(); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { camFit(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { camClose(); return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }
        });
        root.addView(camView, new FrameLayout.LayoutParams(-1, -1));
        eye = new EyeView(this, dp);
        eye.setVisibility(View.GONE);
        eye.setOnClickListener(v -> eyeOff());   // tap: back to the live camera
        root.addView(eye, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout panel = new LinearLayout(this);
        panelV = panel;
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(new LyokoFrame(dp));
        panel.setPadding(px(14), px(12), px(14), px(14));
        panel.setClickable(true);

        // header: emblem · PEPA // VOICE LINK · status
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView em = new ImageView(this);
        em.setImageResource(R.drawable.emblem);
        head.addView(em, new LinearLayout.LayoutParams(px(24), px(24)));
        TextView title = mono("  PEPA", 12, GOLD);
        head.addView(title);
        head.addView(mono(" // VOICE LINK", 12, CYAN));
        View grow = new View(this);
        head.addView(grow, new LinearLayout.LayoutParams(0, 1, 1));
        tag = mono("", 10, CYAN);
        tag.setPadding(px(8), px(4), px(8), px(4));
        tag.setBackground(chip(CYAN));
        head.addView(tag);
        panel.addView(head);

        View rule = new View(this);
        rule.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0x006FD6EE, 0x996FD6EE, 0x006FD6EE}));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, Math.max(1, px(1)));
        rl.setMargins(0, px(10), 0, px(6));
        panel.addView(rule, rl);

        // the conversation
        scroll = new MaxScroll(this, (int) (getResources().getDisplayMetrics().heightPixels * 0.42f));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chat = new LinearLayout(this);
        chat.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(chat, new FrameLayout.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        orb = new Orb(this);
        orb.setOnClickListener(v -> tapOrb());
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(px(150), px(150));
        ol.gravity = Gravity.CENTER_HORIZONTAL;
        ol.topMargin = px(4);
        panel.addView(orb, ol);

        hint = mono("", 10.5f, MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setTypeface(Typeface.MONOSPACE);
        panel.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, px(12), 0, 0);
        row.addView(key("✕", MUTED, v -> { closedByUser = true; finish(); }));
        again = key("◉  TALK", CYAN, v -> startListening());
        row.addView(again);
        camKey = key("◎ CAM", CYAN, v -> { if (camOn) camStop(); else camStart(); });
        row.addView(camKey);
        row.addView(key("OPEN APP", GOLD, v -> openApp()));
        panel.addView(row);

        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        // the camera picture ends just under the panel's top edge
        panel.addOnLayoutChangeListener((v, l, t, r, btm, ol2, ot, or, ob) -> {
            FrameLayout.LayoutParams cl = (FrameLayout.LayoutParams) camView.getLayoutParams();
            int want = Math.max(0, (btm - t) - px(22));
            if (Math.abs(cl.bottomMargin - want) > px(6)) {
                cl.bottomMargin = want;
                ui.post(() -> {
                    camView.setLayoutParams(cl);
                    FrameLayout.LayoutParams el = (FrameLayout.LayoutParams) eye.getLayoutParams();
                    el.bottomMargin = want;
                    eye.setLayoutParams(el);
                });
            }
        });

        // over the camera: "she can see" on the left, flip on the right
        camBar = new LinearLayout(this);
        camBar.setGravity(Gravity.CENTER_VERTICAL);
        camBar.setVisibility(View.GONE);
        TextView live = mono("●  PEPA CAN SEE", 10.5f, GREEN);
        live.setPadding(px(10), px(6), px(10), px(6));
        live.setBackground(chip(GREEN));
        camBar.addView(live);
        View gap = new View(this);
        camBar.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        Button flip = key("⟲ FLIP", CYAN, v -> camFlip());
        camBar.addView(flip);
        root.addView(camBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        pip = new ImageView(this);
        pip.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable pf = new GradientDrawable();
        pf.setStroke(Math.max(1, px(2)), CYAN);
        pip.setForeground(pf);
        pip.setVisibility(View.GONE);
        pip.setOnClickListener(v -> captureOther(b -> { if (b != null) { otherShot = b; showPip(true); } }));   // tap: a fresh one
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(px(104), px(138), Gravity.TOP | Gravity.END);
        pl.setMargins(0, px(110), px(14), 0);
        root.addView(pip, pl);
        pipTag = mono("FRONT", 9.5f, CYAN);
        pipTag.setPadding(px(6), px(2), px(6), px(2));
        pipTag.setBackgroundColor(0xE60A1A1F);
        pipTag.setVisibility(View.GONE);
        FrameLayout.LayoutParams tl2 = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        tl2.setMargins(0, px(114), px(18), 0);
        root.addView(pipTag, tl2);

        root.setOnApplyWindowInsetsListener((v, ins) -> {
            v.setPadding(0, 0, 0, ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom);
            int top = ins.getInsets(android.view.WindowInsets.Type.displayCutout()).top;
            camBar.setPadding(px(18), top + px(10), px(12), 0);
            return ins;
        });
        return root;
    }

    /* =================== the camera (Camera2, framework only) =================== */
    /** Turn the camera on. Never on a locked phone (the speaker isn't verified). */
    boolean camStart() {
        locked = keyguard().isKeyguardLocked();
        if (locked) { hint.setText("Unlock the phone to use the camera."); return false; }
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            run++;                 // nothing running may close the panel under the permission question
            releaseRecognizer();
            stopBarge();
            stopVoice();
            toSay.clear();
            state(St.IDLE, "CAMERA");
            hint.setText("Allow the camera so Pepa can see.");
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAM);
            return false;
        }
        camOn = true;
        camView.setVisibility(View.VISIBLE);
        camBar.setVisibility(View.VISIBLE);
        camLook();
        if (camView.isAvailable()) camOpen();   // otherwise onSurfaceTextureAvailable opens it
        return true;
    }

    void camStop() {
        camOn = false;
        eyeOff();
        camBoth = false;
        torch = false;
        zoom = 1f;
        otherShot = null;
        showPip(false);
        camLast = 0;
        shotStart = null;
        camClose();
        camView.setVisibility(View.GONE);
        camBar.setVisibility(View.GONE);
        camLook();
    }

    void camFlip() {
        camFront = !camFront;
        camClose();
        camTries = 0;
        ui.postDelayed(() -> { if (camOn && camView.isAvailable()) camOpen(); }, 450);   // let the other camera go first
    }

    /** Smaller orb and chat while the camera is on, so most of the screen is the picture. */
    void camLook() {
        camKey.setText(camOn ? "◉ CAM ON" : "◎ CAM");
        camKey.setTextColor(camOn ? GREEN : CYAN);
        ((MaxScroll) scroll).max = (int) (getResources().getDisplayMetrics().heightPixels * (camOn ? 0.2f : 0.42f));
        LinearLayout.LayoutParams ol = (LinearLayout.LayoutParams) orb.getLayoutParams();
        ol.width = ol.height = px(camOn ? 84 : 150);
        orb.setLayoutParams(ol);
        scroll.requestLayout();
    }

    void camOpen() {
        if (camDev != null || camOpening || !camOn) return;
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            String id = null;
            int want = camFront ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
            for (String c : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == want) { id = c; break; }
            }
            if (id == null) id = cm.getCameraIdList()[0];
            camChar = cm.getCameraCharacteristics(id);
            StreamConfigurationMap map = camChar.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            camSize = pickSize(map.getOutputSizes(SurfaceTexture.class));
            if (camThread == null) { camThread = new HandlerThread("pepa-cam"); camThread.start(); camH = new Handler(camThread.getLooper()); }
            final int g = ++camGen;
            camOpening = true;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (g != camGen || !camOn || isFinishing()) { d.close(); return; }   // a newer open or a close came first
                    camOpening = false;
                    camDev = d;
                    camTries = 0;
                    camPreview();
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); if (camDev == d) camDev = null; }
                @Override public void onError(CameraDevice d, int e) {
                    d.close();
                    if (camDev == d) camDev = null;
                    Log.w(TAG, "camera error " + e);
                    if (g == camGen) { camOpening = false; ui.post(() -> camRetry("The camera is busy (another app?). Tap CAM to try again.")); }
                }
            }, camH);
        } catch (CameraAccessException | RuntimeException e) {
            Log.w(TAG, "camera open: " + e);
            camOpening = false;
            camRetry("Couldn't open the camera. Tap CAM to try again.");
        }
    }

    /** The camera can still be letting go of the last open (they can't both be on): try again a moment later. */
    void camRetry(String failed) {
        if (!camOn) return;
        if (camTries++ < 3) { ui.postDelayed(() -> { if (camOn && camView.isAvailable()) camOpen(); }, 600); return; }
        camTries = 0;
        hint.setText(failed);
    }

    /** About 4:3 and not too big (a phone this size gains nothing past ~1.2 MP for a preview). */
    static Size pickSize(Size[] all) {
        Size best = null;
        for (Size s : all) {
            if (s.getWidth() > 1600 || s.getHeight() > 1200) continue;
            if (Math.abs(s.getWidth() / (float) s.getHeight() - 4f / 3f) > 0.05f) continue;
            if (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight()) best = s;
        }
        if (best != null) return best;
        for (Size s : all) if (s.getWidth() <= 1920 && (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight())) best = s;
        return best != null ? best : all[0];
    }

    void camPreview() {
        try {
            SurfaceTexture st = camView.getSurfaceTexture();
            if (st == null || camDev == null) return;
            st.setDefaultBufferSize(camSize.getWidth(), camSize.getHeight());
            Surface s = new Surface(st);
            final CaptureRequest.Builder rb = camDev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            rb.addTarget(s);
            rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camReq = rb;
            camApply(rb);
            final CameraDevice d = camDev;
            d.createCaptureSession(java.util.Collections.singletonList(s), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession sess) {
                    if (camDev != d) { sess.close(); return; }
                    camSess = sess;
                    try { sess.setRepeatingRequest(rb.build(), null, camH); } catch (Exception e) { Log.w(TAG, "preview: " + e); }
                    ui.post(() -> {
                        camFit();
                        if (hint.getText().toString().contains("camera")) hint.setText("Point it and ask");
                        final Runnable r = afterPreview;
                        if (r != null) ui.postDelayed(() -> { if (afterPreview == r) { afterPreview = null; r.run(); } }, 900);   // light settles first
                    });
                }
                @Override public void onConfigureFailed(CameraCaptureSession sess) { Log.w(TAG, "camera session failed"); }
            }, camH);
        } catch (Exception e) {
            Log.w(TAG, "camera preview: " + e);
        }
    }

    /** Torch (back camera only) and zoom on a preview request. */
    void camApply(CaptureRequest.Builder rb) {
        rb.set(CaptureRequest.FLASH_MODE, torch && !camFront ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        if (android.os.Build.VERSION.SDK_INT >= 30 && camChar != null) {
            android.util.Range<Float> r = camChar.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            if (r != null) {
                zoom = Math.max(r.getLower(), Math.min(r.getUpper(), zoom));
                rb.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            }
        }
    }

    void camUpdate() {
        try { if (camSess != null && camReq != null) { camApply(camReq); camSess.setRepeatingRequest(camReq.build(), null, camH); } }
        catch (Exception e) { Log.w(TAG, "camera update: " + e); }
    }

    void setTorch(boolean on) {
        torch = on;
        if (on && camFront) { camFront = false; camBoth = false; showPip(false); camClose(); ui.postDelayed(() -> { if (camOn) camOpen(); }, 450); }   // the light is on the back
        else camUpdate();
    }

    void setZoom(float z) { zoom = z; camUpdate(); }

    /** Point the camera a way: "front", "back" or "both" (switching on the camera if needed). */
    boolean camTo(String v) {
        if (locked) return false;
        boolean both = "both".equals(v), front = "front".equals(v);
        if (!camOn) {
            camFront = front;
            camBoth = both;
            if (!camStart()) return false;
        } else {
            camBoth = both;
            if (!both && camFront != front) camFlip();
        }
        showPip(camBoth);
        if (camBoth) ui.postDelayed(() -> captureOther(b -> { if (b != null) { otherShot = b; showPip(true); } }), 1200);
        return true;
    }

    /** One picture from the other side: switch over, wait for the light, take it, switch back. (This phone can't run both cameras at once.) */
    void captureOther(java.util.function.Consumer<Bitmap> done) {
        if (!camOn || camDev == null && !camOpening) { done.accept(null); return; }
        final boolean was = camFront;
        final Runnable[] me = new Runnable[1];
        me[0] = () -> {
            Bitmap b = grab();
            camFront = was;
            camClose();
            ui.postDelayed(() -> { if (camOn) camOpen(); }, 350);
            done.accept(b);
        };
        camFront = !was;
        camClose();
        afterPreview = me[0];
        ui.postDelayed(() -> { if (camOn) camOpen(); }, 400);
        ui.postDelayed(() -> {   // never stuck on the wrong side
            if (afterPreview == me[0]) { afterPreview = null; camFront = was; camClose(); if (camOn) camOpen(); done.accept(null); }
        }, 6000);
    }

    void showPip(boolean on) {
        if (pip == null) return;
        if (on && otherShot != null) {
            pip.setImageBitmap(otherShot);
            pipTag.setText(camFront ? "BACK" : "FRONT");
            pip.setVisibility(View.VISIBLE);
            pipTag.setVisibility(View.VISIBLE);
        } else {
            pip.setVisibility(View.GONE);
            pipTag.setVisibility(View.GONE);
        }
    }

    /** Save what the camera shows to his gallery (Pictures/Agent Pepa). */
    boolean savePhoto() {
        if (!camOn || camSess == null || !camView.isAvailable()) return false;
        Bitmap b = camView.getBitmap();
        if (b == null) return false;
        if (camFront) { Matrix m = new Matrix(); m.preScale(-1, 1); b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, false); }
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "Pepa_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date()) + ".jpg");
            v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Agent Pepa");
            android.net.Uri u = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) return false;
            try (java.io.OutputStream o = getContentResolver().openOutputStream(u)) { b.compress(Bitmap.CompressFormat.JPEG, 92, o); }
            camView.animate().alpha(0.2f).setDuration(90).withEndAction(() -> camView.animate().alpha(1f).setDuration(260).start()).start();   // a shutter blink
            return true;
        } catch (Exception e) {
            Log.w(TAG, "photo: " + e);
            return false;
        }
    }

    /** Fill the view without stretching (the phone is upright, so the sideways sensor picture is turned for us). */
    void camFit() {
        if (camSize == null) return;
        float vw = camView.getWidth(), vh = camView.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float pw = camSize.getHeight(), ph = camSize.getWidth();   // upright picture
        float s = Math.max(vw / pw, vh / ph);
        Matrix m = new Matrix();
        m.setScale(pw * s / vw, ph * s / vh, vw / 2f, vh / 2f);
        camView.setTransform(m);
    }

    void camClose() {
        camGen++;             // an open still on its way is dropped when it arrives
        camOpening = false;
        if (camSess != null) { try { camSess.close(); } catch (Exception ignored) { } camSess = null; }
        if (camDev != null) { try { camDev.close(); } catch (Exception ignored) { } camDev = null; }
    }

    /** What the camera shows right now (as he sees it), at most 1024 px tall. UI thread only. */
    Bitmap grab() {
        if (!camOn || camSess == null || !camView.isAvailable()) return null;
        int vw = camView.getWidth(), vh = camView.getHeight();
        if (vw <= 0 || vh <= 0) return null;
        float f = Math.min(1f, 1024f / Math.max(vw, vh));
        Bitmap b = camView.getBitmap(Math.round(vw * f), Math.round(vh * f));
        if (b != null && camFront) {   // the selfie preview is a mirror: give her the real way round (text reads right)
            Matrix m = new Matrix();
            m.preScale(-1, 1);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, false);
        }
        return b;
    }

    static byte[] jpeg(Bitmap b) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 82, o);
        return o.toByteArray();
    }

    /** Upload a frame to her bot; returns its path there, or null. Not on the UI thread. */
    static String upload(Bitmap b, String name) {
        if (b == null) return null;
        String r = Bot.postBytes("/api/upload?name=" + name, jpeg(b), "image/jpeg");
        try { return r == null ? null : new JSONObject(r).optString("path", null); } catch (Exception e) { return null; }
    }

    // "look at this", "open the camera", "මේක බලන්න": he wants her to see
    static final java.util.regex.Pattern CAM_ASK = java.util.regex.Pattern.compile(
            "\\b((open|turn on|start|use|switch on)( the| your| my)? camera|camera on|look at (this|that|it)|see (this|that)|"
            + "can you see|what am i (holding|looking at|pointing at))\\b|කැමරා|මේක බලන්න|මේ බලන්න|බලන්නකෝ|පේනවද", java.util.regex.Pattern.CASE_INSENSITIVE);
    static final java.util.regex.Pattern CAM_ONLY = java.util.regex.Pattern.compile(
            "((hey )?pepa )?(please )?((open|turn on|start|use|switch on)( the| your| my)? camera( on)?( please)?|camera on|look( at this| at that)?|"
            + "see this|can you see( this| that| it)?|කැමරාව? ?(ඕන් කරන්න|දාන්න|ඕපන් කරන්න)?|මේක බලන්න|මේ බලන්න|බලන්නකෝ)( pepa)?", java.util.regex.Pattern.CASE_INSENSITIVE);
    static final java.util.regex.Pattern CAM_OFF = java.util.regex.Pattern.compile(
            "((hey )?pepa )?((close|turn off|stop|switch off)( the| your)? camera( off)?|camera off|කැමරාව? ?(ඕෆ් කරන්න|වහන්න|නවත්තන්න))( pepa)?", java.util.regex.Pattern.CASE_INSENSITIVE);

    // instant camera phrases (anything else about the camera goes to her, and she drives it with CAM/LOOK lines)
    static java.util.regex.Pattern words(String alts) {
        return java.util.regex.Pattern.compile("(?<![\\p{L}\\p{M}\\p{N}])(?:" + alts + ")(?![\\p{L}\\p{M}\\p{N}])", java.util.regex.Pattern.CASE_INSENSITIVE);
    }
    static final java.util.regex.Pattern LOOK_ME = words("look at me|can you see me|see me|see my face|look at my face|selfie|front camera|"
            + "මාව බලන්න|මං දිහා බලන්න|මම දිහා බලන්න|මගේ මූණ|මාව පේනවද|මාව පෙනෙනවද|මාව පේනවා ද");
    static final java.util.regex.Pattern LOOK_BACK = words("back camera|rear camera|look away from me|look the other way|පිටිපස්ස කැමරාව");
    static final java.util.regex.Pattern LOOK_BOTH = words("both cameras?|both sides|both ways|dual camera|cameras? දෙකම|කැමරා දෙකම|දෙපැත්තම|දෙකම බලන්න");
    static final java.util.regex.Pattern TORCH_ON = words("(?:turn on|switch on|need)(?: the| some| a)? (?:light|torch|flash ?light|flash)|light on|torch on|flash on|"
            + "ලයිට් එක (?:දාන්න|ඕන් කරන්න|ඔන් කරන්න)|ටෝච් එක (?:දාන්න|ඕන් කරන්න)|එළිය මදි|එළිය දාන්න");
    static final java.util.regex.Pattern TORCH_OFF = words("(?:turn off|switch off)(?: the)? (?:light|torch|flash ?light|flash)|light off|torch off|flash off|"
            + "ලයිට් එක (?:ඕෆ් කරන්න|නිවන්න)|ටෝච් එක (?:ඕෆ් කරන්න|නිවන්න)");
    static final java.util.regex.Pattern ZOOM_OUT = words("zoom out|ඈත් කරන්න|පොඩි කරන්න|zoom out කරන්න");
    static final java.util.regex.Pattern ZOOM_IN = words("zoom in|zoom|get closer|ළං කරන්න|ලොකු කරන්න|zoom කරන්න");
    static final java.util.regex.Pattern PHOTO = words("take a (?:photo|picture|pic)|take (?:this|that) photo|save (?:this|that|the|a) (?:photo|picture|pic)|save this|snap (?:it|this)|"
            + "ෆොටෝ එකක් ගන්න|photo එකක් ගන්න|පින්තූරයක් ගන්න|ෆොටෝ එක save කරන්න|මේක save කරන්න");
    static final java.util.regex.Pattern QUICK_FILLER = words("ok|okay|please|pepa|pepper|peppa|hey|now|the|a|camera|can you|could you|just|and|"
            + "හරි|පොඩ්ඩක්|කරුණාකරලා|ඔයා|ඔයාට|දැන්|කැමරාව|කැමරා|එක|ඕකේ|කෝ|අනේ|පෙපා");

    /** Did he say only the command (nothing else to ask her)? */
    static boolean only(java.util.regex.Pattern cmd, String p) {
        String rest = QUICK_FILLER.matcher(cmd.matcher(p).replaceAll(" ")).replaceAll(" ").replaceAll("\\s+", "");
        return rest.isEmpty();
    }

    /** Camera words that act at once. Returns true if handled. */
    boolean quickCam(String text, String p) {
        boolean si = sinhala(text);
        String ack = null;
        boolean ask = true;   // after acting, send what he said to her
        if (LOOK_BOTH.matcher(p).find()) { if (!camTo("both")) return false; ack = si ? "හරි, දෙපැත්තම බලනවා." : "Okay, both sides."; }
        else if (LOOK_ME.matcher(p).find()) { if (!camTo("front")) return false; ask = true; }
        else if (LOOK_BACK.matcher(p).find()) { if (!camTo("back")) return false; ack = si ? "හරි." : "Okay."; }
        else if (TORCH_OFF.matcher(p).find()) { if (!camOn) return false; setTorch(false); ack = si ? "ලයිට් එක ඕෆ් කළා." : "Light off."; }
        else if (TORCH_ON.matcher(p).find()) { if (!camOn) { camFront = false; if (!camStart()) return false; } setTorch(true); ack = si ? "හරි, ලයිට් එක දැම්මා." : "Light's on."; }
        else if (camOn && ZOOM_OUT.matcher(p).find()) { setZoom(zoom / 1.8f); ack = si ? "හරි." : "Zoomed out."; }
        else if (camOn && ZOOM_IN.matcher(p).find()) { setZoom(zoom * 1.8f); ack = si ? "හරි, ළං කළා." : "Zoomed in."; }
        else if (camOn && PHOTO.matcher(p).find()) { ack = savePhoto() ? (si ? "හරි, photo එක save කළා." : "Got it, saved to your photos.") : (si ? "Save කරන්න බැරි වුණා." : "Couldn't save it."); }
        else return false;
        java.util.regex.Pattern hit = LOOK_BOTH.matcher(p).find() ? LOOK_BOTH : LOOK_ME.matcher(p).find() ? LOOK_ME : LOOK_BACK.matcher(p).find() ? LOOK_BACK
                : TORCH_OFF.matcher(p).find() ? TORCH_OFF : TORCH_ON.matcher(p).find() ? TORCH_ON : ZOOM_OUT.matcher(p).find() ? ZOOM_OUT : ZOOM_IN.matcher(p).find() ? ZOOM_IN : PHOTO;
        boolean lookWords = hit == LOOK_ME || hit == LOOK_BOTH;
        if (!lookWords && only(hit, p)) {   // just the command: say so and listen again
            addPepa(ack, null);
            toSay.add(ack);
            releaseRecognizer();
            speakNext();
            return true;
        }
        // "look at me" (she should say what she sees) or a command with a question: send it once the picture is ready
        final String said = cap(text);
        final int my = ++run;
        releaseRecognizer();
        state(St.SEND, hit == PHOTO ? "SENDING" : "TURNING CAMERA");
        ui.postDelayed(() -> { if (run == my) send(said); }, hit == PHOTO ? 0 : lookWords ? 1800 : 900);
        return true;
    }

    static final java.util.regex.Pattern CAM_FLIP = java.util.regex.Pattern.compile(
            "\\b(flip|switch|turn|change)( the| your| my)? camera(?! on\\b| off\\b)( around| over)?\\b|\\b(use|switch to|go to)( the)? (front|back|rear|selfie) camera\\b|"
            + "\\bother (side|camera)\\b|අනිත් පැත්ත|කැමරාව (හරවන්න|මාරු කරන්න|ෆ්ලිප්)|ෆ්ලිප් කරන්න", java.util.regex.Pattern.CASE_INSENSITIVE);

    static String plain(String t) { return t.toLowerCase(Locale.ROOT).replaceAll("[.!,?]", "").replaceAll("\\s+", " ").trim(); }

    int px(float v) { return (int) (v * dp); }

    TextView mono(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        t.setLetterSpacing(0.14f);
        return t;
    }

    GradientDrawable chip(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor((color & 0x00FFFFFF) | 0x1A000000);
        d.setStroke(Math.max(1, px(1)), (color & 0x00FFFFFF) | 0x99000000);
        return d;
    }

    Button key(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(color);
        b.setTextSize(12);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setLetterSpacing(0.1f);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF173A44, 0xFF0D2329});
        d.setStroke(Math.max(1, px(1)), (color & 0x00FFFFFF) | 0x88000000);
        b.setBackground(d);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(42));
        lp.setMargins(px(4), 0, px(4), 0);
        b.setLayoutParams(lp);
        b.setPadding(px(10), 0, px(10), 0);
        return b;
    }

    /** the owner's words: right side, like the chat page. */
    TextView addOwner(String text) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.END);
        TextView lab = mono("OWNER", 9.5f, DIM);
        box.addView(lab);
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(TEXT);
        t.setPadding(px(12), px(8), px(12), px(9));
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFF0F2A31);
        d.setStroke(Math.max(1, px(1)), 0x553C7F8E);
        t.setBackground(d);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.topMargin = px(3);
        box.addView(t, tl);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.setMargins(px(44), px(8), 0, 0);
        chat.addView(box, bl);
        toBottom();
        return t;
    }

    /** Pepa's words: left side with her gold rail, plus any pictures she sent. */
    void addPepa(String text, JSONArray files) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(mono("PEPA", 9.5f, GOLD));
        LinearLayout body = new LinearLayout(this);
        View railV = new View(this);
        railV.setBackgroundColor(GOLD);
        body.addView(railV, new LinearLayout.LayoutParams(px(3), -1));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(0xFF0C1C21);
        col.setPadding(px(12), px(8), px(12), px(9));
        if (text != null && !text.isEmpty()) {
            TextView t = new TextView(this);
            t.setText(text);
            t.setTextSize(16);
            t.setTextColor(PEPA_TX);
            t.setLineSpacing(0, 1.1f);
            col.addView(t);
        }
        if (files != null && !locked) {
            for (int k = 0; k < files.length(); k++) {
                String p = files.optString(k);
                if (p.matches("(?i).*\\.(png|jpe?g|webp|gif)$")) col.addView(picture(p));
                else col.addView(mono("📎 " + p.replaceAll(".*/", ""), 11, CYAN));
            }
        }
        body.addView(col, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = px(3);
        box.addView(body, il);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
        bl.setMargins(0, px(8), px(28), 0);
        chat.addView(box, bl);
        toBottom();
    }

    ImageView picture(String path) {
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_START);
        iv.setPadding(0, px(6), 0, 0);
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(Bot.BASE + "/api/file?inline=1&path=" + URLEncoder.encode(path, "UTF-8")).openConnection();
                c.setConnectTimeout(2000);
                c.setReadTimeout(15000);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                try (InputStream in = c.getInputStream()) {
                    Bitmap bm = BitmapFactory.decodeStream(in, null, o);
                    if (bm != null) ui.post(() -> { iv.setImageBitmap(bm); toBottom(); });
                }
            } catch (Exception e) {
                Log.w(TAG, "picture: " + e);
            } finally {
                if (c != null) c.disconnect();
            }
        }).start();
        return iv;
    }

    void toBottom() { scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN)); }

    void state(St s, String label) {
        st = s;
        tag.setText(label + (locked ? "  🔒" : ""));
        int c = s == St.WAIT || s == St.SEND ? GOLD : s == St.SPEAK ? GREEN : s == St.ERROR ? RED : CYAN;
        tag.setTextColor(c);
        tag.setBackground(chip(c));
        orb.mode = s;
        again.setVisibility(s == St.LISTEN ? View.INVISIBLE : View.VISIBLE);
        // while she talks or works, "Hey Pepa" cuts in (he shouldn't have to wait for her to finish)
        if (s == St.SPEAK || s == St.WAIT) startBarge(); else stopBarge();
    }

    void tapOrb() {
        if (st == St.SPEAK || st == St.WAIT) interrupt();   // cut her off / talk while she works
        else if (st == St.IDLE || st == St.ERROR) startListening();
    }

    /* =================== 1. listen =================== */
    void startListening() {
        stopBarge();
        run++;
        closing = false;
        stopVoice();
        toSay.clear();
        dropFocus();
        stopCapture();
        locked = keyguard().isKeyguardLocked();
        if (locked && camOn) camStop();
        shotStart = null;
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        liveSaid = null;
        hint.setText(locked ? "Phone locked: Pepa only answers questions" : camOn ? "Point it and ask" : turns == 0 ? "Speak now" : "");
        state(St.LISTEN, "LISTENING");
        listenStart = System.currentTimeMillis();
        if (quietStart) quietStart = false; else beep();
        if (SpeechRecognizer.isRecognitionAvailable(this)) googleListen();
        else voskListen();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (req == REQ_MIC && ok) startListening();
        else if (req == REQ_MIC) { state(St.ERROR, "NO MICROPHONE"); hint.setText("Pepa needs the microphone to hear you."); }
        else if (req == REQ_CAM && ok) { if (camStart()) startListening(); }
        else if (req == REQ_CAM) { state(St.IDLE, "NO CAMERA"); hint.setText("No camera allowed: Pepa can't see. Tap TALK to keep talking."); closeLater(20000); }
    }

    void googleListen() {
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float db) { orb.level = Math.max(0f, Math.min(1f, (db + 2f) / 12f)); }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { orb.level = 0; }
                @Override public void onError(int e) { heardError(e); }
                @Override public void onResults(Bundle r) { heard(first(r), true); }
                @Override public void onPartialResults(Bundle r) { heard(first(r), false); }
                @Override public void onEvent(int t, Bundle p) { }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        // he speaks Sinhala, English or both mixed: Sinhala first with English allowed, Google picks per sentence
        String l = englishOnly ? "en-US" : "si-LK";
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, l);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, l);
        if (!englishOnly) {
            i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"en-US"});
            i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false);
        }
        try {
            sr.startListening(i);
        } catch (Exception e) {
            Log.w(TAG, "google listen: " + e);
            voskListen();
        }
    }

    static String first(Bundle r) {
        ArrayList<String> l = r == null ? null : r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return l == null || l.isEmpty() ? "" : l.get(0);
    }

    void heardError(int e) {
        if (st != St.LISTEN) return;
        if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            if (!retryGoogle()) quiet();
        } else if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || e == SpeechRecognizer.ERROR_CLIENT
                || e == SpeechRecognizer.ERROR_SERVER || e == SpeechRecognizer.ERROR_NETWORK
                || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || e == 12 /* language not supported */
                || e == 13 /* language unavailable */) {
            Log.w(TAG, "google recognizer error " + e + (englishOnly ? " (English)" : " (Sinhala+English)"));
            if (!englishOnly) {   // Sinhala needs the internet: try English (works offline) before the last resort
                englishOnly = true;
                hint.setText("No Sinhala right now (no internet?): listening in English");
                googleListen();
                return;
            }
            voskListen();
        } else {
            state(St.ERROR, "MIC BUSY");
            hint.setText("Couldn't listen (error " + e + "). Tap TALK to try again.");
        }
    }

    /** Nothing yet, but he may still be about to speak: listen again quietly while the ~9 s last. */
    boolean retryGoogle() {
        if (System.currentTimeMillis() - listenStart > 9000 || !SpeechRecognizer.isRecognitionAvailable(this)) return false;
        ui.postDelayed(() -> { if (st == St.LISTEN) googleListen(); }, 150);
        return true;
    }

    /** He stayed quiet. Before anything was said: say so. Mid-conversation: the chat is over, slip away. */
    void quiet() {
        orb.level = 0;
        if (liveSaid != null && liveSaid.getText().length() == 0) { chat.removeView((View) liveSaid.getParent()); liveSaid = null; }
        if (pending) { state(St.WAIT, "THINKING"); return; }   // her answer is still coming
        if (camOn) {   // he's pointing the camera and may still be lining it up: wait much longer before going
            state(St.IDLE, "CAMERA ON");
            hint.setText("Tap TALK or the orb and ask about what you see.");
            closeLater(60000);
            return;
        }
        if (turns == 0) {
            state(St.IDLE, "DIDN'T CATCH THAT");
            hint.setText("Tap the orb or TALK and say it again.");
            closeLater(6000);
        } else {
            state(St.IDLE, "STANDING BY");
            hint.setText("Tap the orb to keep talking.");
            closeLater(2500);
        }
    }

    /** Offline fallback: Vosk without the wake grammar (English only, less accurate, but no Google needed). */
    void voskListen() {
        final int my = run;
        voskStop = false;
        hint.setText("Listening offline (English)");
        vosk = new Thread(() -> {
            AudioRecord ar = null;
            Recognizer rec = null;
            try {
                rec = new Recognizer(VoiceService.loadModel(this), VoiceService.RATE);
                int min = AudioRecord.getMinBufferSize(VoiceService.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceService.RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, VoiceService.RATE) * 2);
                ar.startRecording();
                short[] buf = new short[VoiceService.RATE / 10];
                long start = System.currentTimeMillis();
                boolean spoke = false;
                String text = "";
                while (!voskStop && System.currentTimeMillis() - start < 15000) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n <= 0) break;
                    long sum = 0;
                    for (int k = 0; k < n; k++) sum += Math.abs(buf[k]);
                    final float lvl = Math.min(1f, sum / (float) n / 2500f);
                    ui.post(() -> orb.level = lvl);
                    if (rec.acceptWaveForm(buf, n)) {
                        text = new JSONObject(rec.getResult()).optString("text");
                        if (!text.isEmpty()) break;
                    } else {
                        final String part = new JSONObject(rec.getPartialResult()).optString("partial");
                        if (!part.isEmpty()) { spoke = true; ui.post(() -> { if (run == my) heard(part, false); }); }
                    }
                    if (!spoke && System.currentTimeMillis() - start > 7000) break;
                }
                if (text.isEmpty()) text = new JSONObject(rec.getFinalResult()).optString("text");
                final String got = text;
                ui.post(() -> { if (run == my && st == St.LISTEN) heard(got, true); });
            } catch (Throwable t) {
                Log.e(TAG, "vosk listen", t);
                ui.post(() -> { if (run == my) { state(St.ERROR, "CAN'T LISTEN"); hint.setText(String.valueOf(t.getMessage())); } });
            } finally {
                if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
                if (rec != null) rec.close();
            }
        }, "pepa-capture");
        vosk.start();
    }

    void stopCapture() {
        voskStop = true;
        if (sr != null) { try { sr.cancel(); } catch (Exception ignored) { } }
    }

    /** Let go of Google's recognizer completely: while it holds a session, her voice comes out silent. */
    void releaseRecognizer() {
        stopCapture();
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) { } sr = null; }
    }

    void heard(String text, boolean done) {
        if (st != St.LISTEN) return;
        text = text == null ? "" : text.trim();
        if (!text.isEmpty()) {
            if (liveSaid == null) liveSaid = addOwner("");
            liveSaid.setText(cap(text));
            toBottom();
            if (camOn && shotStart == null) { shotStart = grab(); shotStartAt = System.currentTimeMillis(); }   // what he pointed at as he began
        }
        if (!done) return;
        orb.level = 0;
        if (text.isEmpty()) { if (!(voskStop && retryGoogle())) quiet(); return; }
        String p = plain(text);
        if (!locked && p.length() < 70 && voiceCmd(text, p)) return;
        if (!locked && p.length() < 70 && quickCam(text, p)) return;
        if (!locked && p.length() < 45 && CAM_FLIP.matcher(p).find()) {   // "flip the camera", "අනිත් පැත්ත හරවන්න"
            boolean front = p.matches(".*(front|selfie|ඉස්සරහ|මගේ පැත්ත|මාව).*"), back = p.matches(".*(back|rear|පිටිපස්ස).*");
            String s;
            if (!camOn) { camFront = front; s = camStart() ? (sinhala(text) ? "හරි, පෙන්නන්න." : "Okay, show me.") : null; }
            else {
                if (front != back ? camFront != front : true) camFlip();
                s = sinhala(text) ? "හරි, හැරෙව්වා." : "Okay, flipped it.";
            }
            if (s != null) { addPepa(s, null); toSay.add(s); releaseRecognizer(); speakNext(); }
            return;
        }
        if (camOn && CAM_OFF.matcher(p).matches()) {
            camStop();
            String s = sinhala(text) ? "හරි, කැමරාව ඕෆ් කළා." : "Okay, camera off.";
            addPepa(s, null);
            toSay.add(s);
            releaseRecognizer();
            speakNext();
            return;
        }
        if (!camOn && !locked && CAM_ASK.matcher(p).find()) {   // "look at this": the camera comes on by voice too
            boolean only = CAM_ONLY.matcher(p).matches();
            if (camStart()) {
                if (only) {
                    String s = sinhala(text) ? "හරි, පෙන්නන්න." : "Okay, show me.";
                    addPepa(s, null);
                    toSay.add(s);
                    releaseRecognizer();
                    speakNext();
                } else {   // he asked about it in the same breath: give the picture a moment to start, then send
                    final String said = cap(text);
                    final int my = ++run;
                    releaseRecognizer();
                    state(St.SEND, "OPENING CAMERA");
                    ui.postDelayed(() -> { if (run == my) send(said); }, 1600);
                }
                return;
            }
            if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;   // asking him first
        }
        if (goodbye(text)) {
            boolean si = sinhala(text);
            String bye = si ? "හරි, පස්සේ කතා කරමු!" : "Okay, talk later!";
            addPepa(bye, null);
            toSay.add(bye);
            closing = true;
            releaseRecognizer();
            speakNext();
            return;
        }
        send(cap(text));
    }

    // closing talk, any wording: everything he said is a mix of these and small words → the panel goes at once.
    // Anything else in the sentence ("WhatsApp එක වහන්න") goes to her, and she decides (END_VOICE).
    static final java.util.regex.Pattern CLOSE_WORDS = java.util.regex.Pattern.compile(
            "(?<![\\p{L}\\p{M}\\p{N}])(?:close( the)?( panel| voice| app| chat| call| conversation| yourself| it| this)?|go away|you can go|go to sleep|good ?night|go|"
            + "leave( me alone)?|bye bye|goodbye|good bye|bye|see you( later| soon)?|talk( to you)? later|later|"
            + "that'?s all|that is all|that'?s it|i'?m done|we'?re done|done|stop listening|stop|exit|quit|dismiss|"
            + "never ?mind|forget it|cancel|nothing|enough|end( the)?( call| chat| conversation)|shut down|turn off|sleep|good ?night|"
            + "බායි|ගිහින් එන්නම්|ගිහින් ඉන්න|ගිහින් එන්න|ගිහින්|යන්නකෝ|යන්න|පලයන්|වහලා දාන්න|වහන්නකෝ|වහන්න|ක්ලෝස් කරන්න|close කරන්න|"
            + "ඕෆ් කරන්න|off කරන්න|නවත්තලා දාන්න|නවත්තන්න|එච්චරයි|ඇති|ඉවරයි|කමක් නෑ|කමක් නැහැ|පස්සේ කතා කරමු|පස්සේ බලමු|"
            + "එහෙනම්|නිදාගන්න|සුබ රාත්‍රියක්|ගුඩ් නයිට්)(?![\\p{L}\\p{M}\\p{N}])");
    static final java.util.regex.Pattern CLOSE_FILLER = java.util.regex.Pattern.compile(
            "\\b(ok|okay|alright|all right|thanks|thank you|pepa|pepper|peppa|hey|now|please|you|the|panel|voice|for now|then|so|yeah|yes)\\b|"
            + "හරි|ස්තූතියි|තෑන්ක්ස්|ඔයාව|ඔයාට|ඔයා|දැන්|මේක|පැනල් එක|panel එක|voice එක|පෙපා|අනේ|ඉතින්|එක|ඕකේ|හා|කෝ|ඉතින්");

    /** Part of a word, Sinhala vowel signs included (they are marks, not letters). */
    static boolean wordChar(char c) {
        int ty = Character.getType(c);
        return Character.isLetterOrDigit(c) || ty == Character.NON_SPACING_MARK || ty == Character.COMBINING_SPACING_MARK || c == 0x200D;
    }

    static boolean goodbye(String text) {
        String t = text.toLowerCase(Locale.ROOT).replaceAll("[.!,?]", " ").replaceAll("\\s+", " ").trim();
        if (t.isEmpty() || t.length() > 60) return false;
        java.util.regex.Matcher m = CLOSE_WORDS.matcher(t);
        StringBuffer sb = new StringBuffer();
        int found = 0;
        while (m.find()) { found++; m.appendReplacement(sb, " "); }   // whole words only (the pattern's edges)
        m.appendTail(sb);
        if (found == 0) return false;
        String rest = CLOSE_FILLER.matcher(sb.toString()).replaceAll(" ").replaceAll("\\s+", "").trim();
        return rest.isEmpty();
    }

    static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    /* =================== 2. send to Pepa =================== */
    void send(final String text) { send(text, false); }

    void send(final String text, final boolean look) {
        final int my = ++run;
        if (!look) autoLooks = 0;
        releaseRecognizer();
        liveSaid = null;
        turns++;
        if (!look) lastSinhala = sinhala(text);
        if (seen == 0) seen = System.currentTimeMillis() - 800;   // her bot's message ids are times in ms
        pending = true;
        sentAt = System.currentTimeMillis();
        fillerSaid = false;
        state(St.SEND, "SENDING");
        hint.setText("");
        locked = keyguard().isKeyguardLocked();
        if (locked && camOn) camStop();   // a locked phone never sends what the camera sees
        final boolean lk = locked;
        // the camera's view: as he finished asking, plus as he began (if he moved it in between)
        final boolean cam = camOn && !lk;
        final Bitmap end = cam ? grab() : null;
        eyeOff();
        if (end != null) eyeFrame = end;
        final Bitmap start = cam && !camBoth && shotStart != null && System.currentTimeMillis() - shotStartAt > 1500 ? shotStart : null;
        shotStart = null;
        final String here = camFront ? "front" : "back", there = camFront ? "back" : "front";
        if (cam && camBoth) {   // both sides: the other one first, the live one last (her marks go on the last)
            state(St.SEND, "LOOKING BOTH WAYS");
            captureOther(other -> {
                if (run != my) return;
                if (other != null) { otherShot = other; showPip(true); }
                sendFrames(text, look, my, lk, other, there, end, here);
            });
            return;
        }
        sendFrames(text, look, my, lk, start, here, end, here);
    }

    void sendFrames(final String text, final boolean look, final int my, final boolean lk,
                    final Bitmap first, final String firstView, final Bitmap end, final String endView) {
        final boolean cam = camOn && !lk;
        final Bitmap start = first;
        new Thread(() -> {
            boolean ok = Bot.ensureUp(this, () -> ui.post(() -> { if (run == my) state(St.SEND, "WAKING HER UP"); }));
            if (!ok) {
                ui.post(() -> { if (run == my) { pending = false; state(St.ERROR, "ASLEEP");
                    hint.setText("She didn't wake up. Open the app (or Termux) once, then try again."); } });
                return;
            }
            String extra = "";
            if (cam) {
                long t = System.currentTimeMillis();
                JSONArray fs = new JSONArray();
                JSONArray views = new JSONArray();
                String a = upload(start, "cam-" + t + "-a.jpg"), b2 = upload(end, "cam-" + t + "-b.jpg");
                if (a != null) { fs.put(a); views.put(firstView); }
                if (b2 != null) { fs.put(b2); views.put(endView); }
                extra = ",\"camera\":true,\"files\":" + fs + ",\"views\":" + views + (look ? ",\"look\":true" : "")
                        + (fs.length() == 0 ? ",\"camera_failed\":true" : "");
            }
            boolean sent = Bot.postJson("/api/send", "{\"text\":" + Bot.jsonStr(text) + ",\"source\":\"voice\",\"locked\":" + lk + extra + "}");
            ui.post(() -> {
                if (run != my) return;
                if (!sent) { pending = false; state(St.ERROR, "NOT SENT"); hint.setText("Her bot didn't take it. Tap TALK and try again."); return; }
                if (!speakNext()) state(St.WAIT, "THINKING");
                startPoller();
            });
        }, "pepa-send").start();
    }

    /* =================== 3. her side of the conversation (one reader for the whole panel) =================== */
    void startPoller() {
        if (poller != null && poller.isAlive()) return;
        poller = new Thread(() -> {
            long lastLive = 0;
            while (alive) {
                String body = Bot.get("/api/messages?after=" + seen, 6000);
                if (body != null) {
                    try {
                        JSONArray ms = new JSONObject(body).getJSONArray("messages");
                        for (int k = 0; k < ms.length(); k++) {
                            final JSONObject m = ms.getJSONObject(k);
                            seen = Math.max(seen, m.getLong("id"));
                            String role = m.optString("role"), src = m.optString("source");
                            if (!src.startsWith("voice")) continue;
                            if ("pepa".equals(role)) ui.post(() -> fromPepa(m));
                            else if ("system".equals(role)) {
                                final String note = speakable(m.optString("text"), 160);
                                ui.post(() -> { if (st == St.WAIT) hint.setText(note); });
                            }
                        }
                    } catch (Exception ignored) { }
                }
                long now = System.currentTimeMillis();
                if (st == St.WAIT && now - lastLive > 2500) {
                    lastLive = now;
                    String lv = Bot.get("/api/live", 4000);
                    String d = "";
                    try { if (lv != null) d = new JSONObject(lv).optString("doing"); } catch (Exception ignored) { }
                    final String doing = d;
                    final long secs = (now - sentAt) / 1000;
                    // her bot went quiet without a spoken answer (failed, or answered only on screen): don't wait forever
                    boolean idle = false;
                    if (pending && now - lastFromPepa > 12000 && now - sentAt > 12000) {
                        String stj = Bot.get("/api/status", 4000);
                        try {
                            JSONObject o = stj == null ? null : new JSONObject(stj);
                            idle = o != null && !o.optBoolean("busy") && !o.optBoolean("side");
                        } catch (Exception ignored) { }
                    }
                    final boolean done = idle;
                    ui.post(() -> {
                        if (st != St.WAIT) return;
                        if (done) { pending = false; startListening(); return; }
                        hint.setText((doing.isEmpty() ? "" : doing + "\n")
                                + (secs > 40 ? "Taking a while. Just talk to cut in, or close me: she'll come back."
                                             : "Just talk to cut in"));
                    });
                }
                if (st == St.WAIT && !fillerSaid && pending && now - sentAt > 3500) ui.post(this::filler);
                try { Thread.sleep(900); } catch (InterruptedException e) { return; }
            }
        }, "pepa-convo");
        poller.start();
    }

    void fromPepa(JSONObject m) {
        shownUpTo = Math.max(shownUpTo, m.optLong("id"));
        lastFromPepa = System.currentTimeMillis();
        // a quick line while she's busy ("got it, changing that", "added to the queue") isn't the answer: keep waiting
        if (!"quick".equals(m.optString("kind"))) pending = false;
        String text = m.optString("text");
        JSONArray files = m.optJSONArray("files");
        if (keyguard().isKeyguardLocked() && !"voicelock".equals(m.optString("source"))) {
            // asked with the phone unlocked; it's locked now: never show or say it here
            locked = true;
            addPepa("🔒 I've got your answer. Unlock the phone to hear it.", null);
            state(St.IDLE, "UNLOCK TO HEAR");
            hint.setText("Tap OPEN APP to unlock.");
            return;
        }
        JSONObject ctl = m.optJSONObject("ctl");
        if (ctl != null) pepaCtl(ctl);
        if (!text.trim().isEmpty() || (files != null && files.length() > 0)) addPepa(speakable(text, 4000), files);
        JSONArray marks = m.optJSONArray("marks");
        if (marks != null && marks.length() > 0 && camOn && eyeFrame != null) eyeOn(eyeFrame, marks);
        String say = speakable(text, 700);
        if (say.isEmpty() && files != null && files.length() > 0) say = sinhala(text) || lastSinhala ? "මෙන්න බලන්න." : "Here, take a look.";
        if (!say.isEmpty()) toSay.add(say);
        if (text.length() > 700) hint.setText("The full answer is in the chat.");
        if (st == St.LISTEN && (liveSaid == null || liveSaid.getText().length() == 0)) releaseRecognizer();   // he hasn't started: she goes
        if (st != St.LISTEN && st != St.SPEAK && !speakNext()) {   // nothing to say (a pure control answer)
            if (pendingLook != null) doLook();
            else if (closing) { state(St.IDLE, "LINK CLOSED"); ui.postDelayed(this::finish, 700); }
        }
    }

    /** Her panel controls: CAM lines, LOOK, PANEL: close. */
    void pepaCtl(JSONObject ctl) {
        JSONArray cmds = ctl.optJSONArray("cam");
        for (int k = 0; cmds != null && k < cmds.length(); k++) {
            String c = cmds.optString(k);
            if (locked) break;
            if (c.equals("on")) { if (!camOn) camStart(); }
            else if (c.equals("off")) { if (camOn) camStop(); }
            else if (c.equals("front") || c.equals("back") || c.equals("both")) camTo(c);
            else if (c.equals("torch on")) { if (!camOn) { camFront = false; camStart(); } setTorch(true); }
            else if (c.equals("torch off")) setTorch(false);
            else if (c.equals("zoom in")) setZoom(zoom * 1.8f);
            else if (c.equals("zoom out")) setZoom(zoom / 1.8f);
            else if (c.startsWith("zoom ")) { try { setZoom(Float.parseFloat(c.substring(5))); } catch (Exception ignored) { } }
            else if (c.equals("photo")) savePhoto();
        }
        String look = ctl.optString("look", "");
        if (!look.isEmpty() && !locked && autoLooks < 2) pendingLook = look;
        if (ctl.optBoolean("close")) closing = true;
    }

    /** She asked to see another way: turn the camera, give it a moment, send her the view. */
    void doLook() {
        String v = pendingLook;
        pendingLook = null;
        if (v == null || locked) { startListening(); return; }
        autoLooks++;
        boolean wasOn = camOn;
        if (!camTo(v)) { startListening(); return; }
        state(St.SEND, "LOOKING");
        final int my = ++run;
        ui.postDelayed(() -> { if (run == my) send("(" + v + " camera view)", true); }, wasOn ? 1500 : 2000);
    }

    /** A small human noise while she works on it ("hmm, one sec"), once per question. */
    void filler() {
        if (st != St.WAIT || fillerSaid || !ttsReady || !toSay.isEmpty()) return;
        fillerSaid = true;
        String[] en = {"Hmm, one sec.", "Let me check.", "Okay, give me a second.", "Mm, hold on."};
        String[] si = {"හ්ම්, පොඩ්ඩක් ඉන්න.", "එක තත්පරයක්.", "හරි, බලන්නම්.", "ඉන්න, බලලා කියන්නම්."};
        String[] pick = lastSinhala ? si : en;
        String f = pick[(int) (Math.random() * pick.length)];
        say(f, "filler", false);
    }

    /* =================== 4. speak =================== */
    boolean speakNext() {
        if (toSay.isEmpty() || !ttsReady) return false;
        String s = toSay.poll();
        releaseRecognizer();
        state(St.SPEAK, "SPEAKING");
        hint.setText("Just talk (or tap the orb) to cut in");
        say(s, "say", true);
        pulse();
        startBarge();
        return true;
    }

    void say(String s, String id, boolean queue) {
        boolean si = sinhala(s);
        int ok = tts.setLanguage(si ? new Locale("si", "LK") : Locale.US);
        if (si && ok < 0) hint.setText("No Sinhala voice yet: Settings → Text-to-speech → install Sinhala.");
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(speech()).build();
            ((AudioManager) getSystemService(AUDIO_SERVICE)).requestAudioFocus(focus);
        }
        if (!queue) stopVoice();
        java.io.File out = new java.io.File(getCacheDir(), "say-" + (++synthN) + ".wav");
        String sid = "syn:" + synthN;
        synth.put(sid, new Utt(id, out, voiceGen, s));
        if (tts.synthesizeToFile(s, new Bundle(), out, sid) != TextToSpeech.SUCCESS) {
            synth.remove(sid);
            tts.speak(s, TextToSpeech.QUEUE_ADD, new Bundle(), id);
        }
    }

    /* ======= her voice, played by the panel itself: it knows how loud she is at every moment, so it can
       tell his voice from her own coming back into the mic (this phone's echo cancelling does nothing) ======= */
    static class Utt {
        final String id, text; final java.io.File file; final int gen;
        Utt(String id, java.io.File file, int gen, String text) { this.id = id; this.file = file; this.gen = gen; this.text = text; }
    }
    final java.util.concurrent.ConcurrentHashMap<String, Utt> synth = new java.util.concurrent.ConcurrentHashMap<>();
    final java.util.concurrent.LinkedBlockingQueue<Utt> playQ = new java.util.concurrent.LinkedBlockingQueue<>();
    volatile int voiceGen = 0;
    int synthN = 0;
    Thread player;

    /* ONE continuous stream for as long as the panel is open (silence between sentences): the speaker-to-mic delay never
       changes, so the echo canceller stays locked on. Everything written is kept in a ring, so the barge-in listener
       knows exactly what is coming out of the speaker at every moment. */
    static final int OUT = 24000, BLK = OUT / 50;          // 20 ms blocks
    final short[] ring = new short[OUT * 10];               // the last 10 s written
    final float[] ringE = new float[ring.length / BLK];     // its loudness per 20 ms block
    volatile long written = 0;                              // frames written so far
    volatile long speechFrom = -1, speechUntil = -1;        // where the current/last sentence sits in the stream
    volatile AudioTrack outTrack;

    /** Frames that have come out so far (-1 before the stream runs). Never stopped or flushed, so it lines up with "written". */
    long head() {
        AudioTrack t = outTrack;
        if (t == null) return -1;
        try { return t.getPlaybackHeadPosition() & 0xFFFFFFFFL; } catch (Exception e) { return -1; }
    }

    /** Loudest 20 ms block of what was written, over blocks [b0, b1] (only blocks still in the ring and already written). */
    float ringMax(long b0, long b1) {
        long w = written;
        long lo = Math.max(Math.max(0, b0), (w - ring.length) / BLK + 1), hi = Math.min(b1, (w - 1) / BLK);
        float m = 0;
        for (long b = lo; b <= hi; b++) m = Math.max(m, ringE[(int) (b % ringE.length)]);
        return m;
    }

    /** One sample of what was written at stream position p (0 if not in the ring). */
    float ringAt(long p) {
        long w = written;
        if (p < 0 || p >= w || p <= w - ring.length) return 0;
        return ring[(int) (p % ring.length)];
    }

    /** Write to the stream (blocks in real time), keeping a copy and its loudness for the listener. */
    void write(AudioTrack t, short[] pcm, int off, int n) {
        long w = written;
        for (int i = 0; i < n; i++) ring[(int) ((w + i) % ring.length)] = pcm[off + i];
        for (long b = w / BLK; b <= (w + n - 1) / BLK; b++) {
            long sum = 0; int cnt = 0;
            for (long i = b * BLK; i < Math.min((b + 1) * BLK, w + n); i++) { sum += Math.abs(ring[(int) (i % ring.length)]); cnt++; }
            ringE[(int) (b % ringE.length)] = cnt == 0 ? 0 : sum / (float) cnt;
        }
        written = w + n;
        int done = 0;
        while (done < n) { int k = t.write(pcm, off + done, n - done); if (k <= 0) break; done += k; }
    }

    void startPlayer() {
        player = new Thread(() -> {
            AudioTrack t = null;
            short[] quiet = new short[BLK];
            try {
                int min = AudioTrack.getMinBufferSize(OUT, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                t = new AudioTrack.Builder().setAudioAttributes(speech())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(OUT).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(Math.max(min, OUT / 25 * 2))   // ~40 ms: she stops quickly when cut off
                        .build();
                outTrack = t;
                t.play();
                while (alive && !isDestroyed() && !dead) {
                    Utt u = playQ.poll();
                    if (u == null) { write(t, quiet, 0, BLK); continue; }   // silence keeps the stream (and its delay) steady
                    play(t, u, quiet);
                }
            } catch (Throwable e) {
                Log.w(TAG, "player: " + e);
            } finally {
                outTrack = null;
                if (t != null) { try { t.stop(); } catch (Exception ignored) { } t.release(); }
            }
        }, "pepa-voice");
        player.start();
    }

    /** Her voice quieter while she checks who is talking (or back to normal). */
    void duck(boolean on) {
        AudioTrack t = outTrack;
        if (t != null) try { t.setVolume(on ? 0.25f : 1f); } catch (Exception ignored) { }
    }

    /** Stop her talking right now (and drop whatever was still to come). What's already in the speaker's ~40 ms buffer finishes. */
    void stopVoice() {
        duck(false);
        voiceGen++;
        synth.clear();
        playQ.clear();
        if (tts != null) tts.stop();
    }

    static int le16(byte[] b, int p) { return (b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8; }
    static int le32(byte[] b, int p) { return le16(b, p) | le16(b, p + 2) << 16; }

    void play(AudioTrack t, Utt u, short[] quiet) {
        boolean played = false;
        try {
            if (u.gen == voiceGen && u.file.exists()) {
                byte[] all = java.nio.file.Files.readAllBytes(u.file.toPath());
                int rate = 24000, ch = 1, bits = 16, off = -1, len = 0, p = 12;
                while (p + 8 <= all.length) {
                    String tag = new String(all, p, 4, java.nio.charset.StandardCharsets.US_ASCII);
                    int sz = le32(all, p + 4);
                    if (tag.equals("fmt ")) { ch = le16(all, p + 10); rate = le32(all, p + 12); bits = le16(all, p + 22); }
                    else if (tag.equals("data")) { off = p + 8; len = sz <= 0 || sz > all.length - off ? all.length - off : sz; break; }
                    p += 8 + sz + (sz & 1);
                }
                if (off > 0 && bits == 16 && ch >= 1 && rate > 0) {
                    int frames = len / (2 * ch);
                    short[] src = new short[frames];
                    for (int i = 0; i < frames; i++) {
                        int acc = 0;
                        for (int c = 0; c < ch; c++) acc += (short) le16(all, off + (i * ch + c) * 2);
                        src[i] = (short) (acc / ch);
                    }
                    short[] pcm = src;
                    if (rate != OUT) {   // the stream runs at one rate
                        int n = (int) ((long) frames * OUT / rate);
                        pcm = new short[n];
                        for (int i = 0; i < n; i++) {
                            double q = (double) i * rate / OUT;
                            int a = (int) q; float fr = (float) (q - a);
                            float va = src[Math.min(a, frames - 1)], vb = src[Math.min(a + 1, frames - 1)];
                            pcm[i] = (short) (va + (vb - va) * fr);
                        }
                    }
                    speechFrom = written;
                    long end = written + pcm.length;
                    speechUntil = end;
                    int w = 0;
                    while (w < pcm.length && u.gen == voiceGen) {
                        int n = Math.min(BLK, pcm.length - w);
                        write(t, pcm, w, n);
                        w += n;
                    }
                    if (u.gen != voiceGen) { speechUntil = written; return; }   // cut off: the rest is dropped
                    long until = System.currentTimeMillis() + 3000;
                    while (u.gen == voiceGen && head() >= 0 && head() < end && System.currentTimeMillis() < until) write(t, quiet, 0, BLK);
                    played = true;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "play: " + e);
        } finally {
            u.file.delete();
        }
        if (u.gen != voiceGen) return;
        if (!played) { tts.speak(u.text, TextToSpeech.QUEUE_ADD, new Bundle(), u.id); return; }   // the plain way
        final String id = u.id;
        ui.post(() -> spoke(id));
    }

    /* call mode: on this phone the echo-cancelled mic only works during a "call" (otherwise it gives pure silence) */
    volatile boolean comm = false;
    static boolean rawBarge = true;    // measured on the Moto G04s: its call-mode mic gives only silence, so the plain mic   // call mode gave silence anyway: use the plain mic from then on

    static AudioAttributes callVoice() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    void commOn() {
        if (comm || rawBarge) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try {
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            android.media.AudioDeviceInfo speaker = null;
            boolean headset = false;
            for (android.media.AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                int t = d.getType();
                if (t == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) speaker = d;
                if (t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || t == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || t == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) headset = true;
            }
            if (!headset && speaker != null) am.setCommunicationDevice(speaker);   // loud speaker, not the earpiece
            comm = true;
        } catch (Exception e) {
            Log.w(TAG, "call mode: " + e);
        }
    }

    void commOff() {
        if (!comm) return;
        comm = false;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try { am.clearCommunicationDevice(); am.setMode(AudioManager.MODE_NORMAL); } catch (Exception e) { Log.w(TAG, "call mode off: " + e); }
    }

    void dropFocus() {
        if (focus != null) { ((AudioManager) getSystemService(AUDIO_SERVICE)).abandonAudioFocusRequest(focus); focus = null; }
    }

    void pulse() {
        if (st != St.SPEAK) return;
        orb.level = 0.35f + (float) Math.random() * 0.5f;
        ui.postDelayed(this::pulse, 110);
    }

    /** One thing said. More to say → say it; still waiting → wait; otherwise his turn again (the conversation goes on). */
    void spoke(String id) {
        if ("filler".equals(id)) { if (st == St.WAIT) dropFocus(); return; }
        if (st != St.SPEAK) return;
        orb.level = 0;
        if (speakNext()) return;
        stopBarge();
        dropFocus();
        if (pendingLearn && !closing) { pendingLearn = false; learnVoice(); return; }
        if (pendingLook != null && !closing) { doLook(); return; }
        if (closing) { state(St.IDLE, "LINK CLOSED"); ui.postDelayed(this::finish, 700); return; }
        if (pending) { state(St.WAIT, "THINKING"); return; }
        if (CmdReceiver.chatting) {   // she's chatting for him in WhatsApp under this panel: get out of its way
            state(St.IDLE, "CHATTING FOR YOU");
            hint.setText("Say \"Pepa\" to talk to me.");
            ui.postDelayed(() -> { if (st == St.IDLE) { closedByUser = true; finish(); } }, 1200);
            return;
        }
        ui.postDelayed(() -> { if (st == St.SPEAK || st == St.IDLE) startListening(); }, 250);
    }

    void closeLater(long ms) {
        final int my = run;
        ui.postDelayed(() -> { if (run == my && (st == St.IDLE || st == St.ERROR)) { closedByUser = true; finish(); } }, ms);
    }

    void openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        closedByUser = true;
        KeyguardManager km = keyguard();
        if (km.isKeyguardLocked()) {
            unlocking = true;
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override public void onDismissSucceeded() { unlocking = false; startActivity(i); finish(); }
                @Override public void onDismissCancelled() { unlocking = false; }
                @Override public void onDismissError() { unlocking = false; }
            });
        } else {
            startActivity(i);
            finish();
        }
    }

    /* =================== his voiceprint: only HIS voice cuts her off =================== */
    static final java.util.regex.Pattern LEARN_VOICE = java.util.regex.Pattern.compile("(learn|remember|train|record|save)( on| to)? (my|owner'?s?) voice|voice (training|print|id)|"
            + "(මගේ|මාගේ|මගෙ) (කටහඬ|කටහඩ|සද්දෙ|සද්දය|හඬ)(ට)? ?(ඉගෙන|පුරුදු|මතක|අඳුන|අදුන|රෙකෝඩ්|record|save)");
    static final java.util.regex.Pattern FORGET_VOICE = java.util.regex.Pattern.compile("(forget|delete|remove|reset|clear) (my |the )?voice|"
            + "(මගේ|මාගේ|මගෙ)? ?(කටහඬ|කටහඩ|සද්දෙ|හඬ) ?(අමතක|මකන්න|මකලා|අයින්|reset|delete)");
    boolean pendingLearn = false;
    static volatile boolean fakeTrigger = false;   // test only (voicetest vpgate)

    boolean voiceCmd(String text, String p) {
        boolean si = sinhala(text);
        String s;
        if (FORGET_VOICE.matcher(p).find()) {
            Voiceprint.forgetFile(this);
            s = si ? "හරි, ඔයාගේ කටහඬ අමතක කළා. දැන් ඕනම කෙනෙක්ට මාව නවත්තන්න පුළුවන්." : "Okay, I forgot your voice. Anyone can cut me off again.";
        } else if (LEARN_VOICE.matcher(p).find()) {
            pendingLearn = true;
            Voiceprint.preload(this);
            s = si ? "හරි, මම ඔයාගේ කටහඬ ඉගෙන ගන්නම්. මම කතා කරලා ඉවර වුණාම, තත්පර පහළොවක් විතර ඕනම දෙයක් ගැන සාමාන්‍ය විදිහට කතා කරන්න. ඔයා විතරක්."
                   : "Okay, I'll learn your voice. When I stop, just talk to me normally for about fifteen seconds, about anything. Only you, please.";
        } else return false;
        addPepa(s, null);
        toSay.add(s);
        releaseRecognizer();
        speakNext();
        return true;
    }

    /** Records ~14 s of his speech (only the parts that are speech) and learns his voiceprint from it. */
    void learnVoice() {
        final boolean si = lastSinhala;
        final int my = ++run;
        releaseRecognizer();
        state(St.SEND, "LEARNING YOUR VOICE");
        hint.setText(si ? "කතා කරන්න… 0%" : "Keep talking… 0%");
        new Thread(() -> {
            float cons = Float.NaN;
            AudioRecord ar = null;
            Hear h = null;
            try {
                Voiceprint vp = Voiceprint.get(this);
                if (vp == null) throw new IllegalStateException("no model");
                h = Hear.make(this);
                int min = AudioRecord.getMinBufferSize(Voiceprint.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Voiceprint.RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Voiceprint.RATE) * 2);
                ar.startRecording();
                int need = Voiceprint.RATE * 14;
                float[] speech = new float[need];
                int got = 0;
                short[] buf = new short[Voiceprint.RATE / 20];
                float[] zero = new float[Hear.F];
                long start = System.currentTimeMillis(), shown = 0;
                while (got < need && run == my && !dead && System.currentTimeMillis() - start < 50_000) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n <= 0) break;
                    for (int k = 0; k + Hear.F <= n; k += Hear.F) {   // through the same cleaning as the checks later, so they compare like with like
                        float[] o = h.frame(zero, buf, k);
                        if (h.speech) for (int i = 0; i < Hear.F && got < need; i++) speech[got++] = o[i];
                    }
                    h.takeClean();
                    long now = System.currentTimeMillis();
                    if (now - shown > 400) {
                        shown = now;
                        final int pct = got * 100 / need;
                        ui.post(() -> { if (run == my) hint.setText((si ? "කතා කරන්න… " : "Keep talking… ") + pct + "%"); });
                    }
                }
                if (run == my && got >= Voiceprint.RATE * 8) cons = vp.learn(speech, got);
                Log.i(TAG, "learn voice: " + got / Voiceprint.RATE + " s of speech, consistency " + cons);
            } catch (Throwable t) {
                Log.w(TAG, "learn voice: " + t);
            } finally {
                if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
                if (h != null) h.close();
            }
            final float c = cons;
            ui.post(() -> {
                if (run != my || dead) return;
                String s;
                if (Float.isNaN(c)) s = si ? "සමාවෙන්න, මට ඇති තරම් ඇහුණේ නෑ. ආයෙත් \"මගේ කටහඬ ඉගෙන ගන්න\" කියන්න." : "Sorry, I didn't hear enough. Say \"learn my voice\" to try again.";
                else if (c < 0.5f) s = si ? "හරි, ඉගෙන ගත්තා, ඒත් ටිකක් ඝෝෂාකාරී වුණා. නිහඬ තැනක ඉඳන් ආයෙත් කරොත් හොඳයි." : "Got it, but it was a bit noisy. Doing it again somewhere quiet would make it better.";
                else s = si ? "හරි, දැන් ඔයාගේ කටහඬ මට අඳුනනවා. දැන් ඔයාට විතරයි මාව නවත්තන්න පුළුවන්." : "Got it! Now only your voice can cut me off.";
                addPepa(s, null);
                toSay.add(s);
                speakNext();
            });
        }, "pepa-learn").start();
    }

    /* =================== cutting in while she talks =================== */
    void interrupt() {
        if (st != St.SPEAK && st != St.WAIT) return;
        Log.i(TAG, "cut in");
        toSay.clear();
        stopVoice();
        stopBarge();
        quietStart = true;   // he's already talking: no beep over him
        startListening();
        hint.setText(sinhalaHint() ? "කියන්න…" : "Go on…");
    }

    boolean quietStart = false;
    boolean sinhalaHint() { return lastSinhala; }

    // cutting in by just talking: his voice has to stand clearly above what the mic hears anyway
    // (her own voice coming back through the echo canceller while she talks, the room while she thinks)
    static final float BARGE_MIN = 700;    // his voice, at least (mean level of a 50 ms piece)
    static final float BARGE_OVER = 1.8f;  // and this much above what her own voice should bring back
    static final float ECHO_MIN = 0.6f;    // her echo is never assumed quieter than this (measured 0.3-0.9 on the Moto G04s speaker)
    static float echoGain = 1.0f;          // learned, kept between sentences and panels
    // after the echo canceller (AEC3) has taken her out and Silero says it's speech:
    static final float CLEAN_MIN = 400;      // his voice while she's quiet/thinking (what's left of the mic, mean of 50 ms)
    static final float CLEAN_MIN_HER = 400;  // his voice over her
    static final float CLEAN_GAIN_MIN = 0.03f;
    // how much of her is still left after the canceller: the 80th percentile of the last 3 s of her talking
    // (one spike while the canceller settles must not lock him out); kept between panels
    static final float[] cgRing = new float[60];
    static int cgN = 0;
    static float cleanGain() {
        if (cgN < 10) return 0.3f;
        int n = Math.min(cgN, cgRing.length);
        float[] c = java.util.Arrays.copyOf(cgRing, n);
        java.util.Arrays.sort(c);
        return Math.max(CLEAN_GAIN_MIN, c[(int) (n * 0.8f)]);
    }
    Hear hear;                               // the echo canceller + speech detector (made by the barge-in thread, kept for the panel)
    volatile boolean dead = false;

    static float median(float[] ring, int count) {
        int n = Math.min(count, ring.length);
        if (n == 0) return 0;
        float[] c = java.util.Arrays.copyOf(ring, n);
        java.util.Arrays.sort(c);
        return c[n / 2];
    }

    /** Listens on the echo-cancelled mic while she talks or thinks: he cuts in by simply talking (or "Hey Pepa"). */
    void startBarge() {
        if (barge != null && barge.isAlive()) return;
        bargeStop = false;
        commOn();
        barge = new Thread(() -> {
            AudioRecord ar = null;
            Recognizer rec = null;
            AcousticEchoCanceler aec = null;
            NoiseSuppressor ns = null;
            try {
                rec = new Recognizer(VoiceService.loadModel(this), VoiceService.RATE, VoiceService.GRAMMAR);
                int min = AudioRecord.getMinBufferSize(VoiceService.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                ar = new AudioRecord(rawBarge ? MediaRecorder.AudioSource.VOICE_RECOGNITION : MediaRecorder.AudioSource.VOICE_COMMUNICATION, VoiceService.RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, VoiceService.RATE) * 2);
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) return;
                if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(ar.getAudioSessionId()); if (aec != null) aec.setEnabled(true); }
                if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(ar.getAudioSessionId()); if (ns != null) ns.setEnabled(true); }
                ar.startRecording();
                Log.i("PepaBarge", "mic " + (rawBarge ? "plain" : "call") + " aec=" + AcousticEchoCanceler.isAvailable() + "/" + (aec != null && aec.getEnabled())
                        + " ns=" + (ns != null && ns.getEnabled()));
                short[] buf = new short[VoiceService.RATE / 20];   // 50 ms
                float[] quietRing = new float[40], cleanRing = new float[40];
                int quietN = 0, cleanQN = 0, loud = 0, loudRaw = 0;
                float g = echoGain;   // how loud her voice comes back into the mic for what's played (learned while she talks)
                float cg = cleanGain(); // how much of that is still left after the echo canceller
                if (hear == null) hear = Hear.make(this);
                final Hear h = hear;
                final boolean smart = h.hasVad();
                final int SUB = Hear.F;
                final float[] rend = new float[SUB];
                double rpos = -1;
                long t0 = System.currentTimeMillis(), logAt = 0, metAt = 0;
                // only HIS voice: when someone talks she drops her volume at once, listens ~1 s more, and stops only if it's him
                final Voiceprint vp = Voiceprint.learned(this) ? Voiceprint.ready() : null;   // (still loading: anyone cuts in meanwhile)
                final boolean onlyHim = vp != null && vp.hasMine();
                final float[] heardRing = new float[VoiceService.RATE * 3];   // the last 3 s, her voice taken out
                long hw = 0;                                                  // samples written to it
                final float[] check = new float[VoiceService.RATE * 3];      // the speech being checked
                int checkN = 0;
                long checkAt = 0, coolUntil = 0;
                boolean checking = false;
                while (!bargeStop) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n <= 0) break;
                    long sum = 0;
                    for (int k = 0; k < n; k++) sum += Math.abs(buf[k]);
                    float mic = sum / (float) n;
                    long now = System.currentTimeMillis();
                    // what is coming out of the speaker: the stream position runs ~200 ms ahead of the sound (the canceller
                    // measures 130-230 ms), so "her" = the loudest of the last 300 ms written before it; she counts as
                    // talking while any of her voice is within ~0.5 s behind or 0.2 s ahead of it
                    long hd = head();
                    long hb = hd / BLK;
                    boolean talking = hd >= 0 && ringMax(hb - 25, hb + 10) > 120;
                    float win = talking ? ringMax(hb - 15, hb + 1) : 0;
                    // her voice taken out of the mic, 10 ms at a time, next to exactly what the speaker is playing then
                    int subs = n / SUB;
                    double step = OUT / 100.0;
                    for (int s = 0; s < subs; s++) {
                        if (hd >= 0) {
                            double want = hd - (subs - 1 - s) * step;
                            if (rpos < 0 || Math.abs(rpos - want) > step * 8) rpos = want;
                            for (int i = 0; i < SUB; i++) {
                                double p = rpos + i * step / SUB;
                                long a = (long) Math.floor(p);
                                float fr = (float) (p - a);
                                float va = ringAt(a), vb = ringAt(a + 1);
                                rend[i] = va + (vb - va) * fr;
                            }
                            rpos += step;
                        } else java.util.Arrays.fill(rend, 0);
                        float[] o = h.frame(rend, buf, s * SUB);
                        for (int i = 0; i < SUB; i++) heardRing[(int) ((hw + i) % heardRing.length)] = o[i];
                        hw += SUB;
                        if (checking && h.speech && checkN + SUB <= check.length) { System.arraycopy(o, 0, check, checkN, SUB); checkN += SUB; }
                    }
                    float clean = h.takeClean();
                    float noise = median(quietRing, quietN);
                    float thr = Math.max(BARGE_MIN, noise * 3.5f) + BARGE_OVER * g * win;   // loudness only (no detector)
                    float cnoise = median(cleanRing, cleanQN);
                    float cthr = Math.max(talking ? CLEAN_MIN_HER : CLEAN_MIN, cnoise * 3.5f) + BARGE_OVER * cg * win;
                    boolean over = now - t0 > 300 && (smart ? clean > cthr && h.speech : mic > thr);
                    loud = over ? loud + 1 : 0;
                    // over her, the plain loudness check (already proven with his voice) still counts too, in case the canceller swallows him
                    loudRaw = smart && talking && now - t0 > 300 && mic > thr ? loudRaw + 1 : 0;
                    if (loud == 0 && loudRaw == 0) {
                        if (!talking || win < 150) {   // the room
                            quietRing[quietN++ % quietRing.length] = mic;
                            cleanRing[cleanQN++ % cleanRing.length] = clean;
                        } else if (win > 400 && hd - speechFrom > OUT * 3 / 10) {   // her voice playing (and reaching the mic by now): learn how loud it comes back
                            float ratio = mic / win;
                            g = Math.max(ECHO_MIN, ratio > g ? g * 0.6f + ratio * 0.4f : g * 0.985f + ratio * 0.015f);
                            echoGain = g;
                            cgRing[cgN++ % cgRing.length] = clean / win;
                            cg = cleanGain();
                        }
                    }
                    boolean fin = rec.acceptWaveForm(buf, n);
                    String heard = fin ? new JSONObject(rec.getResult()).optString("text")
                                       : new JSONObject(rec.getPartialResult()).optString("partial");
                    if (now - logAt > 500) {
                        logAt = now;
                        String met = "";
                        if (now - metAt > 2000) { metAt = now; met = " " + h.metrics(); }
                        Log.d("PepaBarge", (talking ? "HER" : "QUIET") + " mic=" + (int) mic + " clean=" + (int) clean + " her=" + (int) win
                                + " cg=" + String.format(Locale.US, "%.2f", cg) + " cthr=" + (int) cthr + " sp=" + h.speechRun
                                + " g=" + String.format(Locale.US, "%.2f", g) + " thr=" + (int) thr + " loud=" + loud + met);
                    }
                    // "Hey Pepa" still works, but only while she's silent (her own voice can sound like it)
                    boolean byName = !talking && !heard.isEmpty() && VoiceService.WAKE.matcher(heard).find();
                    if (fakeTrigger && talking && now - t0 > 3000) { fakeTrigger = false; loudRaw = 9; Log.i(TAG, "vpgate: forced trigger"); }
                    boolean byVoice = (loud >= (talking ? 4 : 3) && (!smart || h.speechRun >= 3)) || loudRaw >= 4;   // 200 ms over her, 150 ms in the quiet; ~100 ms of real speech
                    if (onlyHim && (byName || byVoice || checking)) {
                        if (!checking) {
                            if (now < coolUntil) { loud = 0; loudRaw = 0; continue; }
                            checking = true;
                            checkAt = now;
                            // start with the last 0.35 s (the speech that set it off)
                            int pre = Math.min(VoiceService.RATE * 35 / 100, (int) Math.min(hw, heardRing.length));
                            for (int i = 0; i < pre; i++) check[i] = heardRing[(int) ((hw - pre + i) % heardRing.length)];
                            checkN = pre;
                            duck(true);
                            Log.i(TAG, "someone talking: checking the voice (" + (talking ? "over her" : "quiet") + ")");
                        }
                        boolean enough = checkN >= VoiceService.RATE * 11 / 10, late = now - checkAt > 2200;
                        if (!enough && !late) { loud = 0; loudRaw = 0; continue; }
                        // under 0.8 s of speech is too little to tell: she carries on
                        float sc = checkN >= VoiceService.RATE * 8 / 10 ? vp.score(check, 0, checkN) : Float.NaN;
                        Log.i(TAG, "voice check: score=" + String.format(Locale.US, "%.2f", sc) + " speech=" + checkN * 1000 / VoiceService.RATE + "ms took="
                                + (System.currentTimeMillis() - now) + "ms");
                        checking = false;
                        if (!(sc >= Voiceprint.THRESHOLD)) {   // not him (or too little to tell): she carries on
                            duck(false);
                            coolUntil = System.currentTimeMillis() + 1500;
                            loud = 0; loudRaw = 0;
                            continue;
                        }
                        byVoice = true;
                    }
                    if (byName || byVoice) {
                        Log.i(TAG, "barge-in: " + (byName ? heard : "voice mic=" + (int) mic + " clean=" + (int) clean + " cthr=" + (int) cthr + " sp=" + h.speechRun
                                + " thr=" + (int) thr + (loudRaw >= 4 ? " (loudness)" : "") + (talking ? " (over her)" : "")));
                        ui.post(this::interrupt);
                        break;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "barge: " + t);
            } finally {
                if (ar != null) { try { ar.stop(); } catch (Exception ignored) { } ar.release(); }
                if (aec != null) aec.release();
                if (ns != null) ns.release();
                if (rec != null) rec.close();
                if (dead && hear != null) hear.close();
            }
        }, "pepa-barge");
        barge.start();
    }

    void stopBarge() {
        bargeStop = true;
        duck(false);
        Thread b = barge;
        if (b != null && b != Thread.currentThread()) { try { b.join(300); } catch (InterruptedException ignored) { } }
        commOff();
    }

    void beep() {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 30);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 80);
            ui.postDelayed(tg::release, 400);
        } catch (Exception ignored) { }
    }

    static boolean sinhala(String s) {
        for (int k = 0; k < s.length(); k++) { char c = s.charAt(k); if (c >= 0x0D80 && c <= 0x0DFF) return true; }
        return false;
    }

    /** Text fit to be read aloud: no Markdown, links, code or emoji; cut at a sentence end. */
    static String speakable(String s, int max) {
        s = s.replaceAll("(?s)```.*?```", " (code in the chat) ");
        s = s.replaceAll("(?m)^\\s*SEND_FILE:.*$", "");
        s = s.replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1");
        s = s.replaceAll("https?://\\S+", "a link");
        s = s.replaceAll("[*_`#>|~]+", "");
        s = s.replaceAll("(?m)^\\s*[-•]\\s+", "");
        s = s.replaceAll("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]", "");
        s = s.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
        if (s.length() <= max) return s;
        String cut = s.substring(0, max);
        int end = Math.max(cut.lastIndexOf(". "), Math.max(cut.lastIndexOf("? "), cut.lastIndexOf("! ")));
        return (end > max / 3 ? cut.substring(0, end + 1) : cut) + " …";
    }

    /* =================== pieces of the look =================== */
    /** A ScrollView that grows with the conversation up to a height, then scrolls. */
    /* =================== Pepa Eye: she points at things on the picture she looked at =================== */
    EyeView eye;
    Bitmap eyeFrame;   // the last picture sent to her: her marks are placed on it

    void eyeOn(Bitmap frame, JSONArray marks) {
        eye.show(frame, marks);
        eye.setVisibility(View.VISIBLE);
        eye.setAlpha(0f);
        eye.animate().alpha(1f).setDuration(220).start();
        final long shown = eye.shownAt;
        ui.postDelayed(() -> { if (eye.shownAt == shown) eyeOff(); }, 14000);   // then back to live
    }

    void eyeOff() {
        if (eye == null || eye.getVisibility() != View.VISIBLE) return;
        eye.shownAt = 0;
        eye.animate().alpha(0f).setDuration(200).withEndAction(() -> { eye.setVisibility(View.GONE); eye.clear(); }).start();
    }

    /** The frozen picture, the room dimmed around what she means, glowing boxes and pulsing points with labels. */
    static class EyeView extends View {
        final float dp;
        Bitmap frame;
        final ArrayList<float[]> boxes = new ArrayList<>(), points = new ArrayList<>();
        final ArrayList<String> boxLabels = new ArrayList<>(), pointLabels = new ArrayList<>();
        long shownAt = 0;
        final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG), dim = new Paint(), glow = new Paint(Paint.ANTI_ALIAS_FLAG),
                line = new Paint(Paint.ANTI_ALIAS_FLAG), corner = new Paint(Paint.ANTI_ALIAS_FLAG), chipBg = new Paint(Paint.ANTI_ALIAS_FLAG),
                chipTx = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), tag = new Paint(Paint.ANTI_ALIAS_FLAG);

        EyeView(Context c, float dp) {
            super(c);
            this.dp = dp;
            setLayerType(LAYER_TYPE_SOFTWARE, null);   // for the glow
            dim.setColor(0x8C000000);
            glow.setStyle(Paint.Style.STROKE);
            glow.setStrokeWidth(6 * dp);
            glow.setColor(0x996FD6EE);
            glow.setMaskFilter(new android.graphics.BlurMaskFilter(7 * dp, android.graphics.BlurMaskFilter.Blur.NORMAL));
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(2 * dp);
            line.setColor(CYAN);
            corner.setStyle(Paint.Style.STROKE);
            corner.setStrokeWidth(3.5f * dp);
            corner.setStrokeCap(Paint.Cap.SQUARE);
            corner.setColor(GOLD);
            chipBg.setColor(0xE60A1A1F);
            chipTx.setColor(CYAN);
            chipTx.setTextSize(12.5f * dp);
            chipTx.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            chipTx.setLetterSpacing(0.08f);
            dot.setColor(GOLD);
            tag.setColor(GREEN);
            tag.setTextSize(10.5f * dp);
            tag.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            tag.setLetterSpacing(0.14f);
        }

        void show(Bitmap f, JSONArray marks) {
            frame = f;
            boxes.clear(); points.clear(); boxLabels.clear(); pointLabels.clear();
            for (int k = 0; k < marks.length(); k++) {
                JSONObject m = marks.optJSONObject(k);
                if (m == null) continue;
                JSONArray b = m.optJSONArray("box"), p = m.optJSONArray("point");
                if (b != null && b.length() == 4) {
                    float x0 = b.optInt(0), y0 = b.optInt(1), x1 = b.optInt(2), y1 = b.optInt(3);
                    boxes.add(new float[]{Math.min(x0, x1) / 1000f, Math.min(y0, y1) / 1000f, Math.max(x0, x1) / 1000f, Math.max(y0, y1) / 1000f});
                    boxLabels.add(m.optString("label"));
                } else if (p != null && p.length() == 2) {
                    points.add(new float[]{p.optInt(0) / 1000f, p.optInt(1) / 1000f});
                    pointLabels.add(m.optString("label"));
                }
            }
            shownAt = System.currentTimeMillis();
            invalidate();
        }

        void clear() { frame = null; boxes.clear(); points.clear(); }

        @Override protected void onDraw(Canvas c) {
            if (frame == null) return;
            int w = getWidth(), h = getHeight();
            float t = Math.min(1f, (System.currentTimeMillis() - shownAt) / 450f);   // marks draw themselves in
            float ease = 1f - (1f - t) * (1f - t);
            c.drawBitmap(frame, null, new android.graphics.RectF(0, 0, w, h), img);
            // dim everything but the boxes (a spotlight on what she means)
            if (!boxes.isEmpty()) {
                Path hole = new Path();
                hole.setFillType(Path.FillType.EVEN_ODD);
                hole.addRect(0, 0, w, h, Path.Direction.CW);
                for (float[] b : boxes) hole.addRoundRect(new android.graphics.RectF(b[0] * w - 6 * dp, b[1] * h - 6 * dp, b[2] * w + 6 * dp, b[3] * h + 6 * dp), 10 * dp, 10 * dp, Path.Direction.CW);
                dim.setAlpha((int) (140 * ease));
                c.drawPath(hole, dim);
            }
            for (int k = 0; k < boxes.size(); k++) {
                float[] b = boxes.get(k);
                float cx = (b[0] + b[2]) / 2 * w, cy = (b[1] + b[3]) / 2 * h;
                float hw = (b[2] - b[0]) / 2 * w * (0.6f + 0.4f * ease) + 6 * dp, hh = (b[3] - b[1]) / 2 * h * (0.6f + 0.4f * ease) + 6 * dp;
                android.graphics.RectF r = new android.graphics.RectF(cx - hw, cy - hh, cx + hw, cy + hh);
                c.drawRoundRect(r, 10 * dp, 10 * dp, glow);
                c.drawRoundRect(r, 10 * dp, 10 * dp, line);
                float L = Math.min(18 * dp, Math.min(hw, hh) * 0.6f);   // gold corner brackets, like the panels
                c.drawLine(r.left, r.top + L, r.left, r.top, corner); c.drawLine(r.left, r.top, r.left + L, r.top, corner);
                c.drawLine(r.right - L, r.top, r.right, r.top, corner); c.drawLine(r.right, r.top, r.right, r.top + L, corner);
                c.drawLine(r.left, r.bottom - L, r.left, r.bottom, corner); c.drawLine(r.left, r.bottom, r.left + L, r.bottom, corner);
                c.drawLine(r.right - L, r.bottom, r.right, r.bottom, corner); c.drawLine(r.right, r.bottom - L, r.right, r.bottom, corner);
                label(c, boxLabels.get(k), r.left, r.top - 8 * dp, r.bottom + 8 * dp, w, h);
            }
            float pulse = (float) ((System.currentTimeMillis() - shownAt) % 1400) / 1400f;
            for (int k = 0; k < points.size(); k++) {
                float x = points.get(k)[0] * w, y = points.get(k)[1] * h;
                glow.setAlpha((int) (200 * (1 - pulse)));
                c.drawCircle(x, y, (10 + 26 * pulse) * dp * ease, glow);
                glow.setAlpha(153);
                c.drawCircle(x, y, 14 * dp * ease, line);
                c.drawCircle(x, y, 5 * dp * ease, dot);
                label(c, pointLabels.get(k), x - 14 * dp, y - 22 * dp, y + 22 * dp, w, h);
            }
            c.drawText("◆ PEPA EYE  ·  TAP FOR LIVE", 18 * dp, h - 14 * dp, tag);
            postInvalidateOnAnimation();   // the points keep pulsing
        }

        /** A small dark chip with her label, above the mark (or below it when there's no room). */
        void label(Canvas c, String s, float x, float above, float below, int w, int h) {
            if (s == null || s.isEmpty()) return;
            s = s.toUpperCase(Locale.ROOT);
            float tw = chipTx.measureText(s), ch = 22 * dp, pad = 8 * dp;
            float left = Math.max(6 * dp, Math.min(x, w - tw - 2 * pad - 6 * dp));
            float top = above - ch >= 6 * dp ? above - ch : Math.min(below, h - ch - 6 * dp);
            android.graphics.RectF r = new android.graphics.RectF(left, top, left + tw + 2 * pad, top + ch);
            c.drawRoundRect(r, 6 * dp, 6 * dp, chipBg);
            c.drawRoundRect(r, 6 * dp, 6 * dp, line);
            c.drawText(s, left + pad, top + ch / 2 + chipTx.getTextSize() * 0.36f, chipTx);
        }
    }

    static class MaxScroll extends ScrollView {
        int max;
        MaxScroll(Context c, int max) { super(c); this.max = max; }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST)); }
    }

    /** The interface frame from the show: cut corners, a double edge, cyan and gold corner marks, faint scan lines. */
    static class LyokoFrame extends Drawable {
        final float dp;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint();
        LyokoFrame(float dp) {
            this.dp = dp;
            edge.setStyle(Paint.Style.STROKE);
        }
        Path shape(Rect b, float in) {
            float c = 20 * dp, l = b.left + in, t = b.top + in, r = b.right - in, btm = b.bottom + 40 * dp;
            Path p = new Path();
            p.moveTo(l, t + c); p.lineTo(l + c, t); p.lineTo(r - c, t); p.lineTo(r, t + c); p.lineTo(r, btm); p.lineTo(l, btm); p.close();
            return p;
        }
        @Override public void draw(Canvas cv) {
            Rect b = getBounds();
            fill.setShader(new LinearGradient(0, b.top, 0, b.bottom, 0xF6112B32, 0xFA081316, Shader.TileMode.CLAMP));
            Path outer = shape(b, 1 * dp);
            cv.drawPath(outer, fill);
            cv.save();
            cv.clipPath(outer);
            line.setColor(0x07FFFFFF);
            for (float y = b.top; y < b.bottom; y += 3 * dp) cv.drawRect(b.left, y, b.right, y + dp * 0.6f, line);
            cv.restore();
            edge.setStrokeWidth(1.5f * dp);
            edge.setColor(0xFF2B5D6B);
            cv.drawPath(outer, edge);
            edge.setStrokeWidth(1f * dp);
            edge.setColor(0x556FD6EE);
            cv.drawPath(shape(b, 5 * dp), edge);
            // corner marks: cyan on the left cut, gold on the right
            float c = 20 * dp, m = 1 * dp;
            edge.setStrokeWidth(3 * dp);
            edge.setColor(CYAN);
            cv.drawLine(b.left + m, b.top + c + 26 * dp, b.left + m, b.top + c, edge);
            cv.drawLine(b.left + m, b.top + c, b.left + c, b.top + m, edge);
            edge.setColor(GOLD);
            cv.drawLine(b.right - c, b.top + m, b.right - m, b.top + c, edge);
            cv.drawLine(b.right - m, b.top + c, b.right - m, b.top + c + 26 * dp, edge);
            // a short rail on the top edge, like the panels in the app
            edge.setStrokeWidth(2 * dp);
            edge.setColor(0x996FD6EE);
            cv.drawLine(b.centerX() - 40 * dp, b.top + m, b.centerX() + 40 * dp, b.top + m, edge);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** The orb: Lyoko tower rings around a core that moves with the voice. */
    static class Orb extends View {
        volatile float level = 0;
        St mode = St.LISTEN;
        float shown = 0, t = 0;
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), core = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path hex = new Path();

        Orb(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
        }

        int color() {
            return mode == St.WAIT || mode == St.SEND ? GOLD : mode == St.SPEAK ? GREEN : mode == St.ERROR ? RED : CYAN;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, R = Math.min(w, h) / 2f - 4;
            float dp = getResources().getDisplayMetrics().density;
            t += 0.016f;
            shown += (level - shown) * 0.25f;
            int a = color() & 0x00FFFFFF;
            boolean busy = mode == St.WAIT || mode == St.SEND;
            boolean idle = mode == St.IDLE;

            ring.setStrokeWidth(2.2f * dp);
            ring.setColor(a | (idle ? 0x66000000 : 0xCC000000));
            float spin = t * (busy ? 160 : idle ? 8 : 24);
            for (int k = 0; k < 6; k++) c.drawArc(cx - R, cy - R, cx + R, cy + R, spin + k * 60 + 6, 46, false, ring);
            float r2 = R * 0.82f;
            ring.setStrokeWidth(1.2f * dp);
            ring.setColor(a | 0x77000000);
            for (int k = 0; k < 3; k++) c.drawArc(cx - r2, cy - r2, cx + r2, cy + r2, -spin * 1.4f + k * 120, 80, false, ring);

            float r3 = R * (0.62f + shown * 0.08f);
            hex.reset();
            for (int k = 0; k < 6; k++) {
                double ang = Math.toRadians(k * 60 - 90 + t * 10);
                float x = cx + (float) (r3 * Math.cos(ang)), y = cy + (float) (r3 * Math.sin(ang));
                if (k == 0) hex.moveTo(x, y); else hex.lineTo(x, y);
            }
            hex.close();
            ring.setStrokeWidth(1.6f * dp);
            ring.setColor(a | 0xAA000000);
            c.drawPath(hex, ring);

            if (mode == St.SPEAK) {
                for (int k = 0; k < 3; k++) {
                    float ph = (t * 0.9f + k / 3f) % 1f;
                    ring.setColor(a | ((int) ((1 - ph) * 150) << 24));
                    c.drawCircle(cx, cy, R * (0.35f + ph * 0.6f), ring);
                }
            }

            float breathe = (float) (Math.sin(t * 2.2) * 0.04);
            float rc = R * (0.30f + breathe + shown * 0.22f);
            core.setShader(new RadialGradient(cx, cy, rc * 1.9f, new int[]{0xFFFFFFFF, a | 0xEE000000, a},
                    new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP));
            core.setAlpha(idle ? 140 : 255);
            c.drawCircle(cx, cy, rc * 1.9f, core);
            core.setShader(new LinearGradient(cx, cy - rc, cx, cy + rc, Color.WHITE, a | 0xFF000000, Shader.TileMode.CLAMP));
            core.setAlpha(110);
            c.drawCircle(cx, cy, rc * 0.55f, core);
            core.setAlpha(255);
            postInvalidateOnAnimation();
        }
    }
}
