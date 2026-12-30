package app.motion.flowx

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// =====================================================================================
//  EGL helper (window surface from MediaCodec, or 1x1 pbuffer for captures)
// =====================================================================================

class EglCore(window: Surface?) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) throw RuntimeException("no EGL display")
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) throw RuntimeException("eglInitialize failed")
        val attrs = ArrayList<Int>()
        attrs.addAll(listOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR))
        if (window != null) attrs.addAll(listOf(0x3142 /* EGL_RECORDABLE_ANDROID */, 1))
        attrs.add(EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs.toIntArray(), 0, configs, 0, 1, n, 0) || n[0] == 0)
            throw RuntimeException("no suitable EGL config (OpenGL ES 3.0 required)")
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) throw RuntimeException("eglCreateContext failed")
        surface = if (window != null) EGL14.eglCreateWindowSurface(display, configs[0], window, intArrayOf(EGL14.EGL_NONE), 0)
        else EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE) throw RuntimeException("EGL surface creation failed")
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw RuntimeException("eglMakeCurrent failed")
    }

    fun setPresentationTime(ns: Long) { EGLExt.eglPresentationTimeANDROID(display, surface, ns) }
    fun swap(): Boolean = EGL14.eglSwapBuffers(display, surface)

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY; context = EGL14.EGL_NO_CONTEXT; surface = EGL14.EGL_NO_SURFACE
    }
}

// =====================================================================================
//  Audio: decode each contributing clip's own audio track, mix them on one output timeline,
//  then re-encode the mix once to AAC. This only runs at export time (the live editor preview
//  stays silent) and holds the whole mixed PCM buffer in memory, which is fine for a typical
//  project but is a real limit for a very long one (roughly 10 MB of RAM per minute of output).
// =====================================================================================

/** Raw 16-bit PCM decoded from one file's first audio track, at that track's own sample rate/channel count. */
class Pcm(val data: ShortArray, val sampleRate: Int, val channels: Int)

object AudioDecode {
    /** Decodes the whole first audio track of [path]. Returns null if the file has no audio track at all,
     *  or if decoding fails — callers must treat either case as "this clip contributes no sound", not as
     *  a reason to fail the export. */
    fun decodeFile(path: String): Pcm? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            ex.setDataSource(path)
            var track = -1; var inFormat: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { track = i; inFormat = f; break }
            }
            if (track < 0 || inFormat == null) return null
            ex.selectTrack(track)
            var sampleRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inFormat, null, null, 0)
            codec.start()
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inEos = false; var outEos = false
            while (!outEos) {
                if (!inEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sz = ex.readSampleData(buf, 0)
                        if (sz < 0) { codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true }
                        else { codec.queueInputBuffer(inIdx, 0, sz, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    sampleRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (outIdx >= 0) {
                    if (info.size > 0) {
                        val ob = codec.getOutputBuffer(outIdx)!!
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val arr = ByteArray(info.size); ob.get(arr); out.write(arr)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                }
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty() || channels <= 0) return null
            val shorts = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            Pcm(shorts, sampleRate, channels)
        } catch (e: Exception) { Log.e("FlowX", "audio decode ($path): ${e.message}"); null }
        finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            try { ex.release() } catch (_: Exception) { }
        }
    }
}

object AudioMixer {
    /** One clip to place on the output timeline, starting at [startMs] for at most [maxLenMs] (the layer's
     *  length on the timeline). Reading starts [srcInMs] into the decoded source — that's the layer's
     *  mediaInMs, nonzero once its left edge has been trimmed — and runs for maxLenMs or whatever source
     *  is left after that offset, whichever is shorter. */
    class Clip(val pcm: Pcm, val startMs: Long, val maxLenMs: Long, val srcInMs: Long = 0L)

    /** Mixes [clips] into one interleaved 16-bit stereo buffer at [outRate] spanning [outDurationMs].
     *  Each source is linearly resampled to [outRate]; overlapping clips are summed and clamped
     *  (a simple additive mix — no loudness normalisation across clips). */
    fun mix(clips: List<Clip>, outRate: Int, outDurationMs: Long): ShortArray {
        val totalFrames = max(1L, outDurationMs * outRate / 1000L).toInt()
        return mixWindow(clips, outRate, 0L, totalFrames)
    }

