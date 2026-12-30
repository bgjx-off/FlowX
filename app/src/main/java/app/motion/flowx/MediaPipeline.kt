package app.motion.flowx

import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.ConditionVariable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// =====================================================================================
//  VIDEO: hardware MediaCodec -> SurfaceTexture (GL_TEXTURE_EXTERNAL_OES)
//
//  Replaces "MediaMetadataRetriever.getFrameAtTime() for every frame" (a full seek + decode +
//  bitmap copy + texture upload per frame, which is what made preview and export crawl).
//  Playing forward just pulls the next decoded frame; a seek happens only on a real jump.
//  Every method that touches GL (open, frameAt, close(deleteTex = true)) must run on the thread
//  that owns the GL context the texture lives in (preview GL thread / export thread).
// =====================================================================================

class VideoDecoder private constructor(private val path: String, val texId: Int) {
    private val ex = MediaExtractor()
    private var codec: MediaCodec? = null
    private var st: SurfaceTexture? = null
    private var surface: Surface? = null
    private var thread: HandlerThread? = null
    private val frameCv = ConditionVariable(false)
    private val info = MediaCodec.BufferInfo()

    private var durationUs = 0L
    private var inEos = false
    private var outEos = false
    private var curPts = Long.MIN_VALUE          // pts of the frame that is on the texture now
    private var aheadIdx = -1                    // decoded frame that is newer than the last request, held back
    private var aheadPts = 0L
    private var fails = 0
    private var forceSeek = false
    private var closed = false

    /** SurfaceTexture transform (crop + rotation + vertical flip); the OES shader multiplies uv by it */
    val stMatrix = FloatArray(16)
    @Volatile var broken = false
        private set
    @Volatile var hasFrame = false
        private set

