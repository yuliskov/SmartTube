package com.liskovsoft.smartyoutubetv2.common.voiceonly

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import kotlin.math.round
import kotlin.math.roundToInt

/** How a video is cut into pieces for the AI: a short first piece so sound starts fast, then even pieces. */
internal object ChunkPlan {
    const val FIRST_S = 10.0
    const val CHUNK_S = 30.0
    /** Extra audio fed to the model on each side and trimmed off afterwards, so piece edges sound clean. */
    const val CONTEXT_S = 1.0

    fun plan(total: Double, first: Double = FIRST_S, size: Double = CHUNK_S): List<Pair<Double, Double>> {
        if (total <= 0) return emptyList()
        if (total <= first) return listOf(0.0 to total)
        val out = mutableListOf(0.0 to first)
        val rest = total - first
        val nFull = (rest / size).toInt()
        val rem = rest - nFull * size
        for (i in 0 until nFull) { val s = first + i * size; out += s to s + size }
        if (rem > 1e-6) {
            if (nFull == 0 && rem < size / 2) return listOf(0.0 to r3(total))
            if (rem >= size / 2 || nFull == 0) out += out.last().second to total
            else {
                val (a, _) = out.removeAt(out.size - 1)
                val mid = a + (total - a) / 2
                out += a to mid; out += mid to total
            }
        }
        return out.map { r3(it.first) to r3(it.second) }
    }

    private fun r3(x: Double) = round(x * 1000) / 1000
}

/**
 * Random-access view of a remote audio stream for MediaExtractor, fetched in 1 MB range blocks
 * with a small LRU. MediaExtractor's own HTTP reader makes many tiny requests, which googlevideo
 * serves slowly; big blocks make decoding a section take seconds instead of minutes.
 */
@RequiresApi(23)
internal class BlockHttpSource(private val url: String, private val userAgent: String) : MediaDataSource() {
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>) = size > MAX_BLOCKS
    }
    private var length = -1L
    @Volatile private var closed = false

    private fun fetch(idx: Long): ByteArray {
        cache[idx]?.let { return it }
        val from = idx * BLOCK
        val to = if (length > 0) minOf(length, from + BLOCK) - 1 else from + BLOCK - 1
        var last: Exception? = null
        repeat(3) {
            if (closed) throw IOException("closed")
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("Range", "bytes=$from-$to")
                c.setRequestProperty("User-Agent", userAgent)
                val code = c.responseCode
                if (code == 416) return ByteArray(0)
                if (code !in 200..299) throw IOException("HTTP $code")
                if (code == 200 && from > 0) throw IOException("server ignored the range request")
                c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { length = it }
                val b = c.inputStream.use { it.readBytes() }
                cache[idx] = b
                return b
            } catch (e: Exception) {
                last = e
            } finally {
                c.disconnect()
            }
        }
        throw IOException("audio fetch failed", last)
    }

    @Synchronized override fun getSize(): Long {
        if (length < 0) {
            Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()?.let { length = it }
            if (length < 0) fetch(0)
        }
        return length
    }

    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (getSize() in 1..position) return -1
        var done = 0
        while (done < size) {
            val p = position + done
            if (length in 1..p) break
            val b = fetch(p / BLOCK)
            val o = (p % BLOCK).toInt()
            if (o >= b.size) break
            val n = minOf(size - done, b.size - o)
            System.arraycopy(b, o, buffer, offset + done, n)
            done += n
        }
        return if (done == 0) -1 else done
    }

    // MediaExtractor.release() calls close(); the source is shared across chunks, so ignore it.
    override fun close() {}

    /** Stops all further fetches (the engine is shutting down). */
    fun shutdown() { closed = true }

    private companion object {
        const val BLOCK = 1L shl 20
        const val MAX_BLOCKS = 24
    }
}

/** Decodes [startS, endS) of an audio stream to planar stereo float at 44.1 kHz. */
@RequiresApi(23)
internal object AudioDecoder {
    const val SR = 44100

    fun section(src: MediaDataSource, startS: Double, endS: Double): Pair<FloatArray, FloatArray> {
        val ex = MediaExtractor()
        ex.setDataSource(src)
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val startUs = (startS * 1e6).toLong(); val endUs = (endS * 1e6).toLong()
        ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        var srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var chans = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var pcmFloat = false
        val wantSrc = ((endS - startS) * srcRate).roundToInt()
        var l = FloatArray(wantSrc + 4096); var r = FloatArray(wantSrc + 4096)
        val info = MediaCodec.BufferInfo()
        var inDone = false; var outDone = false
        try {
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(ii)!!, 0)
                        if (n < 0 || ex.sampleTime > endUs + 200_000) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true
                        } else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    chans = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    val buf = codec.getOutputBuffer(oi)!!.order(ByteOrder.nativeOrder())
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    val frames = info.size / (chans * if (pcmFloat) 4 else 2)
                    val pos = ((info.presentationTimeUs - startUs) * srcRate / 1_000_000.0).roundToInt()
                    val need = ((endS - startS) * srcRate).roundToInt()
                    // Bulk copy, then de-interleave: much cheaper than per-sample ByteBuffer calls on TV CPUs.
                    val inter = FloatArray(frames * chans)
                    if (pcmFloat) buf.asFloatBuffer().get(inter) else {
                        val sh = ShortArray(frames * chans); buf.asShortBuffer().get(sh)
                        for (k in sh.indices) inter[k] = sh[k] / 32768f
                    }
                    val lo = maxOf(0, -pos); val hi = minOf(frames, need - pos)
                    if (hi > lo) {
                        if (pos + hi > l.size) { l = l.copyOf((pos + hi) * 2); r = r.copyOf((pos + hi) * 2) }
                        for (f in lo until hi) {
                            val a = inter[f * chans]
                            l[pos + f] = a; r[pos + f] = if (chans > 1) inter[f * chans + 1] else a
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.presentationTimeUs > endUs) outDone = true
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release(); ex.release()
        }
        val need = ((endS - startS) * srcRate).roundToInt()
        l = l.copyOf(need); r = r.copyOf(need)
        return if (srcRate == SR) l to r else resample(l, srcRate) to resample(r, srcRate)
    }

    /** Linear resampler; fine for speech and cheap on TV CPUs. */
    private fun resample(x: FloatArray, from: Int, to: Int = SR): FloatArray {
        val n = (x.size.toLong() * to / from).toInt()
        val out = FloatArray(n)
        val step = from.toDouble() / to
        for (i in 0 until n) {
            val p = i * step; val k = p.toInt(); val f = (p - k).toFloat()
            val a = x.getOrElse(k) { 0f }; val b = x.getOrElse(k + 1) { a }
            out[i] = a + (b - a) * f
        }
        return out
    }
}
