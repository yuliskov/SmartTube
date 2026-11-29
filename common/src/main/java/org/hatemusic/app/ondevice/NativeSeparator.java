package org.hatemusic.app.ondevice;

/**
 * Spleeter 2-stem vocals from the vocals model alone, on ONNX Runtime (see common/src/main/cpp/hm_vocals.c).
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

    /** Throws IllegalStateException if the model can't be loaded. */
    public NativeSeparator(String vocals, int threads) {
        if (sLoadError != null) {
            throw new IllegalStateException("Voice-only native library is missing", sLoadError);
        }
        mHandle = nCreate(vocals, threads);
    }

    /** Planar 44.1 kHz stereo in; returns planar vocals [L..., R...]. Output may be a few samples short. */
    public synchronized float[] vocals(float[] left, float[] right) {
        if (mHandle == 0) {
            throw new IllegalStateException("closed");
        }
        return nVocals(mHandle, left, right);
    }

    @Override
    public synchronized void close() {
        if (mHandle != 0) {
            nDestroy(mHandle);
            mHandle = 0;
        }
    }

    private static native long nCreate(String vocals, int threads);
    private static native void nDestroy(long h);
    private static native float[] nVocals(long h, float[] l, float[] r);
}
