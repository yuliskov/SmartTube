package com.liskovsoft.smartyoutubetv2.common.voiceonly

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import com.google.android.exoplayer2.ExoPlayerFactory
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.SimpleExoPlayer
import com.google.android.exoplayer2.source.ConcatenatingMediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.FileDataSourceFactory
import com.liskovsoft.googlecommon.common.helpers.DefaultHeaders
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.liskovsoft.sharedutils.helpers.MessageHelpers
import com.liskovsoft.smartyoutubetv2.common.R
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.HQDialogController
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem
import org.hatemusic.app.ondevice.NativeSeparator
import kotlin.math.abs

/**
 * Voice-only mode inside SmartTube's own player: the video plays muted while a second, small
 * player plays the vocals-only audio that [VoiceEngine] makes on this device, kept in sync with
 * the video. If the piece under the playhead is not cleaned yet, the video waits for it.
 *
 * Toggle: Settings > Player > Voice only, the player's HQ menu, or the red button on the remote.
 */
class VoiceOnlyController : BasePlayerController() {
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private val ticker = object : Runnable {
        override fun run() {
            try { tick() } catch (e: Throwable) { Log.e(TAG, "tick", e) }
            if (session != null) handler.postDelayed(this, TICK_MS)
        }
    }

    private inner class Session(val engine: VoiceEngine, var userVolume: Float) {
        val vocal: SimpleExoPlayer = ExoPlayerFactory.newSimpleInstance(context)
        val factory = ProgressiveMediaSource.Factory(FileDataSourceFactory())
        var concat = ConcatenatingMediaSource()
        /** chunk index of each item in [concat] (contiguous, ascending) */
        val items = ArrayList<Int>()
        var pausedByUs = false
        var lastNote = 0L
        var lastResync = 0L
    }

    override fun onInit() { addSettingsSwitch() }

    override fun onVideoLoaded(item: Video?) {
        Log.i(TAG, "onVideoLoaded ${item?.videoId} player=${player != null} enabled=${context?.let { isEnabled(it) }} native=${NativeSeparator.isAvailable()}")
        addSettingsSwitch()
        maybeStart()
    }

    override fun onNewVideo(item: Video?) { stopSession() }
    override fun onEngineReleased() { stopSession() }
    override fun onFinish() { stopSession() }
    override fun onViewDestroyed() { stopSession() }

    override fun onKeyDown(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_PROG_RED) {
            setEnabled(!isEnabled(context))
            return true
        }
        val s = session
        if (s != null && s.pausedByUs && (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            s.pausedByUs = false // the user wants it paused; don't auto-resume when the audio is ready
        }
        return false
    }

    private fun setEnabled(on: Boolean) {
        val ctx = context ?: return
        if (on && !isSupported(ctx)) { note(ctx.getString(R.string.voice_only_unsupported)); addSettingsSwitch(); return }
        setEnabled(ctx, on)
        addSettingsSwitch()
        if (on) {
            MessageHelpers.showMessage(ctx, ctx.getString(R.string.voice_only_on))
            maybeStart()
        } else {
            MessageHelpers.showMessage(ctx, ctx.getString(R.string.voice_only_off))
            stopSession()
        }
    }

    private fun addSettingsSwitch() {
        val ctx = context ?: return
        val hq = getController(HQDialogController::class.java) ?: return
        val title = ctx.getString(R.string.voice_only)
        hq.addCategory(OptionCategory.from(CATEGORY_ID, OptionCategory.TYPE_SINGLE_SWITCH, title,
            UiOptionItem.from(title, { option -> setEnabled(option.isSelected) }, isEnabled(ctx))))
    }

    private fun note(msg: String) { Log.i(TAG, msg); context?.let { MessageHelpers.showMessage(it, msg) } }

