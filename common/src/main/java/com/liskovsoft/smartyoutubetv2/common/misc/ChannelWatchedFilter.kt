package com.liskovsoft.smartyoutubetv2.common.misc

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem
import com.liskovsoft.sharedutils.mylogger.Log
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService
import io.reactivex.Observable
import io.reactivex.functions.Function

internal object ChannelWatchedFilter {
    private const val WATCHED_THRESHOLD = 80

    @JvmStatic
    fun isChannelId(channelId: String?): Boolean =
        channelId != null && (channelId.startsWith("UC") || channelId.startsWith("@"))

    @JvmStatic
    fun filterRows(
        rows: List<MediaGroup>,
        load: Function<MediaGroup, Observable<MediaGroup>>
    ): Observable<List<MediaGroup>> = Observable.fromIterable(rows.filterNotNull())
        .concatMapMaybe { row ->
            filterPage(row, load).firstElement().onErrorComplete { error ->
                Log.e("ChannelWatchedFilter", "Couldn't load more items for a channel row: %s", error.message)
                true
            }
        }
        .toList()
        .toObservable()

    @JvmStatic
    fun filterPage(
        page: MediaGroup,
        load: Function<MediaGroup, Observable<MediaGroup>>
    ): Observable<MediaGroup> = filterPage(page, load, null)

    @JvmStatic
    fun loadMore(
        page: MediaGroup,
        load: Function<MediaGroup, Observable<MediaGroup>>,
        hideWatched: Boolean
    ): Observable<MediaGroup> {
        if (page.nextPageKey == null) {
            return Observable.empty()
        }

        // The service dispatches continuation requests using the original group's type.
        val source = (page as? FilteredPage)?.source ?: page
        val next = load.apply(source)
        return if (hideWatched) next.concatMap { filterPage(it, load, page.nextPageKey) } else next
    }

    private fun filterPage(
        page: MediaGroup,
        load: Function<MediaGroup, Observable<MediaGroup>>,
        requestedKey: String?
    ): Observable<MediaGroup> = Observable.defer {
        var current = page
        val seenKeys = hashSetOf(requestedKey)

        Observable.defer {
            val items = current.mediaItems
            val visible = items?.filterNotNull()?.filterNot(::isWatched)
            val key = current.nextPageKey
            val canContinue = key != null && seenKeys.add(key)

            if (!visible.isNullOrEmpty() || !canContinue) {
                Observable.just<MediaGroup>(FilteredPage(current, visible, key.takeIf { canContinue }))
            } else {
                // Keep loading while every item on the page was hidden. Completion without a
                // page leaves the current token in seenKeys, so the next pass ends the walk.
                load.apply(current).doOnNext { current = it }
                    .ignoreElements().andThen(Observable.empty<MediaGroup>())
            }
        }.repeat().take(1)
    }

    private fun isWatched(item: MediaItem): Boolean {
        val videoId = item.videoId ?: return false
        if (item.isLive || item.isUpcoming || item.type == MediaItem.TYPE_PLAYLIST || item.type == MediaItem.TYPE_CHANNEL) {
            return false
        }

        val watched = item.percentWatched
        if (watched >= 0) {
            return watched > WATCHED_THRESHOLD
        }

        val state = VideoStateService.instance(null)?.getByVideoId(videoId) ?: return false
        // The Mark as watched action saves the percentage even when the duration is unknown.
        val localWatched = if (state.durationMs > 0) {
            state.positionMs.toDouble() * 100 / state.durationMs
        } else {
            state.video.percentWatched.toDouble()
        }
        return localWatched > WATCHED_THRESHOLD
    }

    private class FilteredPage(
        val source: MediaGroup,
        private val items: List<MediaItem>?,
        private val key: String?
    ) : MediaGroup by source {
        override fun getMediaItems(): List<MediaItem>? = items
        override fun getNextPageKey(): String? = key
        override fun isEmpty(): Boolean = items.isNullOrEmpty()
    }
}
