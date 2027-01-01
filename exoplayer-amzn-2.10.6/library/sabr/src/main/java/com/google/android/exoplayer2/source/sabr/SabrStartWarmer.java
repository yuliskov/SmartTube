package com.google.android.exoplayer2.source.sabr;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.source.sabr.manifest.SabrManifest;
import com.google.android.exoplayer2.source.sabr.parser.models.FormatSelector;
import com.google.android.exoplayer2.upstream.DataSource;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Has YouTube's edges fetch the beginning of a video into their caches before it's opened, e.g. the one that plays next: its tracks' init
 * segments, and the video's first START_S (see SabrCacheWarmer, which does it for a video that plays). HG9ASG7C: the init segments of 24
 * videos played one after another took 0.95 s at the median, those of 75 opened by the user 0.30 s, and four of the 24 took 4-8 s to
 * start: 4K60 music few people watch, whose edge fetched even the init segments from their origin.<br/>
 * A byte of each 2 MiB block is asked for, THREADS at a time: a video plays meanwhile.
 */
public final class SabrStartWarmer {
    private static final int START_S = 10;
    /**
     * Of the video at most: about 6 s of a 4K60 HDR's
     */
    private static final long MAX_START_BYTES = 12L * SabrCacheWarmer.BLOCK_BYTES;
    /**
     * Each a connection of its own, with its handshake: dozens at a time took the CPU a picture needed (see
     * SabrCacheWarmer#BLOCK_THREADS)
     */
    private static final int THREADS = 3;
    private final SabrCacheWarmer mVideoWarmer;
    private final SabrCacheWarmer mAudioWarmer;

    private SabrStartWarmer(DataSource.Factory dataSourceFactory) {
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                runnable.run();
            }, SabrStartWarmer.class.getSimpleName());
            thread.setDaemon(true);
            return thread;
        };
        ThreadPoolExecutor executor = new ThreadPoolExecutor(THREADS, THREADS, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), threads);
        executor.allowCoreThreadTimeOut(true);
        mVideoWarmer = new SabrCacheWarmer(dataSourceFactory, executor);
        mAudioWarmer = new SabrCacheWarmer(dataSourceFactory, executor);
    }

    /**
     * @param manifest of the video: which servers its streams can go to
     * @param directUrls of its formats
     * @param dataSourceFactory see SabrCacheWarmer
     * @param video the format it will be played in, null for not known
     * @param audio the format it will be played in, null for not known
     */
    public static SabrStartWarmer start(SabrManifest manifest, SabrDirectUrls directUrls, DataSource.Factory dataSourceFactory,
                                        @Nullable Format video, @Nullable Format audio) {
        SabrStartWarmer warmer = new SabrStartWarmer(dataSourceFactory);

        // The audio's one block first: nothing plays without its init segment either
        if (audio != null) {
            warmer.mAudioWarmer.prepare(manifest::toHosts, FormatSelector.createFormatId(audio), 1, directUrls);
        }

        if (video != null) {
            long startBytes = video.bitrate > 0 ? Math.min(MAX_START_BYTES, video.bitrate / 8L * START_S) : SabrCacheWarmer.BLOCK_BYTES;
            warmer.mVideoWarmer.prepare(manifest::toHosts, FormatSelector.createFormatId(video), startBytes, directUrls);
        }

        return warmer;
    }

    /**
     * The video is opened, or won't be: nothing more is asked for
     */
    public void release() {
        mVideoWarmer.release();
        mAudioWarmer.release();
    }
}