    /** Mixes only output frames [startFrame, startFrame + frames) of the timeline: the same maths as [mix], so the
     *  live preview and the export are sample-identical. Returns interleaved 16-bit stereo. */
    fun mixWindow(clips: List<Clip>, outRate: Int, startFrame: Long, frames: Int): ShortArray {
        val acc = IntArray(frames * 2)
        val endFrame = startFrame + frames
        for (clip in clips) {
            val pcm = clip.pcm
            if (pcm.sampleRate <= 0) continue
            val srcCh = max(1, pcm.channels)
            val srcFrames = pcm.data.size / srcCh
            val srcInFrames = max(0L, clip.srcInMs * pcm.sampleRate / 1000L)
            val availFrames = srcFrames - srcInFrames
            if (availFrames <= 1) continue
            val wantFrames = clip.maxLenMs * pcm.sampleRate / 1000L
            val lenFrames = min(availFrames, wantFrames).toInt()
            if (lenFrames <= 1) continue
            val clipStart = clip.startMs * outRate / 1000L
            if (clipStart >= endFrame) continue
            val ratio = pcm.sampleRate.toDouble() / outRate
            var oi = max(0L, startFrame - clipStart)
            while (true) {
                val outFrame = clipStart + oi
                if (outFrame >= endFrame) break
                val srcPosF = srcInFrames + oi * ratio
                val srcIdx = srcPosF.toInt()
                if (srcIdx >= srcInFrames + lenFrames - 1) break
                val frac = srcPosF - srcIdx
                val o = (outFrame - startFrame).toInt() * 2
                for (c in 0 until 2) {
                    val sc = min(c, srcCh - 1)
                    val s0 = pcm.data[srcIdx * srcCh + sc].toInt()
                    val s1 = pcm.data[(srcIdx + 1) * srcCh + sc].toInt()
                    acc[o + c] += s0 + ((s1 - s0) * frac).toInt()
                }
                oi++
            }
        }
        val out = ShortArray(acc.size)
        for (i in acc.indices) out[i] = acc[i].coerceIn(-32768, 32767).toShort()
        return out
    }
}

