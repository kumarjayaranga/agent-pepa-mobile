package com.k2fsa.sherpa.onnx;

import android.content.res.AssetManager;

/** Java twin of sherpa-onnx's Kotlin SpeakerEmbeddingExtractor (Apache-2.0, github.com/k2-fsa/sherpa-onnx): same native methods. */
public class SpeakerEmbeddingExtractor {
    private long ptr;

    static { System.loadLibrary("sherpa-onnx-jni"); }

    public SpeakerEmbeddingExtractor(AssetManager assets, SpeakerEmbeddingExtractorConfig config) {
        ptr = assets != null ? newFromAsset(assets, config) : newFromFile(config);
        if (ptr == 0) throw new IllegalStateException("Invalid SpeakerEmbeddingExtractorConfig");
    }

    public OnlineStream createStream() { return new OnlineStream(createStream(ptr)); }
    public boolean isReady(OnlineStream s) { return isReady(ptr, s.ptr); }
    public float[] compute(OnlineStream s) { return compute(ptr, s.ptr); }
    public int dim() { return dim(ptr); }

    public void release() {
        if (ptr != 0) { delete(ptr); ptr = 0; }
    }

    private native long newFromAsset(AssetManager assetManager, SpeakerEmbeddingExtractorConfig config);
    private native long newFromFile(SpeakerEmbeddingExtractorConfig config);
    private native void delete(long ptr);
    private native long createStream(long ptr);
    private native boolean isReady(long ptr, long streamPtr);
    private native float[] compute(long ptr, long streamPtr);
    private native int dim(long ptr);
}
