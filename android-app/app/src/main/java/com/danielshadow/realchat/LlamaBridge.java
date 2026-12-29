package com.danielshadow.realchat;

public class LlamaBridge {
    static { System.loadLibrary("llama_jni"); }
    public interface TokenCallback { void onToken(byte[] utf8); }
    public static native boolean loadModel(String path, int nCtx, int threads);
    public static native void freeModel();
    public static native void cancel();
    public static native boolean isLoaded();
    public static native int generate(String prompt, int maxTokens, float temp, TokenCallback cb);
}