    companion object {
        private const val JUMP_US = 2_000_000L   // further ahead than this: seek instead of decoding through
        private val live = HashSet<VideoDecoder>()

        /** Must be called with a GL context current. Returns null when this device/file can't be decoded to a surface;
         *  the caller then falls back to the old bitmap path. */
        fun open(path: String): VideoDecoder? {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            val tex = ids[0]
            val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            GLES30.glBindTexture(target, tex)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val d = VideoDecoder(path, tex)
            return try {
                if (d.init()) { synchronized(live) { live.add(d) }; d } else { d.close(true); null }
            } catch (e: Exception) {
                Log.e("FlowX", "video decoder open ($path): ${e.message}")
                d.close(true); null
            }
        }

        /** Activity teardown: the GL context (and its textures) is going away on its own, so only the codecs are freed. */
        fun closeAllNoGl() {
            val all = synchronized(live) { ArrayList(live) }
            for (d in all) d.close(false)
        }

        private fun readRotation(path: String): Int {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(path)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } catch (e: Exception) { 0 } finally { try { r.release() } catch (_: Exception) { } }
        }
    }

    private fun init(): Boolean {
        ex.setDataSource(path)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) { track = i; fmt = f; break }
        }
        if (track < 0 || fmt == null) return false
        ex.selectTrack(track)
        durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        val rot = readRotation(path)
        if (rot != 0) fmt.setInteger(MediaFormat.KEY_ROTATION, rot)
        val ht = HandlerThread("flowx-vdec"); ht.start(); thread = ht
        val s = SurfaceTexture(texId)
        s.setOnFrameAvailableListener({ frameCv.open() }, Handler(ht.looper))
        st = s
        val sf = Surface(s); surface = sf
        val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec = c
        c.configure(fmt, sf, null, 0)
        c.start()
        return true
    }

    /** Puts the frame that is on screen at [tUs] (µs into the file) onto [texId]. The last frame stays up past the end.
     *  Returns true when the texture holds a valid picture. */
    @Synchronized
    fun frameAt(tUsIn: Long): Boolean {
        if (closed || broken) return false
        val c = codec ?: return false
        val t = max(0L, if (durationUs > 0L) min(tUsIn, durationUs) else tUsIn)
        try {
            val needSeek = forceSeek ||
                (curPts != Long.MIN_VALUE && (t < curPts || t - curPts > JUMP_US)) ||
                (curPts == Long.MIN_VALUE && !hasFrame && t > JUMP_US)
            if (needSeek) seekTo(c, t)
            var cand = -1
            var candPts = 0L
            val deadline = SystemClock.uptimeMillis() + 2500L
            while (true) {
                val idx: Int
                val pts: Long
                if (aheadIdx >= 0) { idx = aheadIdx; pts = aheadPts; aheadIdx = -1 }
                else {
                    if (outEos) break
                    feed(c)
                    val r = c.dequeueOutputBuffer(info, 5_000L)
                    if (r < 0) {
                        if (SystemClock.uptimeMillis() > deadline) throw IllegalStateException("decoder timeout")
                        continue
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                    if (info.size == 0) { c.releaseOutputBuffer(r, false); continue }
                    idx = r; pts = info.presentationTimeUs
                }
                if (pts <= t) {
                    if (cand >= 0) c.releaseOutputBuffer(cand, false)
                    cand = idx; candPts = pts
                } else { aheadIdx = idx; aheadPts = pts; break }
                if (SystemClock.uptimeMillis() > deadline) throw IllegalStateException("decoder timeout")
            }
            if (cand >= 0) { show(c, cand); curPts = candPts }
            else if (curPts == Long.MIN_VALUE && aheadIdx >= 0) {
                val i = aheadIdx; aheadIdx = -1
                show(c, i); curPts = aheadPts
            }
            fails = 0
        } catch (e: Exception) {
            Log.e("FlowX", "video decode ($path @${tUsIn / 1000}ms): ${e.message}")
            aheadIdx = -1; forceSeek = true; curPts = Long.MIN_VALUE
            if (++fails >= 3) broken = true
        }
        return hasFrame
    }

    private fun seekTo(c: MediaCodec, t: Long) {
        if (aheadIdx >= 0) { try { c.releaseOutputBuffer(aheadIdx, false) } catch (_: Exception) { }; aheadIdx = -1 }
        ex.seekTo(t, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        c.flush()
        inEos = false; outEos = false; forceSeek = false
        curPts = Long.MIN_VALUE
    }

    private fun feed(c: MediaCodec) {
        var n = 0
        while (!inEos && n < 4) {
            val i = c.dequeueInputBuffer(0L)
            if (i < 0) return
            val b = c.getInputBuffer(i) ?: return
            val sz = ex.readSampleData(b, 0)
            if (sz < 0) { c.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true }
            else { c.queueInputBuffer(i, 0, sz, ex.sampleTime, 0); ex.advance() }
            n++
        }
    }

    private fun show(c: MediaCodec, idx: Int) {
        val s = st ?: throw IllegalStateException("no surface texture")
        frameCv.close()
        c.releaseOutputBuffer(idx, true)
        if (!frameCv.block(600L)) throw IllegalStateException("frame never arrived")
        s.updateTexImage()
        s.getTransformMatrix(stMatrix)
        hasFrame = true
    }

    @Synchronized
    fun close(deleteTex: Boolean) {
        if (closed) return
        closed = true
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        try { surface?.release() } catch (_: Exception) { }
        try { st?.release() } catch (_: Exception) { }
        try { ex.release() } catch (_: Exception) { }
        try { thread?.quitSafely() } catch (_: Exception) { }
        synchronized(live) { live.remove(this) }
        if (deleteTex) try { GLES30.glDeleteTextures(1, intArrayOf(texId), 0) } catch (_: Exception) { }
    }
}

// =====================================================================================
//  AUDIO (preview): decoded PCM cache + a streaming AudioTrack that mixes the same way the exporter does
// =====================================================================================

/** Decodes each file's audio once, in the background, and keeps the PCM for the preview mixer. */
object PcmCache {
    /** sources longer than this are not kept in memory for preview (about 10 MB of RAM per minute) */
    const val MAX_MS = 20L * 60L * 1000L
    private val done = HashMap<String, Pcm?>()        // null value = file has no decodable audio
    private val loading = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "flowx-pcm").also { it.isDaemon = true } }

    @Synchronized fun peek(path: String): Pcm? = done[path]
    /** true once decoding finished, whether or not the file had any audio */
    @Synchronized fun isDone(path: String): Boolean = done.containsKey(path)

    @Synchronized fun prefetch(path: String) {
        if (done.containsKey(path) || !loading.add(path)) return
        pool.execute {
            val p = try { AudioDecode.decodeFile(path) } catch (e: Throwable) { Log.e("FlowX", "pcm prefetch: ${e.message}"); null }
            synchronized(PcmCache) { done[path] = p; loading.remove(path) }
        }
    }

    @Synchronized fun clear() { done.clear() }
}

