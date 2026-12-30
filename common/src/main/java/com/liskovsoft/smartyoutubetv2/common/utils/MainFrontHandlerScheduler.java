package com.liskovsoft.smartyoutubetv2.common.utils;

import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import androidx.annotation.NonNull;

import java.util.concurrent.TimeUnit;

import io.reactivex.Scheduler;
import io.reactivex.disposables.Disposable;
import io.reactivex.disposables.Disposables;
import io.reactivex.plugins.RxJavaPlugins;

/**
 * The main thread, at the front of its queue: a task runs as the next message, once the one going on returns, ahead of the messages
 * queued before it and of a frame the queue waits for (a traversal's barrier holds the other messages back, not one at the front).
 * AndroidSchedulers#mainThread puts a task at the queue's end: the ready formats of an open that starts the player screen waited there
 * behind the screen's first frames, 8-13 messages and 120-250 ms after the player's engine was up (XZ10DNFN, HSF08C05; see
 * VideoLoaderController#takeFormatInfoObserve).
 * <p>
 * For the one delivery the user waits on, never a stream of them: tasks at the front run the last one first, and a queue fed from its
 * front starves the rest. A delayed task is queued as any other.
 * <p>
 * Named as Rx's own (HandlerScheduler$ScheduledRunnable): a hold of the main thread by its task is told with the subscriber's class (see
 * MainThreadHolds#onLine, MainThreadRxTasks).
 */
public final class MainFrontHandlerScheduler extends Scheduler {
    private static final MainFrontHandlerScheduler INSTANCE = new MainFrontHandlerScheduler(new Handler(Looper.getMainLooper()));
    private final Handler mHandler;

    private MainFrontHandlerScheduler(Handler handler) {
        mHandler = handler;
    }

    public static Scheduler instance() {
        return INSTANCE;
    }

    @NonNull
    @Override
    public Disposable scheduleDirect(@NonNull Runnable run, long delay, @NonNull TimeUnit unit) {
        ScheduledRunnable scheduled = new ScheduledRunnable(mHandler, RxJavaPlugins.onSchedule(run));
        send(mHandler, Message.obtain(mHandler, scheduled), unit.toMillis(delay));

        return scheduled;
    }

    @NonNull
    @Override
    public Worker createWorker() {
        return new HandlerWorker(mHandler);
    }

    private static void send(Handler handler, Message message, long delayMs) {
        if (delayMs > 0) {
            handler.sendMessageDelayed(message, delayMs);
        } else {
            handler.sendMessageAtFrontOfQueue(message);
        }
    }

    private static final class HandlerWorker extends Worker {
        private final Handler mHandler;
        private volatile boolean mIsDisposed;

        HandlerWorker(Handler handler) {
            mHandler = handler;
        }

        @NonNull
        @Override
        public Disposable schedule(@NonNull Runnable run, long delay, @NonNull TimeUnit unit) {
            if (mIsDisposed) {
                return Disposables.disposed();
            }

            ScheduledRunnable scheduled = new ScheduledRunnable(mHandler, RxJavaPlugins.onSchedule(run));
            Message message = Message.obtain(mHandler, scheduled);
            message.obj = this; // the worker's tasks are removed by it (see #dispose)
            send(mHandler, message, unit.toMillis(delay));

            // Disposed meanwhile, on another thread
            if (mIsDisposed) {
                mHandler.removeCallbacks(scheduled);
                return Disposables.disposed();
            }

            return scheduled;
        }

        @Override
        public void dispose() {
            mIsDisposed = true;
            mHandler.removeCallbacksAndMessages(this);
        }

        @Override
        public boolean isDisposed() {
            return mIsDisposed;
        }
    }

    private static final class ScheduledRunnable implements Runnable, Disposable {
        private final Handler mHandler;
        private final Runnable mDelegate;
        private volatile boolean mIsDisposed;

        ScheduledRunnable(Handler handler, Runnable delegate) {
            mHandler = handler;
            mDelegate = delegate;
        }

        @Override
        public void run() {
            try {
                mDelegate.run();
            } catch (Throwable t) {
                RxJavaPlugins.onError(t);
            }
        }

        @Override
        public void dispose() {
            mHandler.removeCallbacks(this);
            mIsDisposed = true;
        }

        @Override
        public boolean isDisposed() {
            return mIsDisposed;
        }
    }
}
