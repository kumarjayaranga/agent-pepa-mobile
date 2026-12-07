package com.k2fsa.sherpa.onnx;

/** Read by name from native code (sherpa-onnx v2.0.3 jni/speaker-embedding-extractor.cc): keep the field names. */
public class SpeakerEmbeddingExtractorConfig {
    public String model;
    public int numThreads;
    public boolean debug;
    public String provider;

    public SpeakerEmbeddingExtractorConfig(String model, int numThreads, boolean debug, String provider) {
        this.model = model; this.numThreads = numThreads; this.debug = debug; this.provider = provider;
    }
}
