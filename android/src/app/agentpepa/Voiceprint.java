package app.agentpepa;

import android.content.Context;
import android.util.Log;

import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The owner's voiceprint: so only HIS voice can cut her off.
 * A speaker model (3D-Speaker CAM++, run by sherpa-onnx, Apache-2.0, github.com/k2-fsa/sherpa-onnx) turns a second or two of
 * speech into a "voice fingerprint"; he records his once ("learn my voice"), and every cut-in is compared with it.
 * Stays on the phone (app's private files). Nothing is sent anywhere.
 */
final class Voiceprint {
    static final String TAG = "PepaBarge";
    static final int RATE = 16000;
    /** Cosine similarity needed to count as him (CAM++: same person ~0.5-0.8, someone else usually < 0.3). */
    static final float THRESHOLD = 0.42f;

    private static Voiceprint one;
    private static boolean failed = false;

    private SpeakerEmbeddingExtractor ex;
    private float[] mine;   // his averaged, unit-length voiceprint (null: not learned yet)
    private final File file;

    private Voiceprint(Context c) {
        file = new File(c.getFilesDir(), "voiceprint.bin");
        ex = new SpeakerEmbeddingExtractor(c.getAssets(), new SpeakerEmbeddingExtractorConfig("speaker.onnx", 2, false, "cpu"));
        load();
        Log.i(TAG, "voiceprint model dim=" + ex.dim() + " learned=" + (mine != null));
    }

    /** The model (loads once, ~0.5 s). Null if it can't load: then anyone's voice cuts her off, as before. */
    static synchronized Voiceprint get(Context c) {
        if (one == null && !failed) {
            try { one = new Voiceprint(c.getApplicationContext()); }
            catch (Throwable t) { failed = true; Log.w(TAG, "voiceprint unavailable: " + t); }
        }
        return one;
    }

    /** The model if it is already loaded (never waits). */
    static synchronized Voiceprint ready() { return one; }

    /** Load it in the background (it takes ~3 s the first time). */
    static void preload(Context c) {
        Context a = c.getApplicationContext();
        new Thread(() -> get(a), "voiceprint-load").start();
    }

    /** Whether he has recorded his voice (cheap: no model needed). */
    static boolean learned(Context c) { return new File(c.getFilesDir(), "voiceprint.bin").exists(); }

    synchronized boolean hasMine() { return mine != null; }

    /** A voice fingerprint for some speech (16 kHz, int16-range floats). Null if too short. */
    synchronized float[] embed(float[] pcm, int from, int to) {
        if (to - from < RATE / 2) return null;
        float[] x = new float[to - from];
        for (int i = 0; i < x.length; i++) x[i] = pcm[from + i] / 32768f;
        OnlineStream s = ex.createStream();
        try {
            s.acceptWaveform(x, RATE);
            s.inputFinished();
            if (!ex.isReady(s)) return null;
            return unit(ex.compute(s));
        } finally {
            s.release();
        }
    }

    /** How much this speech sounds like him: -1..1 (or NaN if not learned / too short). */
    float score(float[] pcm, int from, int to) {
        float[] m;
        synchronized (this) { m = mine; }
        if (m == null) return Float.NaN;
        float[] e = embed(pcm, from, to);
        if (e == null) return Float.NaN;
        return dot(m, e);
    }

    /**
     * Learn his voice from ~10-15 s of his speech: fingerprints of 3 s pieces, averaged. Returns how consistent the pieces
     * were (mean similarity to the average; > 0.6 is a good recording), or NaN if there wasn't enough speech.
     */
    synchronized float learn(float[] pcm, int n) {
        List<float[]> parts = new ArrayList<>();
        int win = RATE * 3, hop = RATE * 3 / 2;
        for (int a = 0; a + win <= n; a += hop) { float[] e = embed(pcm, a, a + win); if (e != null) parts.add(e); }
        if (parts.size() < 3) return Float.NaN;
        float[] avg = new float[parts.get(0).length];
        for (float[] e : parts) for (int i = 0; i < avg.length; i++) avg[i] += e[i];
        avg = unit(avg);
        float cons = 0;
        for (float[] e : parts) cons += dot(avg, e);
        cons /= parts.size();
        mine = avg;
        save();
        Log.i(TAG, "voiceprint learned from " + parts.size() + " pieces, consistency " + String.format(Locale.US, "%.2f", cons));
        return cons;
    }

    /** Forget his voice (works whether or not the model is loaded). */
    static void forgetFile(Context c) {
        Voiceprint v;
        synchronized (Voiceprint.class) { v = one; }
        if (v != null) v.forget();
        else //noinspection ResultOfMethodCallIgnored
            new File(c.getFilesDir(), "voiceprint.bin").delete();
    }

    synchronized void forget() {
        mine = null;
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        Log.i(TAG, "voiceprint forgotten");
    }

    private void save() {
        try (DataOutputStream o = new DataOutputStream(new FileOutputStream(file))) {
            o.writeInt(mine.length);
            for (float v : mine) o.writeFloat(v);
        } catch (Exception e) { Log.w(TAG, "voiceprint save: " + e); }
    }

    private void load() {
        if (!file.exists()) return;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            int d = in.readInt();
            if (d != ex.dim()) { Log.w(TAG, "voiceprint from another model: ignored"); return; }
            float[] m = new float[d];
            for (int i = 0; i < d; i++) m[i] = in.readFloat();
            mine = m;
        } catch (Exception e) { Log.w(TAG, "voiceprint load: " + e); }
    }

    static float[] unit(float[] v) {
        double s = 0;
        for (float x : v) s += x * x;
        float k = s > 0 ? (float) (1 / Math.sqrt(s)) : 0;
        float[] o = new float[v.length];
        for (int i = 0; i < v.length; i++) o[i] = v[i] * k;
        return o;
    }

    static float dot(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) s += a[i] * b[i];
        return s;
    }
}
