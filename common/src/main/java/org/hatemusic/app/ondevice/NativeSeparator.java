package org.hatemusic.app.ondevice;

/**
 * Spleeter 2-stem vocals through sherpa-onnx (C API, see common/src/main/cpp/hm_sep.c).
 * The package name is fixed by the JNI symbol names in hm_sep.c.
 */
public final class NativeSeparator implements AutoCloseable {
    private static Throwable sLoadError;

    static {
        try {
            System.loadLibrary("hmsep");
        } catch (Throwable e) {
            sLoadError = e; // x86 builds, or a missing native lib
        }
    }

    private long mHandle;

    public static boolean isAvailable() {
        return sLoadError == null;
    }

    public NativeSeparator(String vocals, String accompaniment, int threads) {
        if (sLoadError != null) {
            throw new IllegalStateException("Voice-only native library is missing", sLoadError);
        }
        mHandle = nCreate(vocals, accompaniment, threads);
        if (mHandle == 0) {
            throw new IllegalStateException("Could not load the AI model");
        }
    }

    /** Planar stereo in; returns planar vocals [L..., R...]. Output may be a few samples short. */
    public synchronized float[] vocals(float[] left, float[] right, int sampleRate) {
        if (mHandle == 0) {
            throw new IllegalStateException("closed");
        }
        float[] out = nVocals(mHandle, left, right, sampleRate);
        if (out == null) {
            throw new IllegalStateException("separation failed");
        }
        return out;
    }

    @Override
    public synchronized void close() {
        if (mHandle != 0) {
            nDestroy(mHandle);
            mHandle = 0;
        }
    }

    private static native long nCreate(String vocals, String accompaniment, int threads);
    private static native void nDestroy(long h);
    private static native float[] nVocals(long h, float[] l, float[] r, int sampleRate);
}