    private fun maybeStart() {
        val ctx = context ?: return
        val p = player ?: return
        val v = video ?: return
        if (!isEnabled(ctx) || session?.engine?.videoId == v.videoId) return
        if (!isSupported(ctx)) {
            note(ctx.getString(R.string.voice_only_unsupported)); return
        }
        val info = getController(VideoLoaderController::class.java)?.lastFormatInfo
        if (info == null || info.videoId != v.videoId) { Log.w(TAG, "no format info for ${v.videoId}"); return }
        if (info.isLive) { note("Voice only: not available for live streams"); return }
        val fmt = pickAudio(info, p.audioFormat?.language)
        if (fmt == null) { note("Voice only: no audio stream for this video"); return }
        val duration = info.lengthSeconds?.toDoubleOrNull()?.takeIf { it > 0 } ?: (p.durationMs / 1000.0)
        if (duration <= 0) return
        val ua = info.clientInfo?.userAgent ?: DefaultHeaders.APP_USER_AGENT
        stopSession()
        Log.i(TAG, "start ${v.videoId} itag=${fmt.iTag} ${fmt.mimeType} ${duration}s")
        val engine = VoiceEngine(ctx.applicationContext, v.videoId, fmt.url, ua, duration)
        session = Session(engine, p.volume.takeIf { it > 0.001f } ?: 1f)
        p.volume = 0f
        engine.start()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    /**
     * AAC first (decodes everywhere), the same language as the track the user picked, ~128 kbps.
     * Most videos are now served over SABR only (no direct adaptive URLs); then the progressive
     * muxed format (itag 18, 360p + AAC) still has a plain URL, and its audio track is used.
     */
    private fun pickAudio(info: MediaItemFormatInfo, lang: String?): MediaFormat? {
        val audio = info.adaptiveFormats.orEmpty().filter { it.mimeType?.startsWith("audio/") == true && !it.url.isNullOrEmpty() }
        if (audio.isEmpty()) {
            val muxed = info.urlFormats.orEmpty().filter { !it.url.isNullOrEmpty() && it.mimeType?.contains("mp4a") != false }
            Log.i(TAG, "no adaptive audio url (sabr=${info.containsSabrFormats()}); muxed=${muxed.map { it.iTag }}")
            return muxed.minByOrNull { if (it.iTag == "18") 0 else 1 }
        }
        val sameLang = audio.filter { lang != null && it.language == lang }.ifEmpty { audio }
        return sameLang.sortedWith(compareBy<MediaFormat>(
            { if (it.mimeType.startsWith("audio/mp4")) 0 else 1 },
            { if (it.iTag == "140") 0 else 1 },
            { if (it.isDrc) 1 else 0 },
            { abs((it.bitrate?.toIntOrNull() ?: 128_000) - 128_000) },
        )).first()
    }

    private fun stopSession() {
        val s = session ?: return
        session = null
        handler.removeCallbacks(ticker)
        s.engine.stop()
        s.vocal.release()
        player?.let { p ->
            p.volume = s.userVolume
            if (s.pausedByUs) p.playWhenReady = true
        }
    }

    private fun tick() {
        val s = session ?: return
        val p = player ?: return
        val e = s.engine

        // The video stays muted; volume changes the user makes go to the voice player instead.
        val v = p.volume
        if (v > 0.001f) { s.userVolume = v; p.volume = 0f }
        s.vocal.volume = s.userVolume.coerceAtMost(1f)

        val t = p.positionMs / 1000.0
        e.playheadS = t
        e.error?.let { err ->
            note("Voice only failed: $err")
            stopSession(); return
        }
        val i = e.indexAt(t)
        if (!e.isReady(i)) {
            if (p.playWhenReady) { p.playWhenReady = false; s.pausedByUs = true }
            s.vocal.playWhenReady = false
            val now = System.currentTimeMillis()
            if (s.pausedByUs && now - s.lastNote > 5_000) { s.lastNote = now; note("Voice only: removing music… ${e.status}") }
            return
        }
        if (s.pausedByUs) { s.pausedByUs = false; p.playWhenReady = true }

        // Make sure the voice playlist holds the piece under the playhead, then extend it as pieces finish.
        if (i !in s.items) {
            s.items.clear(); s.items += i
            s.concat = ConcatenatingMediaSource(source(s, i))
            s.vocal.prepare(s.concat)
            s.vocal.seekTo(0, ((t - e.plan[i].first) * 1000).toLong())
        }
        while (true) {
            val nxt = s.items.last() + 1
            if (!e.isReady(nxt)) break
            s.items += nxt; s.concat.addMediaSource(source(s, nxt))
        }

        val speed = p.speed
        if (s.vocal.playbackParameters.speed != speed) s.vocal.playbackParameters = PlaybackParameters(speed)
        val playing = p.isPlaying
        if (s.vocal.playWhenReady != playing) s.vocal.playWhenReady = playing
        if (!playing || s.vocal.playbackState != Player.STATE_READY) return
        val idx = s.items.getOrNull(s.vocal.currentWindowIndex) ?: return
        val drift = e.plan[idx].first + s.vocal.currentPosition / 1000.0 - t
        val now = SystemClock.uptimeMillis()
        if (abs(drift) > MAX_DRIFT_S && now - s.lastResync > RESYNC_COOLDOWN_MS) {
            s.lastResync = now
            Log.d(TAG, "resync drift=%.3fs at t=%.1f".format(drift, t))
            s.vocal.seekTo(s.items.indexOf(i), ((t - e.plan[i].first) * 1000).toLong() + SEEK_LEAD_MS)
        }
    }

    private fun source(s: Session, i: Int) = s.factory.createMediaSource(Uri.fromFile(s.engine.file(i)))

    companion object {
        private const val TAG = "VoiceOnly"
        private const val CATEGORY_ID = 0x70CE
        private const val KEY_ENABLED = "enabled"
        private const val TICK_MS = 250L
        private const val MAX_DRIFT_S = 0.12
        private const val SEEK_LEAD_MS = 40L
        private const val RESYNC_COOLDOWN_MS = 1000L

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice_only", Context.MODE_PRIVATE)

        private var bundled: Boolean? = null

        /**
         * True when this device and build can run voice-only mode: Android 6+, an ARM build with the
         * native library, and the AI model packed into the APK (scripts/fetch-voice-only.sh).
         */
        @JvmStatic fun isSupported(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 23 || !NativeSeparator.isAvailable()) return false
            return bundled ?: (runCatching { ctx.assets.list("voiceonly")?.contains("vocals.onnx") == true }.getOrDefault(false)
                .also { bundled = it })
        }

        /** The user's choice from Settings > Player or the player's HQ menu. Defaults to on when the build includes the model. */
        @JvmStatic fun isEnabled(ctx: Context?) = ctx != null && isSupported(ctx) && prefs(ctx).getBoolean(KEY_ENABLED, true)

        /** Saves the choice; turning it off also frees the model's memory. The next video picks it up. */
        @JvmStatic fun setEnabled(ctx: Context, on: Boolean) {
            Log.i(TAG, "enabled=$on")
            prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply()
            if (!on) Thread { VoiceModel.release() }.start()
        }
    }
}