object AudioEncode {
    /** Encodes 16-bit interleaved PCM to AAC-LC. Returns the encoder's final output format (what
     *  MediaMuxer.addTrack needs) and every encoded access unit with its own presentation time. */
    fun encode(pcm: ShortArray, sampleRate: Int, channels: Int): Pair<MediaFormat, List<Pair<ByteArray, MediaCodec.BufferInfo>>> {
        val mime = MediaFormat.MIMETYPE_AUDIO_AAC
        val format = MediaFormat.createAudioFormat(mime, sampleRate, channels)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        val codec = MediaCodec.createEncoderByType(mime)
        val bytesPerFrame = 2 * channels
        val bytes = ByteArray(pcm.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
        var inPos = 0
        var presentedUs = 0L
        var outFormat: MediaFormat = format
        val samples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        val info = MediaCodec.BufferInfo()
        var inEos = false; var outEos = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            while (!outEos) {
                if (!inEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val remain = bytes.size - inPos
                        var n = min(buf.capacity(), remain)
                        n -= n % bytesPerFrame
                        if (n <= 0) { codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true }
                        else {
                            buf.clear(); buf.put(bytes, inPos, n)
                            codec.queueInputBuffer(inIdx, 0, n, presentedUs, 0)
                            inPos += n
                            presentedUs += (n / bytesPerFrame) * 1_000_000L / sampleRate
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFormat = codec.outputFormat
                else if (outIdx >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val ob = codec.getOutputBuffer(outIdx)!!
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val arr = ByteArray(info.size); ob.get(arr)
                        val bi = MediaCodec.BufferInfo(); bi.set(0, arr.size, info.presentationTimeUs, info.flags)
                        samples.add(arr to bi)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) { }
            try { codec.release() } catch (_: Exception) { }
        }
        return outFormat to samples
    }
}

// =====================================================================================
//  Encoder pipeline: Compositor -> EGL window surface -> MediaCodec(H.264) -> MediaMuxer(MP4)
// =====================================================================================

class VideoExporter(
    private val ctx: Context, private val project: Project, private val w: Int, private val h: Int,
    private val fps: Int, private val bitrate: Int, private val out: File,
    private val onProgress: (Int, Int) -> Unit
) {
    @Volatile var cancelled = false

    private fun media(name: String): String = ProjectStore.mediaFile(ctx, project.id, name).absolutePath

    /** Decodes every unmuted video/audio layer's own audio and mixes it down to one 44.1kHz stereo
     *  track spanning the whole project. A layer that fails to decode (no audio track, corrupt file)
     *  is silently dropped from the mix — it still exports visually, just without sound. */
    private fun collectAudioClips(): List<AudioMixer.Clip> {
        val out = ArrayList<AudioMixer.Clip>()
        for (l in project.layers) {
            if (l.muted) continue
            if (l.type != "video" && l.type != "audio") continue
            val name = l.media ?: continue
            if (cancelled) break
            val pcm = AudioDecode.decodeFile(media(name)) ?: continue
            out.add(AudioMixer.Clip(pcm, l.start, l.end - l.start, l.mediaInMs))
        }
        return out
    }

    fun run() {
        // ---- audio: mixed and encoded fully up front, independently of the video loop below ----
        var audioFormat: MediaFormat? = null
        val audioSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        try {
            val clips = collectAudioClips()
            if (clips.isNotEmpty() && !cancelled) {
                val mixRate = 44_100
                val pcm = AudioMixer.mix(clips, mixRate, project.durationMs)
                val enc = AudioEncode.encode(pcm, mixRate, 2)
                audioFormat = enc.first
                audioSamples.addAll(enc.second)
            }
        } catch (e: Exception) { Log.e("FlowX", "audio export skipped: ${e.message}") }

        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        val format = MediaFormat.createVideoFormat(mime, w, h)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)

        val codec = MediaCodec.createEncoderByType(mime)
        var muxer: MediaMuxer? = null
        var egl: EglCore? = null
        var comp: Compositor? = null
        var inputSurface: Surface? = null
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        try {
            val caps = codec.codecInfo.getCapabilitiesForType(mime).videoCapabilities
            if (!caps.isSizeSupported(w, h))
                throw IllegalStateException("This device's H.264 encoder does not support ${w}x$h. Choose a lower resolution.")
            val br = caps.bitrateRange.clamp(bitrate)
            format.setInteger(MediaFormat.KEY_BIT_RATE, br)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (audioFormat != null) audioTrack = muxer!!.addTrack(audioFormat)

            egl = EglCore(inputSurface)
            comp = Compositor().also { it.initGl() }

            val total = max(1, ceil(project.durationMs * fps / 1000.0).toInt())
            val info = MediaCodec.BufferInfo()

            // the muxer may only be started once every track it will ever carry has been added
            fun maybeStart() {
                if (muxerStarted) return
                if (videoTrack < 0) return
                if (audioFormat != null && audioTrack < 0) return
                muxer!!.start(); muxerStarted = true
                for ((bytes, bi) in audioSamples) muxer!!.writeSampleData(audioTrack, ByteBuffer.wrap(bytes), bi)
            }

            fun drain(end: Boolean) {
                while (true) {
                    val idx = codec.dequeueOutputBuffer(info, 10_000)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!end) return else continue }
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        videoTrack = muxer!!.addTrack(codec.outputFormat); maybeStart()
                    } else if (idx >= 0) {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxerStarted) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer!!.writeSampleData(videoTrack, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }

            for (i in 0 until total) {
                if (cancelled) throw InterruptedException("cancelled")
                val t = (i * 1000L / fps).coerceAtMost(project.durationMs - 1)
                val scene = SceneBuilder.build(project, t, null, 1f) { media(it) }
                val target = comp.render(scene, w, h)
                comp.present(target, 0, w, h)
                egl.setPresentationTime(i * 1_000_000_000L / fps)
                egl.swap()
                drain(false)
                onProgress(i + 1, total)
            }
            codec.signalEndOfInputStream()
            drain(true)
        } finally {
            try { comp?.release() } catch (_: Exception) { }
            try { egl?.release() } catch (_: Exception) { }
            try { inputSurface?.release() } catch (_: Exception) { }
            try { codec.stop() } catch (_: Exception) { }
            try { codec.release() } catch (_: Exception) { }
            try { if (muxerStarted) muxer?.stop() } catch (_: Exception) { }
            try { muxer?.release() } catch (_: Exception) { }
        }
        if (cancelled) out.delete()
    }
}

/** Renders one frame with a throw-away GL context and returns it (top row first). */
fun captureFrame(ctx: Context, project: Project, tMs: Long, w: Int, h: Int): Bitmap {
    val egl = EglCore(null)
    val comp = Compositor()
    try {
        comp.initGl()
        val scene = SceneBuilder.build(project, tMs, null, 1f) { ProjectStore.mediaFile(ctx, project.id, it).absolutePath }
        val t = comp.render(scene, w, h)
        return comp.readPixels(t)
    } finally {
        try { comp.release() } catch (_: Exception) { }
        egl.release()
    }
}

// =====================================================================================
//  progress bar with moving highlight
// =====================================================================================

class FlowProgress(ctx: Context) : View(ctx) {
    var progress = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private var shine = 0f
    private var anim: ValueAnimator? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { shine = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = h / 2f
        p.shader = null; p.style = Paint.Style.FILL; p.color = 0xFF0E1429.toInt()
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        val fw = max(h, w * progress)
        c.save(); c.clipRect(0f, 0f, fw, h)
        p.color = Kf.ACCENT
        c.drawRoundRect(0f, 0f, fw, h, r, r, p)
        val sx = -w * 0.3f + (fw + w * 0.6f) * shine
        p.shader = LinearGradient(sx, 0f, sx + w * 0.3f, 0f, intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(0f, 0f, fw, h, r, r, p)
        p.shader = null
        c.restore()
    }
}

// =====================================================================================
//  EXPORT ACTIVITY
// =====================================================================================

class ExportActivity : Activity() {
    companion object { const val REQ_SAVE = 61 }