/** Loudness envelope of an audio source (one value per 10 ms, 0..1) for drawing the waveform on the timeline. */
object Waveform {
    const val BUCKET_MS = 10
    private val EMPTY = FloatArray(0)
    private val peaks = HashMap<String, FloatArray>()
    private val pending = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "flowx-wave").also { it.isDaemon = true } }

    /** Returns the envelope, an empty array when the file has no audio, or null while it is still being decoded/analysed
     *  (call again later; [onReady] runs on a worker thread once it is available). */
    @Synchronized
    fun get(path: String, onReady: () -> Unit): FloatArray? {
        peaks[path]?.let { return it }
        if (!PcmCache.isDone(path)) { PcmCache.prefetch(path); return null }
        val pcm = PcmCache.peek(path)
        if (pcm == null) { peaks[path] = EMPTY; return EMPTY }
        if (pending.add(path)) pool.execute {
            val pk = try { compute(pcm) } catch (e: Throwable) { Log.e("FlowX", "waveform: ${e.message}"); EMPTY }
            synchronized(Waveform) { peaks[path] = pk; pending.remove(path) }
            onReady()
        }
        return null
    }

    @Synchronized fun clear() { peaks.clear() }

    private fun compute(p: Pcm): FloatArray {
        val ch = max(1, p.channels)
        val frames = p.data.size / ch
        val per = max(1, p.sampleRate * BUCKET_MS / 1000)
        val n = (frames + per - 1) / per
        val out = FloatArray(n)
        var gmax = 1
        for (b in 0 until n) {
            var m = 0
            val end = min(frames, (b + 1) * per) * ch
            var i = b * per * ch
            while (i < end) { val v = abs(p.data[i].toInt()); if (v > m) m = v; i++ }
            out[b] = m.toFloat()
            if (m > gmax) gmax = m
        }
        for (i in out.indices) out[i] = Math.sqrt((out[i] / gmax).toDouble()).toFloat()
        return out
    }
}

/** Plays the project's unmuted video/audio layers while the timeline plays. Uses AudioMixer.mixWindow, the same
 *  mixing code as export, so what you hear is what gets exported. */
class PreviewAudio {
    class Spec(val path: String, val startMs: Long, val lenMs: Long, val inMs: Long)

    private val rate = 44_100
    private val chunk = 2048
    @Volatile private var specs: List<Spec> = emptyList()
    @Volatile private var gen = 0
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private var startMs = 0L
    @Volatile var startedAtMs = 0L
        private set
    val running: Boolean get() = track != null

    fun setSpecs(s: List<Spec>) { specs = s }

    /** Timeline position (ms) that is being heard right now, or -1 when stopped. */
    fun positionMs(): Long {
        val t = track ?: return -1L
        return try { startMs + t.playbackHeadPosition.toLong() * 1000L / rate } catch (e: Exception) { -1L }
    }

