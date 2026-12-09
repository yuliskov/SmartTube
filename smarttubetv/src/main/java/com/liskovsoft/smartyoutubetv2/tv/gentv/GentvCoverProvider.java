package com.liskovsoft.smartyoutubetv2.tv.gentv;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.RequestOptions;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;
import com.liskovsoft.smartyoutubetv2.common.gentv.GentvHomeContentSecurity;
import com.liskovsoft.smartyoutubetv2.common.utils.ClickbaitRemover;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Read-only GHCP cover bridge. It exposes only thumbnails already present in
 * SmartTube's Glide disk cache and never starts a network request.
 */
public final class GentvCoverProvider extends ContentProvider {
    private static final long MAX_IMAGE_BYTES = 2L * 1024L * 1024L;
    private static final long LOOKUP_BUDGET_MS = 600L;
    private static final RequestOptions CACHE_ONLY =
            new RequestOptions().onlyRetrieveFromCache(true);

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null
                || (!"r".equals(mode) && !"rt".equals(mode))
                || !GentvHomeContentSecurity.isAuthorizedHost(context, Binder.getCallingUid())) {
            throw new FileNotFoundException("Caller is not allowed");
        }

        List<String> segments = uri.getPathSegments();
        if (segments.size() != 2 || !"cover".equals(segments.get(0))) {
            throw new FileNotFoundException("Unknown cover");
        }

        State state = VideoStateService.instance(context).getByVideoId(segments.get(1));
        Video video = state != null ? state.video : null;
        String originalUrl = video != null ? video.getCardImageUrl() : null;
        if (originalUrl == null || originalUrl.isEmpty()) {
            throw new FileNotFoundException("Cover is unavailable");
        }

        Set<String> candidates = new LinkedHashSet<>();
        candidates.add(originalUrl);
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_START));
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_MIDDLE));
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_END));

        long deadline = SystemClock.elapsedRealtime() + LOOKUP_BUDGET_MS;
        for (String candidate : candidates) {
            if (candidate == null || SystemClock.elapsedRealtime() >= deadline) {
                continue;
            }

            FutureTarget<File> target = null;
            try {
                target = Glide.with(context)
                        .downloadOnly()
                        .load(candidate)
                        .apply(CACHE_ONLY)
                        .submit();
                long remaining = Math.max(1L, deadline - SystemClock.elapsedRealtime());
                File cached = target.get(remaining, TimeUnit.MILLISECONDS);
                if (cached != null && cached.isFile()
                        && cached.length() > 0 && cached.length() <= MAX_IMAGE_BYTES) {
                    return ParcelFileDescriptor.open(
                            cached, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            } catch (Exception ignored) {
                // A cache miss is expected; GenTV keeps the valid text card.
            } finally {
                if (target != null) {
                    Glide.with(context).clear(target);
                }
            }
        }

        throw new FileNotFoundException("Cover is not cached");
    }

    @Override
    public String getType(Uri uri) {
        return "image/*";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