    private lateinit var project: Project
    private val ui = Handler(Looper.getMainLooper())

    private var res = 1080
    private var fps = 30
    private var bitrateIdx = 0 // 0 auto, 1 low, 2 medium, 3 high, 4 max, 5 custom
    private var customMbps = 10f
    private var captureMs = 0L

    private lateinit var caption: TextView
    private lateinit var sizeTv: TextView
    private lateinit var capSub: TextView
    private lateinit var customHost: LinearLayout
    private lateinit var bitrateRow1: ChipRow
    private lateinit var bitrateRow2: ChipRow
    private lateinit var overlay: FrameLayout
    private lateinit var progress: FlowProgress
    private lateinit var progTitle: TextView
    private lateinit var progSub: TextView

    private var exporter: VideoExporter? = null
    @Volatile private var busy = false
    private var pendingSave: Triple<File, String, String>? = null // file, mime, display name

    private fun dims(r: Int): IntArray {
        val t = Project("t", "t"); t.aspW = project.aspW; t.aspH = project.aspH; t.res = r
        return intArrayOf(t.width(), t.height())
    }

    private fun bitrateBps(): Int {
        val d = dims(res)
        val px = d[0].toDouble() * d[1]
        val muls = doubleArrayOf(0.16, 0.08, 0.12, 0.20, 0.30)
        var bps = if (bitrateIdx == 5) customMbps * 1e6 else px * fps * muls[bitrateIdx]
        if (bitrateIdx == 0) bps = Math.round(bps / 1e6) * 1e6
        return bps.coerceIn(1e6, 120e6).toInt()
    }