    @Synchronized
    fun start(timeMs: Long) {
        stopInternal()
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return
        val tr = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(max(minBuf, chunk * 4 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) { Log.e("FlowX", "audio track: ${e.message}"); return }
        track = tr
        startMs = max(0L, timeMs)
        val myGen = ++gen
        val first = startMs * rate / 1000L
        val th = Thread {
            var frame = first
            var started = false
            try {
                while (gen == myGen) {
                    val clips = ArrayList<AudioMixer.Clip>()
                    for (s in specs) { val p = PcmCache.peek(s.path) ?: continue; clips.add(AudioMixer.Clip(p, s.startMs, s.lenMs, s.inMs)) }
                    val buf = AudioMixer.mixWindow(clips, rate, frame, chunk)
                    val n = tr.write(buf, 0, buf.size)
                    if (n < 0) break
                    frame += chunk
                    if (!started) { tr.play(); started = true; startedAtMs = SystemClock.uptimeMillis() }
                }
            } catch (e: Exception) { Log.e("FlowX", "audio writer: ${e.message}") }
        }
        th.isDaemon = true; th.name = "flowx-audio"
        thread = th
        th.start()
    }

    @Synchronized fun stop() = stopInternal()

    private fun stopInternal() {
        gen++
        val tr = track; val th = thread
        track = null; thread = null
        if (tr != null) {
            try { tr.pause(); tr.flush() } catch (_: Exception) { }
            try { th?.join(300L) } catch (_: Exception) { }
            try { tr.release() } catch (_: Exception) { }
        }
    }

    fun release() { stop() }
}

// =====================================================================================
//  EXTRACT AUDIO: video file -> standalone .m4a (the "convert to audio" feature)
// =====================================================================================

object AudioExtract {
    /** Writes the first audio track of [src] to [dst] (MPEG-4 audio). AAC is copied bit-for-bit (instant, no quality loss);
     *  anything else is decoded and re-encoded to AAC. Returns false when the file has no audio or it can't be written. */
    fun toM4a(src: String, dst: File): Boolean {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(src)
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { track = i; fmt = f; break }
            }
            if (track < 0 || fmt == null) return false
            if (fmt.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC && remux(ex, track, fmt, dst)) return true
        } catch (e: Exception) {
            Log.e("FlowX", "audio remux ($src): ${e.message}")
        } finally { try { ex.release() } catch (_: Exception) { } }
        return transcode(src, dst)
    }

    private fun remux(ex: MediaExtractor, track: Int, fmt: MediaFormat, dst: File): Boolean {
        var muxer: MediaMuxer? = null
        var started = false
        try {
            dst.delete()
            ex.selectTrack(track)
            muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val out = muxer.addTrack(fmt)
            muxer.start(); started = true
            val cap = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) max(fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 65_536) else 1 shl 20
            val buf = ByteBuffer.allocate(cap)
            val bi = MediaCodec.BufferInfo()
            var n = 0
            while (true) {
                buf.clear()
                val sz = ex.readSampleData(buf, 0)
                if (sz < 0) break
                bi.set(0, sz, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(out, buf, bi)
                ex.advance(); n++
            }
            return n > 0
        } catch (e: Exception) {
            Log.e("FlowX", "audio remux write: ${e.message}")
            return false
        } finally {
            try { if (started) muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
        }
    }

    private fun transcode(src: String, dst: File): Boolean {
        val pcm = AudioDecode.decodeFile(src) ?: return false
        val ch = if (pcm.channels >= 2) 2 else 1
        val data = if (pcm.channels > 2) {
            val frames = pcm.data.size / pcm.channels
            ShortArray(frames * 2).also { for (f in 0 until frames) { it[f * 2] = pcm.data[f * pcm.channels]; it[f * 2 + 1] = pcm.data[f * pcm.channels + 1] } }
        } else pcm.data
        var muxer: MediaMuxer? = null
        var started = false
        try {
            val enc = AudioEncode.encode(data, pcm.sampleRate, ch)
            if (enc.second.isEmpty()) return false
            dst.delete()
            muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val out = muxer.addTrack(enc.first)
            muxer.start(); started = true
            for ((bytes, bi) in enc.second) muxer.writeSampleData(out, ByteBuffer.wrap(bytes), bi)
            return true
        } catch (e: Exception) {
            Log.e("FlowX", "audio transcode: ${e.message}")
            return false
        } finally {
            try { if (started) muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
        }
    }
}
