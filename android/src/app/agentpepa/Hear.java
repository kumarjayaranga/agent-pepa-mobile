package app.agentpepa;

import android.content.Context;
import android.util.Log;

import com.konovalov.vad.silero.VadSilero;
import com.konovalov.vad.silero.config.FrameSize;
import com.konovalov.vad.silero.config.Mode;
import com.konovalov.vad.silero.config.SampleRate;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Hearing the owner while she talks.
 *  1. WebRTC's AEC3 echo canceller (the one in Chrome and Meet; BSD-3, via github.com/Enaium/webrtc-aec3-kmp) takes her own
 *     voice out of the mic: the panel plays her voice itself, so it hands AEC3 exactly what is coming out of the speaker.
 *  2. Silero's speech detector (MIT, via github.com/gkonovalov/android-vad) then tells a person talking from a cough,
 *     a clap or a door.
 * Both are optional: if either can't load, the panel falls back to its loudness check.
 * Used by one thread at a time (the panel's barge-in listener).
 * AEC3's Java side is built for Java 21, newer than this app's compiler, so it is called by name (d8 packs it fine).
 */
final class Hear implements AutoCloseable {
    static final String TAG = "PepaBarge";
    static final int RATE = 16000, F = 160;   // 10 ms pieces at 16 kHz
    static final int VF = 512;                // Silero looks at 32 ms at a time

    private static final String P = "cn.enaium.webrtc.aec3.";
    private Object cfg, env, fac, aec, ren, cap;
    private Method mWrite, mRead, mRender, mAnaCap, mProcCap, mMetrics;
    private VadSilero vad;
    private Mode vadMode = Mode.NORMAL;
    private boolean closed = false;

    private final float[] micF = new float[F];
    private final short[] vbuf = new short[VF];
    private int vn = 0;
    int speechRun = 0;        // 32 ms pieces in a row that Silero called speech
    boolean speech = false;   // the last piece
    private float cleanSum = 0;
    private int cleanN = 0;

    boolean hasAec() { return aec != null; }
    boolean hasVad() { return vad != null; }

    static Hear make(Context c) {
        Hear h = new Hear();
        try {
            Class<?> k = Class.forName(P + "Aec3_jvmKt");
            Class<?> cCfg = Class.forName(P + "Aec3Config"), cEnv = Class.forName(P + "Aec3Environment"), cFac = Class.forName(P + "Aec3Factory");
            Class<?> cEc = Class.forName(P + "Aec3EchoControl"), cBuf = Class.forName(P + "Aec3AudioBuffer");
            h.cfg = k.getMethod("createAec3Config").invoke(null);
            h.env = k.getMethod("createAec3Environment").invoke(null);
            h.fac = k.getMethod("createAec3FactoryWithConfig", cCfg).invoke(null, h.cfg);
            h.aec = k.getMethod("createAec3EchoControl", cFac, cEnv, int.class, int.class, int.class).invoke(null, h.fac, h.env, RATE, 1, 1);
            Method mb = k.getMethod("createAec3AudioBuffer", int.class, int.class);
            h.ren = mb.invoke(null, RATE, 1);
            h.cap = mb.invoke(null, RATE, 1);
            h.mWrite = cBuf.getMethod("writeChannel", int.class, float[].class);
            h.mRead = cBuf.getMethod("readChannel", int.class);
            h.mRender = cEc.getMethod("analyzeRender", cBuf);
            h.mAnaCap = cEc.getMethod("analyzeCapture", cBuf);
            h.mProcCap = cEc.getMethod("processCapture", cBuf, boolean.class);
            h.mMetrics = cEc.getMethod("getMetrics");
            int spc = (Integer) cBuf.getMethod("getSamplesPerChannel").invoke(h.ren);
            if (spc != F) throw new IllegalStateException("aec3 frame " + spc);
        } catch (Throwable t) {
            Log.w(TAG, "aec3 unavailable: " + t);
            h.closeAec();
        }
        try {
            h.vad = new VadSilero(c, SampleRate.SAMPLE_RATE_16K, FrameSize.FRAME_SIZE_512, Mode.NORMAL, 0, 0);
        } catch (Throwable t) {
            Log.w(TAG, "silero unavailable: " + t);
            h.vad = null;
        }
        Log.i(TAG, "hear: aec3=" + h.hasAec() + " silero=" + h.hasVad());
        return h;
    }

    /** Stricter about what counts as speech while her voice is playing (what's left of her echo is speech too). */
    void strict(boolean on) {
        Mode m = on ? Mode.AGGRESSIVE : Mode.NORMAL;
        if (vad != null && m != vadMode) { try { vad.setMode(m); vadMode = m; } catch (Throwable ignored) { } }
    }

    /**
     * One 10 ms piece: what she is playing right now (zeros when she's silent) and what the mic heard (mic[off..off+160)).
     * Returns the mic with her voice taken out (int16-range floats).
     */
    synchronized float[] frame(float[] render, short[] mic, int off) {
        for (int i = 0; i < F; i++) micF[i] = mic[off + i];
        float[] out = micF;
        if (aec != null && !closed) {
            try {
                mWrite.invoke(ren, 0, render);
                mRender.invoke(aec, ren);
                mWrite.invoke(cap, 0, micF);
                mAnaCap.invoke(aec, cap);
                mProcCap.invoke(aec, cap, false);
                out = (float[]) mRead.invoke(cap, 0);
            } catch (Throwable t) {
                Log.w(TAG, "aec3 failed: " + t);
                closeAec();
                out = micF;
            }
        }
        for (int i = 0; i < F; i++) {
            float v = out[i];
            cleanSum += Math.abs(v);
            cleanN++;
            vbuf[vn++] = (short) Math.max(-32768, Math.min(32767, v));
            if (vn == VF) {
                vn = 0;
                if (vad != null && !closed) {
                    try { speech = vad.isSpeech(vbuf); } catch (Throwable t) { Log.w(TAG, "silero failed: " + t); vad = null; speech = true; }
                } else speech = true;   // no detector: loudness decides alone
                speechRun = speech ? speechRun + 1 : 0;
            }
        }
        return out;
    }

    /** Mean level of what was left (after taking her out) since the last call. */
    float takeClean() {
        float v = cleanN == 0 ? 0 : cleanSum / cleanN;
        cleanSum = 0;
        cleanN = 0;
        return v;
    }

    String metrics() {
        if (aec == null) return "aec=off";
        try {
            Object m = mMetrics.invoke(aec);
            double erle = (Double) m.getClass().getMethod("getEchoReturnLossEnhancement").invoke(m);
            int delay = (Integer) m.getClass().getMethod("getDelayMs").invoke(m);
            return String.format(Locale.US, "erle=%.0f delay=%d", erle, delay);
        } catch (Throwable t) { return "aec=?"; }
    }

    private void closeAec() {
        for (Object a : new Object[]{cap, ren, aec, fac, env, cfg}) {
            if (a instanceof AutoCloseable) try { ((AutoCloseable) a).close(); } catch (Throwable ignored) { }
        }
        aec = null; ren = null; cap = null; fac = null; env = null; cfg = null;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        closeAec();
        if (vad != null) try { vad.close(); } catch (Throwable ignored) { }
        vad = null;
    }
}