    private fun mbpsText(bps: Int): String {
        val m = bps / 1e6
        return if (abs1(m)) String.format(java.util.Locale.US, "%.0f", m) else String.format(java.util.Locale.US, "%.1f", m)
    }
    private fun abs1(m: Double) = Math.abs(m - Math.round(m)) < 0.05

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = intent.getStringExtra(EditorActivity.EXTRA_ID)?.let { ProjectStore.load(this, it) }
        if (p == null) { finish(); return }
        project = p
        EffectLib.init(applicationContext)
        ShapeLib.init(applicationContext)
        res = if (p.res in listOf(720, 1080, 2160)) p.res else 1080
        fps = if (p.fps in listOf(24, 30, 60)) p.fps else 30
        window.statusBarColor = Kf.BG2
        window.navigationBarColor = Kf.BG
        setContentView(buildUi())
        update()
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Kf.BG) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        val top = FrameLayout(this).apply { setBackgroundColor(Kf.BG2) }
        val back = iconBtn(this, Ic.BACK, 44, 11)
        back.setOnClickListener { onBackPressed() }
        top.addView(back, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(8) })
        val tcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        tcol.addView(label(this, "Export Project", 22f, Kf.ACCENT, true))
        tcol.addView(label(this, project.name, 14f, Kf.MUTED), matchWrap().apply { topMargin = dp(6) }.also { it.gravity = Gravity.CENTER_HORIZONTAL })
        top.addView(tcol, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        col.addView(top, lp(-1, dp(84)))

        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(20)) }
        sv.addView(body)
        col.addView(sv, lp(-1, 0, 1f))

        body.addView(label(this, "Video Output Format", 24f, Color.WHITE, true))

        body.addView(label(this, "Resolution", 16f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(20) })
        val resVals = listOf(720, 1080, 2160)
        body.addView(ChipRow(this, listOf("720p", "1080p", "4K"), max(0, resVals.indexOf(res))) { res = resVals[it]; update() },
            matchWrap().apply { topMargin = dp(10) })

        body.addView(label(this, "Frame Rate (FPS)", 16f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(20) })
        val fpsVals = listOf(24, 30, 60)
        body.addView(ChipRow(this, listOf("24 FPS", "30 FPS", "60 FPS"), max(0, fpsVals.indexOf(fps))) { fps = fpsVals[it]; update() },
            matchWrap().apply { topMargin = dp(10) })

        body.addView(label(this, "Bitrate", 16f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(20) })
        bitrateRow1 = ChipRow(this, listOf("Auto", "Low", "Medium"), 0) { bitrateIdx = it; bitrateRow2.selected = -1; update() }
        bitrateRow2 = ChipRow(this, listOf("High", "Max", "Custom"), -1) { bitrateIdx = 3 + it; bitrateRow1.selected = -1; update() }
        body.addView(bitrateRow1, matchWrap().apply { topMargin = dp(10) })
        body.addView(bitrateRow2, matchWrap().apply { topMargin = dp(8) })
        caption = label(this, "", 14f, Kf.MUTED)
        body.addView(caption, matchWrap().apply { topMargin = dp(12); leftMargin = dp(4) })

        customHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val rs = RulerSlider(this).apply {
            min = 1f; max = 120f; step = 0.5f; span = 30f; tickEvery = 5f; decimals = 1; suffix = " Mbps"; value = customMbps
            background = rounded(Kf.CARD, 14f)
        }
        rs.onChange = { customMbps = it; update() }
        customHost.addView(rs, lp(-1, dp(64)).apply { topMargin = dp(8) })
        body.addView(customHost, matchWrap())

        val sizeCard = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 22f, Kf.STROKE); setPadding(dp(20), dp(18), dp(18), dp(18))
        }
        val st = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        st.addView(label(this, "Estimated File Size", 14f, Kf.MUTED))
        sizeTv = label(this, "", 30f, Color.WHITE, true)
        st.addView(sizeTv, matchWrap().apply { topMargin = dp(6) })
        sizeCard.addView(st, lp(0, -2, 1f))
        sizeCard.addView(IconView(this, Ic.DOWNLOAD, Kf.ACCENT).apply { setPadding(dp(14), dp(14), dp(14), dp(14)); background = rounded(0xFF2A3566.toInt(), 16f) }, lp(dp(56), dp(56)))
        body.addView(sizeCard, matchWrap().apply { topMargin = dp(26) })

        val cap = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 22f, Kf.STROKE); setPadding(dp(16), dp(16), dp(16), dp(16)); pressable(0.98f)
        }
        cap.addView(IconView(this, Ic.CAMERA, Kf.ACCENT).apply { setPadding(dp(14), dp(14), dp(14), dp(14)); background = rounded(0xFF2A3566.toInt(), 16f) }, lp(dp(58), dp(58)))
        val ct = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ct.addView(label(this, "Capture Frame (PNG)", 18f, Color.WHITE, true))
        capSub = label(this, "", 14f, Kf.MUTED)
        ct.addView(capSub, matchWrap().apply { topMargin = dp(6) })
        cap.addView(ct, lp(0, -2, 1f).apply { leftMargin = dp(16) })
        cap.setOnClickListener { captureNow() }
        body.addView(cap, matchWrap().apply { topMargin = dp(14) })

        val fr = RulerSlider(this).apply {
            min = 0f; max = max(0.1f, project.durationMs / 1000f); step = 0.01f; span = 4f; tickEvery = 1f; decimals = 2; suffix = " s"; value = 0f
            background = rounded(Kf.CARD, 14f)
        }
        fr.onChange = { captureMs = (it * 1000f).roundToInt().toLong().coerceIn(0L, project.durationMs - 1); update() }
        body.addView(fr, lp(-1, dp(64)).apply { topMargin = dp(8) })

        val bar = LinearLayout(this).apply { setPadding(dp(16), dp(10), dp(16), dp(14)); setBackgroundColor(Kf.BG) }
        bar.addView(kfButton(this, "Cancel", false).apply { setOnClickListener { onBackPressed() } }, lp(0, dp(58), 1f).apply { rightMargin = dp(7) })
        bar.addView(kfButton(this, "Export Project").apply { setOnClickListener { startExport() } }, lp(0, dp(62), 1f).apply { leftMargin = dp(7) })
        col.addView(bar, lp(-1, -2))

        // progress overlay
        overlay = FrameLayout(this).apply { setBackgroundColor(0xCC050813.toInt()); visibility = View.GONE; isClickable = true }
        val pc = dialogCard(this)
        progTitle = label(this, "Exporting…", 22f, Kf.ACCENT, true)
        progSub = label(this, "", 14f, Kf.MUTED)
        progress = FlowProgress(this)
        pc.addView(progTitle)
        pc.addView(progress, lp(-1, dp(14)).apply { topMargin = dp(18) })
        pc.addView(progSub, matchWrap().apply { topMargin = dp(12) })
        pc.addView(kfButton(this, "Cancel", false).apply { setOnClickListener { exporter?.cancelled = true; progSub.text = "Cancelling…" } },
            matchWrap().apply { topMargin = dp(18) })
        overlay.addView(pc, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(24), 0, dp(24), 0) })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        // intro animation
        for (i in 0 until body.childCount) {
            val v = body.getChildAt(i)
            v.alpha = 0f; v.translationY = dpf(22f)
            v.animate().alpha(1f).translationY(0f).setStartDelay(i * 45L).setDuration(380).setInterpolator(DecelerateInterpolator(2f)).start()
        }
        return root
    }

    private fun update() {
        val d = dims(res)
        val bps = bitrateBps()
        caption.text = "The encoder will use ${mbpsText(bps)} Mbps."
        customHost.visibility = if (bitrateIdx == 5) View.VISIBLE else View.GONE
        val bytes = bps / 8.0 * (project.durationMs / 1000.0) * 1.005
        sizeTv.text = String.format(java.util.Locale.US, "~%.2f MB", bytes / 1e6)
        val cs = captureMs / 1000
        capSub.text = String.format(java.util.Locale.US, "Frame at %d:%02d.%02d · %d×%d", cs / 60, cs % 60, (captureMs % 1000) / 10, d[0], d[1])
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (DialogStack.closeTop(this)) return
        if (busy) { exporter?.cancelled = true; return }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun showOverlay(title: String) {
        progTitle.text = title; progress.progress = 0f; progSub.text = ""
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(220).start()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun hideOverlay() {
        overlay.animate().alpha(0f).setDuration(200).withEndAction { overlay.visibility = View.GONE }.start()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun safeName(): String = project.name.replace(Regex("[^A-Za-z0-9 _.-]"), "_").trim().ifEmpty { "FlowX" }

    private fun startExport() {
        if (busy) return
        busy = true
        val d = dims(res)
        val bps = bitrateBps()
        val out = File(cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val ex = VideoExporter(this, project, d[0], d[1], fps, bps, out) { done, total ->
            if (done % 2 == 0 || done == total) ui.post {
                progress.progress = done.toFloat() / total
                progSub.text = "Frame $done of $total · ${(100f * done / total).roundToInt()}%"
            }
        }
        exporter = ex
        showOverlay("Exporting ${d[0]}×${d[1]} @ $fps fps")
        Thread {
            var err: String? = null
            try { ex.run() } catch (e: InterruptedException) { err = "cancelled" } catch (e: Throwable) {
                Log.e("FlowX", "export failed", e); err = e.message ?: e.javaClass.simpleName
            }
            ui.post {
                busy = false
                if (err == null && !ex.cancelled) {
                    progTitle.text = "Saving…"
                    saveToUserStorage(out, "video/mp4", safeName() + ".mp4", true)
                } else {
                    out.delete(); hideOverlay()
                    if (err != "cancelled") showMessage("Export failed", err ?: "unknown error") else toast(this, "Export cancelled")
                }
            }
        }.start()
    }

    private fun captureNow() {
        if (busy) return
        busy = true
        val d = dims(res)
        showOverlay("Capturing frame")
        val t = captureMs
        Thread {
            var err: String? = null
            val f = File(cacheDir, "frame_${System.currentTimeMillis()}.png")
            try {
                val bmp = captureFrame(this, project, t, d[0], d[1])
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            } catch (e: Throwable) { Log.e("FlowX", "capture failed", e); err = e.message ?: e.javaClass.simpleName }
            ui.post {
                busy = false
                if (err == null) saveToUserStorage(f, "image/png", safeName() + "_" + t + "ms.png", false)
                else { hideOverlay(); showMessage("Capture failed", err ?: "unknown error") }
            }
        }.start()
    }

    // ---- saving

    private fun saveToUserStorage(src: File, mime: String, name: String, video: Boolean) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val cv = ContentValues()
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime)
                val dir = (if (video) "Movies" else "Pictures") + "/FlowX"
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1)
                val coll = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = contentResolver.insert(coll, cv) ?: throw IllegalStateException("MediaStore insert failed")
                contentResolver.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
                cv.clear(); cv.put(MediaStore.MediaColumns.IS_PENDING, 0)
                contentResolver.update(uri, cv, null, null)
                src.delete()
                hideOverlay()
                showMessage(if (video) "Export finished" else "Frame saved", "Saved to $dir/$name")
            } catch (e: Exception) { hideOverlay(); showMessage("Saving failed", e.message ?: "unknown error") }
        } else {
            // Android 8-9: let the user pick the destination (no storage permission needed)
            pendingSave = Triple(src, mime, name)
            hideOverlay()
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, name), REQ_SAVE)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE) return
        val ps = pendingSave ?: return
        pendingSave = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) { ps.first.delete(); toast(this, "Not saved"); return }
        try {
            contentResolver.openOutputStream(uri)!!.use { o -> ps.first.inputStream().use { it.copyTo(o) } }
            ps.first.delete()
            showMessage("Saved", ps.third)
        } catch (e: Exception) { showMessage("Saving failed", e.message ?: "unknown error") }
    }

    private fun showMessage(title: String, msg: String) {
        val card = dialogCard(this)
        card.addView(label(this, title, 22f, Kf.ACCENT, true))
        card.addView(label(this, msg, 14f, Kf.TEXT), matchWrap().apply { topMargin = dp(10) })
        var dlg: KfDialog? = null
        card.addView(kfButton(this, "OK").apply { setOnClickListener { dlg?.close() } }, matchWrap().apply { topMargin = dp(18) })
        dlg = KfDialog(this, card).also { it.show() }
    }
}
