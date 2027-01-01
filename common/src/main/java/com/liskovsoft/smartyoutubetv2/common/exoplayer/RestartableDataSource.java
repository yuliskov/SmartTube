package com.liskovsoft.smartyoutubetv2.common.exoplayer;

import android.net.Uri;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.source.sabr.GoogleVideoHosts;
import com.google.android.exoplayer2.source.sabr.SabrNextHost;
import com.google.android.exoplayer2.source.sabr.SabrSessionRenewal;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.HttpDataSourceException;
import com.google.android.exoplayer2.upstream.Loader;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A track's request that hangs is ended from outside, alone, and its load asks again, of another server (see #restart): what the other
 * track loaded stays. HY7WB9M2 #1, #14, #17, #21, #25: one track had 5-10 s loaded and the other's request hung, and the reload threw both
 * away and asked for four more on a network that answered one in three; 429JEW5D #2: a reload for a hung audio init threw away 1.7 MB of
 * video, and took 13.4 s more. The outermost of the media's sources: its request ends as one that timed out, so its load is asked again
 * as after a timeout (see DefaultSabrChunkSource#onChunkLoadError, GoogleVideoFallback).
 */
public final class RestartableDataSource implements DataSource, SabrNextHost.Receiver, SabrSessionRenewal.Receiver {
    private static final String TAG = RestartableDataSource.class.getSimpleName();
    /**
     * The ones with a load's request open, or opening
     */
    private static final Set<RestartableDataSource> sLoading = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final DataSource mUpstream;
    /**
     * Of the request open or opening: the loader's thread of its load, null for none. Under the source's lock, as the rest.
     */
    @Nullable
    private Thread mLoadThread;
    @Nullable
    private String mLoad;
    @Nullable
    private DataSpec mDataSpec;
    private boolean mIsRestarted;

    private RestartableDataSource(DataSource upstream) {
        mUpstream = upstream;
    }

    static Factory wrap(Factory factory) {
        return () -> new RestartableDataSource(factory.createDataSource());
    }

    /**
     * The track's requests loading now end, and their loads ask again. On any thread.
     *
     * @return whether there was one: none for a track read from what was asked for ahead (see SabrVodPrefetcher)
     */
    public static boolean restart(boolean isVideo) {
        boolean isRestarted = false;

        for (RestartableDataSource source : sLoading) {
            isRestarted |= source.restartOwn(isVideo);
        }

        return isRestarted;
    }

    private synchronized boolean restartOwn(boolean isVideo) {
        Thread loadThread = mLoadThread;

        if (loadThread == null || mIsRestarted || mLoad == null || !mLoad.startsWith(isVideo ? "video " : "audio ")) {
            return false;
        }

        String url = mDataSpec != null ? mDataSpec.uri.toString() : null;
        Log.w(TAG, "The %s hangs on %s: asked again", mLoad, GoogleVideoHosts.getHost(url));

        // A SABR load's own failure moves its stream (see DefaultSabrChunkSource#onChunkLoadError). Of the formats' URLs, the next request
        // goes to the other host, unless that one failed too.
        if (mDataSpec != null && mDataSpec.httpMethod == DataSpec.HTTP_METHOD_GET) {
            String fallbackUrl = GoogleVideoHosts.toFallbackUrl(url);
            GoogleVideoHosts.markHostUnanswered(url);

            if (fallbackUrl != null && !GoogleVideoHosts.isNetworkFailed(fallbackUrl)) {
                GoogleVideoHosts.markNetworkFailed(url);
            }
        }

        mIsRestarted = true;
        // Under the lock: the thread is still in this request (see #end)
        Loader.abortRead(loadThread);

        return true;
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        mUpstream.addTransferListener(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        begin(dataSpec);

        try {
            return mUpstream.open(dataSpec);
        } catch (IOException e) {
            throw end() ? toTimeout(dataSpec, HttpDataSourceException.TYPE_OPEN) : e;
        } catch (RuntimeException e) {
            end();
            throw e;
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int readLength) throws IOException {
        try {
            return mUpstream.read(buffer, offset, readLength);
        } catch (IOException e) {
            DataSpec dataSpec = getDataSpec();
            throw end() && dataSpec != null ? toTimeout(dataSpec, HttpDataSourceException.TYPE_READ) : e;
        }
    }

    @Nullable
    @Override
    public Uri getUri() {
        return mUpstream.getUri();
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return mUpstream.getResponseHeaders();
    }

    @Override
    public void close() throws IOException {
        end();
        mUpstream.close();
    }

    @Override
    public void setNextHost(@Nullable SabrNextHost nextHost) {
        if (mUpstream instanceof SabrNextHost.Receiver) {
            ((SabrNextHost.Receiver) mUpstream).setNextHost(nextHost);
        }
    }

    @Override
    public void setSessionRenewal(@Nullable SabrSessionRenewal renewal) {
        if (mUpstream instanceof SabrSessionRenewal.Receiver) {
            ((SabrSessionRenewal.Receiver) mUpstream).setSessionRenewal(renewal);
        }
    }

    private void begin(DataSpec dataSpec) {
        Loader.Loadable loadable = Loader.getCurrentLoadable();

        synchronized (this) {
            mLoadThread = loadable != null ? Loader.getCurrentLoadThread() : null;
            // TODO: switch to my implementation probably?
            //mLoad = Connections.describeLoad(loadable);
            mDataSpec = dataSpec;
            mIsRestarted = false;

            if (mLoadThread == null) {
                return;
            }
        }

        sLoading.add(this);
    }

    /**
     * The request is over: its thread isn't interrupted for it any more
     *
     * @return whether it was ended to be asked again: the interrupt that ended it is cleared, it was the request's, not the load's (see
     * Loader#abortRead)
     */
    private boolean end() {
        sLoading.remove(this);
        boolean isRestarted;

        synchronized (this) {
            isRestarted = mIsRestarted;
            mIsRestarted = false;
            mLoadThread = null;
            mDataSpec = null;
        }

        if (isRestarted) {
            Thread.interrupted();
        }

        return isRestarted;
    }

    @Nullable
    private synchronized DataSpec getDataSpec() {
        return mDataSpec;
    }

    private static HttpDataSourceException toTimeout(DataSpec dataSpec, int type) {
        return new HttpDataSourceException(new SocketTimeoutException("The request hung, and is asked again"), dataSpec, type);
    }
}
