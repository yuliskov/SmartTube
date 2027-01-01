package com.liskovsoft.smartyoutubetv2.common.exoplayer.other;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.upstream.Loader;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import okhttp3.Call;
import okhttp3.Request;

/**
 * The player's OkHttp calls, each canceled with its load (see Loader#setCancelListener). A seek cancels the loads going on, but
 * OkHttp's socket read doesn't end on the loader thread's interrupt, as Cronet's wait does: a request the server held (a live
 * stream's next segment) kept the seek waiting until it was answered or timed out. On 2026-11-15, the first rewind at a live stream's
 * head played again 1.6-5 s after the key over OkHttp, the default engine on SHIELD, and 0.3-0.6 s over Cronet.
 */
public final class CancelableCalls implements Call.Factory {
    /**
     * The newest MAX_CALLS calls of each loader's thread, the newest first, kept until the thread is gone. As many as a request's tries:
     * one sent again goes on beside its first try, each on a thread of its own for the load (see SabrInitRetryDataSource,
     * HedgedDataSource), and the one that answers first is the one the load reads, which may be the oldest. With the newest alone, a seek
     * while the first try's answer was read canceled the try sent again, and the load's read stayed blocked on its socket. Canceling the
     * ones before too is harmless when they're an earlier request's: they're over.
     */
    private static final Map<Thread, Call[]> sCalls = Collections.synchronizedMap(new WeakHashMap<>());
    /**
     * The tries of one request at most (see SabrInitRetryDataSource#MAX_TRIES)
     */
    private static final int MAX_CALLS = 5;
    private final Call.Factory mDelegate;

    public CancelableCalls(Call.Factory delegate) {
        mDelegate = delegate;
    }

    /**
     * Before any player's calls: the loads canceled from then on abort their call
     */
    public static void install() {
        Loader.setCancelListener(CancelableCalls::onLoadCanceled);
    }

    @NonNull
    @Override
    public Call newCall(@NonNull Request request) {
        Call call = mDelegate.newCall(request);

        // A load's: made on its loader's thread, or on one of its own for it (see HedgedDataSource), found by the loader's thread.
        // Not a prefetch's (see SabrLivePrefetcher), which no load waits for.
        if (Loader.getCurrentLoadable() != null) {
            Thread loadThread = Loader.getCurrentLoadThread();
            Thread key = loadThread != null ? loadThread : Thread.currentThread();

            // A load's tries are made on threads of their own: one after the other all the same
            synchronized (sCalls) {
                Call[] before = sCalls.get(key);
                Call[] calls = new Call[MAX_CALLS];
                calls[0] = call;

                if (before != null) {
                    System.arraycopy(before, 0, calls, 1, MAX_CALLS - 1);
                }

                sCalls.put(key, calls);
            }
        }

        return call;
    }

    /**
     * The canceled load's calls, if it made any (see #sCalls): cancel() ends a read blocked on its socket at once. A call that's over
     * already isn't affected. One the load makes after the cancel isn't canceled: it runs its course, as every call did before.
     */
    @VisibleForTesting
    static void onLoadCanceled(Thread loadThread) {
        Call[] calls = sCalls.remove(loadThread);

        if (calls == null) {
            return;
        }

        for (Call call : calls) {
            if (call != null) {
                call.cancel();
            }
        }
    }

    /**
     * The thread's newest call, null for none
     */
    @Nullable
    @VisibleForTesting
    static Call getCall(Thread thread) {
        Call[] calls = sCalls.get(thread);

        return calls != null ? calls[0] : null;
    }
}
