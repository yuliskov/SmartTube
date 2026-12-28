package com.liskovsoft.smartyoutubetv2.common.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Handler;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.reactivex.Observable;
import io.reactivex.disposables.Disposable;

/**
 * XZ10DNFN, HSF08C05: the ready formats of an open that starts the player screen waited at the end of the main thread's queue, behind
 * the screen's first frames. A task of this scheduler is the queue's next message.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class MainFrontHandlerSchedulerTest {
    private final List<String> mRan = new ArrayList<>();
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    @Test
    public void aTaskRunsAheadOfTheMessagesQueuedBeforeIt() {
        mHandler.post(() -> mRan.add("queued before"));

        Observable.just("formats").observeOn(MainFrontHandlerScheduler.instance()).subscribe(mRan::add);

        // Once the message going on returns: not inside the subscribe
        assertEquals(Collections.emptyList(), mRan);

        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(Arrays.asList("formats", "queued before"), mRan);
    }

    @Test
    public void anErrorIsBroughtAheadToo() {
        mHandler.post(() -> mRan.add("queued before"));

        Observable.<String>error(new IllegalStateException("no formats")).observeOn(MainFrontHandlerScheduler.instance())
                .subscribe(mRan::add, error -> mRan.add(error.getMessage()));

        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(Arrays.asList("no formats", "queued before"), mRan);
    }

    @Test
    public void aDisposedTaskDoesntRun() {
        Disposable action = Observable.just("formats").observeOn(MainFrontHandlerScheduler.instance()).subscribe(mRan::add);

        action.dispose();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(Collections.emptyList(), mRan);
    }

    @Test
    public void aTaskScheduledDirectlyRunsNextAndCanBeDisposed() {
        mHandler.post(() -> mRan.add("queued before"));
        MainFrontHandlerScheduler.instance().scheduleDirect(() -> mRan.add("direct"));
        Disposable dropped = MainFrontHandlerScheduler.instance().scheduleDirect(() -> mRan.add("dropped"));

        dropped.dispose();
        assertTrue(dropped.isDisposed());
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(Arrays.asList("direct", "queued before"), mRan);
    }

    /**
     * Only a task due now goes to the front: a delayed one is queued for its time, as on the main thread's own scheduler
     */
    @Test
    public void aDelayedTaskWaitsForItsTime() {
        MainFrontHandlerScheduler.instance().scheduleDirect(() -> mRan.add("delayed"), 50, TimeUnit.MILLISECONDS);
        mHandler.post(() -> mRan.add("queued after"));

        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Collections.singletonList("queued after"), mRan);

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
        assertEquals(Arrays.asList("queued after", "delayed"), mRan);
    }
}
