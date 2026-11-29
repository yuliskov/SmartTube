package com.liskovsoft.smartyoutubetv2.common.voiceonly

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import org.hatemusic.app.ondevice.NativeSeparator
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

/** The Spleeter vocals model, loaded once and shared by all videos. */
internal object VoiceModel {
    private val FILES = listOf("vocals.onnx") // fp32: ~1.4x faster than int8 on 32-bit ARM TVs
    private var sep: NativeSeparator? = null

    @Synchronized fun get(ctx: Context): NativeSeparator {
        sep?.let { return it }
        val dir = File(ctx.filesDir, "voiceonly-model")
        if (!FILES.all { File(dir, it).isFile }) {
            val stage = File(ctx.filesDir, "voiceonly-model.stage").apply { deleteRecursively(); mkdirs() }
            FILES.forEach { f -> ctx.assets.open("voiceonly/$f").use { i -> File(stage, f).outputStream().use { i.copyTo(it) } } }
            dir.deleteRecursively()
            check(stage.renameTo(dir)) { "Could not install the AI model" }
        }
        File(dir, "accompaniment.onnx").delete() // left by older builds, which ran both models
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        return NativeSeparator(File(dir, FILES[0]).path, threads).also { sep = it }
    }

    /** Frees the model's memory. Blocks while a separation is running, so call it off the main thread. */
    @Synchronized fun release() { sep?.close(); sep = null }
}

/**
 * Cleans one video on this device: decodes pieces of the original audio, keeps only the vocals,
 * and writes each piece as a WAV file. The piece under the playhead always goes first.
 */
@RequiresApi(23)
internal class VoiceEngine(
    private val ctx: Context,
    val videoId: String,
    audioUrl: String,
    userAgent: String,
    val duration: Double,
) {
    val plan = ChunkPlan.plan(duration)
    private val dir = File(ctx.cacheDir, "voiceonly/$videoId.p$PLAN_VERSION").apply { mkdirs(); setLastModified(System.currentTimeMillis()) }
    private val ready = BooleanArray(plan.size) { file(it).isFile }
    private val src = BlockHttpSource(audioUrl, userAgent)
    private val io = Executors.newSingleThreadExecutor()
    @Volatile var playheadS = 0.0
    @Volatile var status = "Loading AI model"; private set
    @Volatile var error: String? = null; private set
    @Volatile private var stopped = false
    private val worker = Thread(::run, "VoiceOnly").apply { priority = Thread.NORM_PRIORITY - 1 }

    init { pruneCache() }

    fun start() = worker.start()

    fun stop() {
        stopped = true
        src.shutdown()
        io.shutdownNow()
    }

    fun file(i: Int) = File(dir, "chunk_%03d.wav".format(i))

    @Synchronized fun isReady(i: Int) = i in ready.indices && ready[i]

    fun indexAt(t: Double): Int = plan.indexOfFirst { t < it.second }.let { if (it < 0) plan.size - 1 else it }

    @Synchronized private fun next(skip: Int = -1): Int? {
        if (plan.isEmpty()) return null
        val cur = indexAt(playheadS)
        return ((cur until plan.size) + (0 until cur)).firstOrNull { !ready[it] && it != skip }
    }

    private fun window(i: Int) = plan[i].let { (a, b) -> maxOf(0.0, a - ChunkPlan.CONTEXT_S) to minOf(duration, b + ChunkPlan.CONTEXT_S) }

    private fun decodeAsync(i: Int): Pair<Int, Future<Pair<FloatArray, FloatArray>>> =
        i to io.submit(Callable { window(i).let { (wa, wb) -> AudioDecoder.section(src, wa, wb) } })

    private fun run() {
        try {
            val sep = VoiceModel.get(ctx)
            var pre: Pair<Int, Future<Pair<FloatArray, FloatArray>>>? = null
            var rtf = 0.0
            while (!stopped) {
                val i = next() ?: break
                val (a, b) = plan[i]
                status = "${count()}/${plan.size}" + if (rtf > 0) " · %.1f× real time".format(rtf) else ""
                val (wa, _) = window(i)
                val t0 = SystemClock.elapsedRealtime()
                val job = pre?.takeIf { it.first == i }?.second ?: run { pre?.second?.cancel(true); decodeAsync(i).second }
                val (l0, r0) = job.get()
                // Never feed more than the window: a few extra samples would cost a whole extra block.
                val cap = window(i).let { (x, y) -> ((y - x) * AudioDecoder.SR).roundToInt() }
                val l = if (l0.size > cap) l0.copyOf(cap) else l0
                val r = if (r0.size > cap) r0.copyOf(cap) else r0
                if (stopped) break
                pre = next(skip = i)?.let { decodeAsync(it) } // fetch/decode the next piece while the AI works on this one
                val tDec = SystemClock.elapsedRealtime()
                val out = sep.vocals(l, r)
                val n2 = out.size / 2
                Log.i(TAG, "$videoId chunk $i ${b - a}s waitAudio=${tDec - t0}ms separate=${SystemClock.elapsedRealtime() - tDec}ms")
                writeWav(file(i), out, n2, ((a - wa) * AudioDecoder.SR).roundToInt(), ((b - a) * AudioDecoder.SR).roundToInt())
                synchronized(this) { ready[i] = true }
                rtf = (b - a) / ((SystemClock.elapsedRealtime() - t0) / 1000.0)
            }
            status = if (count() == plan.size) "done" else "stopped"
        } catch (e: Throwable) {
            if (!stopped) {
                Log.e(TAG, "voice-only failed for $videoId", e)
                error = e.cause?.message ?: e.message ?: e.toString()
            }
        }
    }

    @Synchronized private fun count() = ready.count { it }

    /** 16-bit stereo WAV of exactly n frames starting at off; [out] is planar [L..., R...] of half-length n2. */
    private fun writeWav(f: File, out: FloatArray, n2: Int, off: Int, n: Int) {
        val bb = ByteBuffer.allocate(44 + n * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(2).putInt(AudioDecoder.SR).putInt(AudioDecoder.SR * 4).putShort(4).putShort(16)
            .put("data".toByteArray()).putInt(n * 4)
        for (k in 0 until n) {
            val j = off + k
            bb.putShort(pcm(if (j < n2) out[j] else 0f)); bb.putShort(pcm(if (j < n2) out[n2 + j] else 0f))
        }
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bb.array())
        tmp.renameTo(f)
    }

    private fun pcm(x: Float) = (x.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()

    /** Keeps the cleaned audio of this video and the previous one; older videos are deleted. */
    private fun pruneCache() {
        val all = dir.parentFile?.listFiles()?.filter { it.isDirectory && it != dir } ?: return
        all.sortedByDescending { it.lastModified() }.drop(1).forEach { it.deleteRecursively() }
    }

    companion object {
        private const val TAG = "VoiceOnly"
        /** Bump when [ChunkPlan] changes, so pieces cut the old way are never reused. */
        private const val PLAN_VERSION = 2
    }
}
