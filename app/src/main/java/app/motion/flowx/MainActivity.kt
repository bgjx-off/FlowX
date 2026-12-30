package app.motion.flowx

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// =====================================================================================
//  THEME + SMALL UI HELPERS
// =====================================================================================

object Kf {
    val BG = 0xFF0A0F1E.toInt()
    val BG2 = 0xFF101838.toInt()
    val CARD = 0xFF141B33.toInt()
    val CARD2 = 0xFF1C2547.toInt()
    val STROKE = 0xFF263056.toInt()
    val ACCENT = 0xFF3B82F6.toInt()
    val ACCENT_D = 0xFF1D4ED8.toInt()
    val ON_ACCENT = 0xFF06101F.toInt()
    val TEXT = 0xFFEAEFFF.toInt()
    val MUTED = 0xFF8B95BC.toInt()
    val DANGER = 0xFFEF4444.toInt()
    val ORANGE = 0xFFFFA726.toInt()
    val MONO: Typeface = Typeface.MONOSPACE
}

fun dp(v: Float): Int = (v * Resources.getSystem().displayMetrics.density + 0.5f).toInt()
fun dp(v: Int): Int = dp(v.toFloat())
fun dpf(v: Float): Float = v * Resources.getSystem().displayMetrics.density
fun spf(v: Float): Float = v * Resources.getSystem().displayMetrics.scaledDensity

fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

fun rounded(fill: Int, radiusDp: Float, stroke: Int = 0, strokeDp: Float = 1f): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dpf(radiusDp)
        if (stroke != 0) setStroke(max(1, dp(strokeDp)), stroke)
    }

/** Bevelled button background (face + darker lip) like the reference screenshots. */
fun chunky(face: Int, lip: Int, radiusDp: Float, lipDp: Float = 4f): LayerDrawable {
    val l = LayerDrawable(arrayOf(rounded(lip, radiusDp), rounded(face, radiusDp)))
    l.setLayerInset(1, 0, 0, 0, dp(lipDp))
    return l
}

fun View.pressable(scale: Float = 0.93f): View {
    setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                v.animate().scaleX(scale).scaleY(scale).setDuration(90)
                    .setInterpolator(DecelerateInterpolator()).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(300)
                    .setInterpolator(OvershootInterpolator(3.2f)).start()
        }
        false
    }
    return this
}

fun label(ctx: Context, text: CharSequence, sp: Float = 14f, color: Int = Kf.TEXT, bold: Boolean = false): TextView =
    TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

fun kfButton(ctx: Context, text: String, filled: Boolean = true, color: Int = Kf.ACCENT): TextView =
    TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(if (filled) Kf.ON_ACCENT else Kf.MUTED)
        background = if (filled) chunky(color, Kf.ACCENT_D, 16f) else rounded(Kf.CARD2, 16f, Kf.STROKE)
        setPadding(dp(18), dp(14), dp(18), dp(if (filled) 18 else 14))
        pressable()
    }

fun matchWrap(): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)

// =====================================================================================
//  ICONS (drawn, no resources) – 24 unit grid
// =====================================================================================

object Ic {
    const val BACK = 0; const val CLOSE = 1; const val PLAY = 2; const val PAUSE = 3
    const val SKIP_PREV = 4; const val SKIP_NEXT = 5; const val UNDO = 6; const val REDO = 7
    const val GEAR = 8; const val GRID = 9; const val DIAMOND = 10; const val DIAMOND_FILLED = 11
    const val PLUS = 12; const val EYE = 13; const val EYE_OFF = 14; const val TRASH = 15
    const val COPY = 16; const val TEXT = 17; const val MEDIA = 18; const val SOLID = 19
    const val SHAPE = 20; const val ADJUST = 21; const val CHECK = 22; const val EXPORT = 23
    const val CAMERA = 24; const val CHEV_DOWN = 25; const val CHEV_UP = 26; const val FLIP = 27
    const val RESET = 28; const val GRID_VIEW = 29; const val LIST_VIEW = 30; const val DOTS = 31
    const val SEARCH = 32; const val FX = 33; const val DOWNLOAD = 34
    const val CUT_L = 35; const val CUT = 36; const val CUT_R = 37; const val MOVE = 38
    const val EDIT = 39; const val BLEND = 40; const val FIT = 41; const val FILL = 42; const val AUDIO = 43
    const val LAYERS = 44; const val BOOKMARK = 45; const val PASTE = 46; const val LINK = 47; const val GRAPH = 48
    const val NULL = 49; const val FOLDER = 50; const val SWAP = 51
}

/**
 * Icons are rasterised once by a software canvas at their real pixel size and then blitted 1:1.
 * Drawing the 24 unit paths straight onto a scaled hardware canvas lets the GPU path cache rasterise them
 * small and stretch the texture (Android 8.1 and older), which is what made them blurry.
 */
private val iconCache = LruCache<String, Bitmap>(192)
private val iconBlit = Paint()

fun drawIcon(c: Canvas, kind: Int, size: Float, color: Int, p: Paint) {
    val px = Math.round(size)
    if (px <= 0) return
    val key = "$kind:$px:$color"
    val bmp = iconCache.get(key) ?: Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
        renderIcon(Canvas(it), kind, px.toFloat(), color, p)
        iconCache.put(key, it)
    }
    c.drawBitmap(bmp, null, RectF(0f, 0f, px.toFloat(), px.toFloat()), iconBlit)
}

private fun renderIcon(c: Canvas, kind: Int, size: Float, color: Int, p: Paint) {
    c.save()
    val s = size / 24f
    c.scale(s, s)
    p.reset()
    p.isAntiAlias = true
    p.isDither = false
    p.color = color
    p.style = Paint.Style.STROKE
    p.strokeWidth = 2.8f // bold line weight
    p.strokeCap = Paint.Cap.ROUND
    p.strokeJoin = Paint.Join.ROUND
    // rounded corners on every polyline / polygon (radius in 24 unit grid space); the star keeps tighter tips
    p.pathEffect = CornerPathEffect(if (kind == Ic.FX) 1.2f else 2.2f)
    fun ln(a: Float, b: Float, x: Float, y: Float) = c.drawLine(a, b, x, y, p)
    fun poly(close: Boolean, vararg pts: Float) {
        val path = Path()
        path.moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) { path.lineTo(pts[i], pts[i + 1]); i += 2 }
        if (close) path.close()
        c.drawPath(path, p)
    }
    when (kind) {
        Ic.BACK -> poly(false, 15f, 5f, 8f, 12f, 15f, 19f)
        Ic.LAYERS -> { poly(true, 12f, 3.5f, 21f, 8.5f, 12f, 13.5f, 3f, 8.5f); poly(false, 3f, 12.5f, 12f, 17.5f, 21f, 12.5f); poly(false, 3f, 16f, 12f, 21f, 21f, 16f) }
        Ic.BOOKMARK -> poly(true, 6f, 4f, 18f, 4f, 18f, 20f, 12f, 15.5f, 6f, 20f)
        Ic.PASTE -> { c.drawRoundRect(RectF(5f, 5f, 19f, 21f), 2.5f, 2.5f, p); c.drawRoundRect(RectF(9f, 3f, 15f, 7f), 1f, 1f, p) }
        Ic.LINK -> { c.drawRoundRect(RectF(3.5f, 3.5f, 11.5f, 11.5f), 2f, 2f, p); c.drawRoundRect(RectF(12.5f, 12.5f, 20.5f, 20.5f), 2f, 2f, p); poly(false, 11.5f, 7.5f, 16.5f, 7.5f, 16.5f, 12.5f) }
        Ic.GRAPH -> { poly(false, 4f, 4f, 4f, 20f, 20f, 20f); val g = Path(); g.moveTo(6f, 17f); g.cubicTo(13f, 17f, 11f, 6f, 19f, 6f); c.drawPath(g, p) }
        Ic.NULL -> { poly(false, 4f, 9f, 4f, 4f, 9f, 4f); poly(false, 15f, 4f, 20f, 4f, 20f, 9f); poly(false, 20f, 15f, 20f, 20f, 15f, 20f); poly(false, 9f, 20f, 4f, 20f, 4f, 15f); ln(12f, 9f, 12f, 15f); ln(9f, 12f, 15f, 12f) }
        Ic.FOLDER -> poly(true, 3.5f, 5.5f, 10f, 5.5f, 12f, 8f, 20.5f, 8f, 20.5f, 19f, 3.5f, 19f)
        Ic.SWAP -> { poly(false, 8f, 4f, 4f, 8f, 8f, 12f); ln(4f, 8f, 20f, 8f); poly(false, 16f, 12f, 20f, 16f, 16f, 20f); ln(4f, 16f, 20f, 16f) }
        Ic.CLOSE -> { ln(6f, 6f, 18f, 18f); ln(18f, 6f, 6f, 18f) }
        Ic.PLAY -> { p.style = Paint.Style.FILL_AND_STROKE; p.strokeWidth = 1.5f; poly(true, 8f, 5f, 19f, 12f, 8f, 19f) }
        Ic.PAUSE -> { p.style = Paint.Style.FILL; c.drawRoundRect(RectF(6f, 5f, 10.5f, 19f), 2.2f, 2.2f, p); c.drawRoundRect(RectF(13.5f, 5f, 18f, 19f), 2.2f, 2.2f, p) }
        Ic.SKIP_PREV -> {
            val f = p.style; p.style = Paint.Style.FILL_AND_STROKE; p.strokeWidth = 1.2f
            c.drawRoundRect(RectF(5.4f, 5f, 7.2f, 19f), 0.9f, 0.9f, p)
            poly(true, 18f, 5f, 18f, 19f, 9f, 12f)
            p.style = f
        }
        Ic.SKIP_NEXT -> {
            val f = p.style; p.style = Paint.Style.FILL_AND_STROKE; p.strokeWidth = 1.2f
            c.drawRoundRect(RectF(16.8f, 5f, 18.6f, 19f), 0.9f, 0.9f, p)
            poly(true, 6f, 5f, 6f, 19f, 15f, 12f)
            p.style = f
        }
        Ic.UNDO, Ic.REDO -> {
            if (kind == Ic.REDO) c.scale(-1f, 1f, 12f, 12f)
            val path = Path()
            path.moveTo(5f, 10f); path.cubicTo(9f, 5f, 19f, 6f, 19f, 14f); path.cubicTo(19f, 18f, 16f, 20f, 12f, 20f)
            c.drawPath(path, p)
            poly(false, 5f, 4.5f, 5f, 10f, 10.5f, 10f)
        }
        Ic.GEAR -> {
            c.drawCircle(12f, 12f, 3f, p); c.drawCircle(12f, 12f, 7f, p)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val cs = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
                ln(12f + cs * 7f, 12f + sn * 7f, 12f + cs * 9.6f, 12f + sn * 9.6f)
            }
        }
        Ic.GRID -> { ln(9f, 4f, 9f, 20f); ln(15f, 4f, 15f, 20f); ln(4f, 9f, 20f, 9f); ln(4f, 15f, 20f, 15f) }
        Ic.DIAMOND -> poly(true, 12f, 4f, 20f, 12f, 12f, 20f, 4f, 12f)
        Ic.DIAMOND_FILLED -> { p.style = Paint.Style.FILL_AND_STROKE; poly(true, 12f, 4f, 20f, 12f, 12f, 20f, 4f, 12f) }
        Ic.PLUS -> { ln(12f, 5f, 12f, 19f); ln(5f, 12f, 19f, 12f) }
        Ic.EYE, Ic.EYE_OFF -> {
            val path = Path()
            path.moveTo(2.5f, 12f); path.quadTo(12f, 3f, 21.5f, 12f); path.quadTo(12f, 21f, 2.5f, 12f)
            c.drawPath(path, p)
            val f = p.style; p.style = Paint.Style.FILL; c.drawCircle(12f, 12f, 2.8f, p); p.style = f
            if (kind == Ic.EYE_OFF) ln(4f, 20f, 20f, 4f)
        }
        Ic.TRASH -> {
            ln(4f, 7f, 20f, 7f); poly(false, 9f, 7f, 9f, 4f, 15f, 4f, 15f, 7f)
            poly(false, 6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f); ln(10f, 11f, 10f, 16f); ln(14f, 11f, 14f, 16f)
        }
        Ic.COPY -> { c.drawRoundRect(RectF(8.5f, 8.5f, 19.5f, 19.5f), 2.5f, 2.5f, p); poly(false, 15.5f, 5.5f, 5.5f, 5.5f, 5.5f, 15.5f) }
        Ic.TEXT -> { ln(6f, 6f, 18f, 6f); ln(12f, 6f, 12f, 19f); ln(9f, 19f, 15f, 19f) }
        Ic.MEDIA -> {
            c.drawRoundRect(RectF(3.5f, 4.5f, 20.5f, 19.5f), 4f, 4f, p)
            poly(false, 4f, 17f, 9f, 11.5f, 13f, 15.5f, 15.5f, 13f, 20f, 18f)
            val f = p.style; p.style = Paint.Style.FILL; c.drawCircle(15.5f, 8.8f, 1.5f, p); p.style = f
        }
        Ic.SOLID -> {
            c.drawRoundRect(RectF(4f, 4f, 20f, 20f), 4f, 4f, p)
            c.save(); c.clipRect(4f, 4f, 20f, 20f)
            ln(0f, 16f, 8f, 8f); ln(4f, 22f, 22f, 4f); ln(12f, 26f, 26f, 12f)
            ln(-4f, 12f, 12f, -4f)
            c.restore()
        }
        Ic.SHAPE -> { c.drawCircle(8.5f, 15f, 4.5f, p); poly(true, 14f, 18f, 20f, 18f, 17f, 7f) }
        Ic.ADJUST -> {
            c.drawCircle(12f, 12f, 8f, p)
            val f = p.style; p.style = Paint.Style.FILL
            c.drawArc(RectF(4f, 4f, 20f, 20f), 90f, 180f, true, p); p.style = f
        }
        Ic.CHECK -> poly(false, 5f, 12.5f, 10f, 17.5f, 19f, 7f)
        Ic.EXPORT -> { ln(12f, 15f, 12f, 4.5f); poly(false, 7f, 9.5f, 12f, 4.5f, 17f, 9.5f); ln(5f, 19.5f, 19f, 19.5f) }
        Ic.DOWNLOAD -> { ln(12f, 4f, 12f, 14.5f); poly(false, 7f, 10f, 12f, 15f, 17f, 10f); ln(5f, 19.5f, 19f, 19.5f) }
        Ic.CAMERA -> {
            c.drawRoundRect(RectF(3.5f, 7.5f, 20.5f, 19.5f), 4f, 4f, p)
            poly(false, 8.5f, 7.5f, 10f, 4.5f, 14f, 4.5f, 15.5f, 7.5f)
            c.drawCircle(12f, 13.5f, 3.4f, p)
        }
        Ic.CHEV_DOWN -> poly(false, 6f, 9f, 12f, 15f, 18f, 9f)
        Ic.CHEV_UP -> poly(false, 6f, 15f, 12f, 9f, 18f, 15f)
        Ic.FLIP -> { ln(5f, 9f, 19f, 9f); poly(false, 15f, 5f, 19f, 9f, 15f, 13f); ln(19f, 16f, 5f, 16f); poly(false, 9f, 12f, 5f, 16f, 9f, 20f) }
        Ic.RESET -> { c.drawArc(RectF(5f, 5f, 19f, 19f), -60f, 290f, false, p); poly(false, 17f, 2.5f, 17.8f, 6.8f, 13.5f, 7.4f) }
        Ic.GRID_VIEW -> {
            c.drawRoundRect(RectF(4f, 4f, 10.5f, 10.5f), 1.5f, 1.5f, p); c.drawRoundRect(RectF(13.5f, 4f, 20f, 10.5f), 1.5f, 1.5f, p)
            c.drawRoundRect(RectF(4f, 13.5f, 10.5f, 20f), 1.5f, 1.5f, p); c.drawRoundRect(RectF(13.5f, 13.5f, 20f, 20f), 1.5f, 1.5f, p)
        }
        Ic.LIST_VIEW -> { ln(5f, 7f, 19f, 7f); ln(5f, 12f, 19f, 12f); ln(5f, 17f, 19f, 17f) }
        Ic.DOTS -> { p.style = Paint.Style.FILL; c.drawCircle(12f, 5.5f, 1.8f, p); c.drawCircle(12f, 12f, 1.8f, p); c.drawCircle(12f, 18.5f, 1.8f, p) }
        Ic.SEARCH -> { c.drawCircle(10.5f, 10.5f, 6f, p); ln(15f, 15f, 20f, 20f) }
        Ic.CUT_L -> { ln(7f, 5f, 7f, 19f); p.style = Paint.Style.FILL; c.drawRoundRect(RectF(10.5f, 7.5f, 19f, 16.5f), 1.5f, 1.5f, p) }
        Ic.CUT_R -> { ln(17f, 5f, 17f, 19f); p.style = Paint.Style.FILL; c.drawRoundRect(RectF(5f, 7.5f, 13.5f, 16.5f), 1.5f, 1.5f, p) }
        Ic.CUT -> { ln(9f, 5f, 9f, 19f); ln(15f, 5f, 15f, 19f) }
        Ic.MOVE -> {
            ln(12f, 4f, 12f, 20f); ln(4f, 12f, 20f, 12f)
            poly(false, 9f, 7f, 12f, 4f, 15f, 7f); poly(false, 9f, 17f, 12f, 20f, 15f, 17f)
            poly(false, 7f, 9f, 4f, 12f, 7f, 15f); poly(false, 17f, 9f, 20f, 12f, 17f, 15f)
        }
        Ic.EDIT -> { poly(true, 4f, 20f, 5f, 15f, 16f, 4f, 20f, 8f, 9f, 19f); ln(13.5f, 6.5f, 17.5f, 10.5f) }
        Ic.BLEND -> { c.drawCircle(9f, 12f, 6f, p); c.drawCircle(15f, 12f, 6f, p) }
        Ic.FIT -> {
            poly(false, 4f, 9f, 4f, 4f, 9f, 4f); poly(false, 15f, 4f, 20f, 4f, 20f, 9f)
            poly(false, 20f, 15f, 20f, 20f, 15f, 20f); poly(false, 9f, 20f, 4f, 20f, 4f, 15f)
            c.drawRoundRect(RectF(9f, 9f, 15f, 15f), 1.5f, 1.5f, p)
        }
        Ic.FILL -> { c.drawRoundRect(RectF(4f, 6f, 20f, 18f), 3f, 3f, p); ln(8f, 10f, 16f, 10f); ln(8f, 14f, 16f, 14f) }
        Ic.AUDIO -> { ln(4.5f, 10f, 4.5f, 14f); ln(8.25f, 7f, 8.25f, 17f); ln(12f, 4f, 12f, 20f); ln(15.75f, 8f, 15.75f, 16f); ln(19.5f, 10.5f, 19.5f, 13.5f) }
        Ic.FX -> { poly(true, 12f, 3.5f, 14.2f, 9.8f, 20.5f, 12f, 14.2f, 14.2f, 12f, 20.5f, 9.8f, 14.2f, 3.5f, 12f, 9.8f, 9.8f) }
    }
    c.restore()
}

class IconView(ctx: Context, var kind: Int, var tint: Int = Kf.TEXT) : View(ctx) {
    private val paint = Paint()
    fun set(k: Int, t: Int = tint) { kind = k; tint = t; invalidate() }
    override fun onDraw(c: Canvas) {
        val aw = width - paddingLeft - paddingRight
        val ah = height - paddingTop - paddingBottom
        val s = min(aw, ah).toFloat()
        if (s <= 0f) return
        c.save()
        // whole-pixel origin so straight edges don't land between pixels
        c.translate(Math.round(paddingLeft + (aw - s) / 2f).toFloat(), Math.round(paddingTop + (ah - s) / 2f).toFloat())
        drawIcon(c, kind, s, tint, paint)
        c.restore()
    }
}

/** Gives the first focus to the screen instead of its first text box. */
fun noAutoKeyboard(a: Activity) {
    a.findViewById<View>(android.R.id.content).apply { isFocusableInTouchMode = true; requestFocus() }
}

fun iconBtn(ctx: Context, kind: Int, sizeDp: Int = 44, padDp: Int = 11, tint: Int = Kf.TEXT): IconView =
    IconView(ctx, kind, tint).apply {
        setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        pressable(0.86f)
    }

// =====================================================================================
//  DIALOG with enter/exit animation
// =====================================================================================

/**
 * Tracks every open KfDialog per Activity so the back button always closes the topmost
 * popup instead of falling through to the Activity (which used to exit the app to the
 * Home screen when a dialog's own back handling didn't catch the key — e.g. a dialog
 * opened from inside another dialog, or a stale/garbage-collected local `dlg` reference).
 * Activities should call `DialogStack.closeTop(this)` first thing in onBackPressed().
 */
object DialogStack {
    private val stacks = HashMap<Activity, ArrayDeque<KfDialog>>()

    fun push(act: Activity, d: KfDialog) { stacks.getOrPut(act) { ArrayDeque() }.addLast(d) }

    fun pop(act: Activity, d: KfDialog) { stacks[act]?.remove(d) }

    /** Closes the topmost still-showing dialog for this Activity, if any. Returns true if it handled the back press. */
    fun closeTop(act: Activity): Boolean {
        val st = stacks[act] ?: return false
        while (st.isNotEmpty()) {
            val d = st.last()
            if (d.isShowing) { d.close(); return true }
            st.removeLast()
        }
        return false
    }

    fun hasOpen(act: Activity): Boolean = stacks[act]?.any { it.isShowing } == true
}

class KfDialog(private val act: Activity, private val content: View, private val sheet: Boolean = false) :
    android.app.Dialog(act) {
    private var closing = false

    init { requestWindowFeature(Window.FEATURE_NO_TITLE) }

    override fun show() {
        super.show()
        DialogStack.push(act, this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = FrameLayout(act)
        host.setPadding(dp(14), dp(14), dp(14), dp(14))
        host.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            if (sheet) Gravity.BOTTOM else Gravity.CENTER))
        setContentView(host)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setDimAmount(0.62f)
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        // the dialog itself takes the first focus, so no text box opens the keyboard until it is tapped
        host.isFocusableInTouchMode = true
        host.setOnClickListener { close() }
        content.isClickable = true
    }

    override fun onStart() {
        super.onStart()
        content.alpha = 0f
        if (sheet) {
            content.translationY = dpf(120f)
            content.animate().alpha(1f).translationY(0f).setDuration(320)
                .setInterpolator(DecelerateInterpolator(2.2f)).start()
        } else {
            content.scaleX = 0.86f; content.scaleY = 0.86f
            content.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(300)
                .setInterpolator(OvershootInterpolator(1.4f)).start()
        }
    }

    private fun realDismiss() { DialogStack.pop(act, this); super.dismiss() }

    fun close() {
        if (closing) return
        closing = true
        val a = content.animate().alpha(0f).setDuration(170).setInterpolator(DecelerateInterpolator())
        if (sheet) a.translationY(dpf(90f)) else a.scaleX(0.92f).scaleY(0.92f)
        a.withEndAction { realDismiss() }.start()
    }

    override fun dismiss() { close() }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { close() }
}

fun dialogCard(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(Kf.CARD, 26f, Kf.STROKE)
    setPadding(dp(20), dp(20), dp(20), dp(18))
}

// =====================================================================================
//  CHIP ROW, ASPECT CHIP, RULER SLIDER
// =====================================================================================

class ChipRow(ctx: Context, private val labels: List<String>, initial: Int, private val onSelect: (Int) -> Unit) :
    LinearLayout(ctx) {
    private val chips = ArrayList<TextView>()
    var selected: Int = initial
        set(v) { field = v; refresh(true) }

    init {
        orientation = HORIZONTAL
        labels.forEachIndexed { i, l ->
            val c = TextView(ctx).apply {
                text = l
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(13), dp(6), dp(13))
                pressable(0.95f)
            }
            c.setOnClickListener { if (selected != i) { selected = i; onSelect(i) } }
            chips.add(c)
            addView(c, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        refresh(false)
    }

    private fun refresh(animate: Boolean) {
        chips.forEachIndexed { i, c ->
            val on = i == selected
            c.setTextColor(if (on) Kf.ON_ACCENT else Kf.TEXT)
            c.background = rounded(if (on) Kf.ACCENT else Kf.CARD2, 14f)
            if (animate && on) {
                c.scaleX = 0.9f; c.scaleY = 0.9f
                c.animate().scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(OvershootInterpolator(3f)).start()
            }
        }
    }
}

class AspectChip(ctx: Context, val aw: Int, val ah: Int, private val caption: String) : View(ctx) {
    var on = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { pressable(0.94f) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = dpf(14f)
        p.style = Paint.Style.FILL
        p.color = if (on) 0xFF1B2D5C.toInt() else Kf.CARD2
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        if (on) {
            p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2f); p.color = Kf.ACCENT
            c.drawRoundRect(dpf(1f), dpf(1f), w - dpf(1f), h - dpf(1f), r, r, p)
        }
        val ar = aw.toFloat() / max(1, ah)
        val bw = w * 0.52f; val bh = h * 0.40f
        var rw = bw; var rh = bw / ar
        if (rh > bh) { rh = bh; rw = bh * ar }
        val cx = w / 2f; val cy = h * 0.37f
        p.style = Paint.Style.FILL
        p.color = if (on) Color.argb(110, 59, 130, 246) else Color.argb(90, 139, 149, 188)
        c.drawRoundRect(cx - rw / 2, cy - rh / 2, cx + rw / 2, cy + rh / 2, dpf(4f), dpf(4f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.2f)
        p.color = if (on) Kf.ACCENT else Kf.MUTED
        c.drawRoundRect(cx - rw / 2, cy - rh / 2, cx + rw / 2, cy + rh / 2, dpf(4f), dpf(4f), p)
        p.style = Paint.Style.FILL
        p.textAlign = Paint.Align.CENTER
        p.textSize = spf(12f)
        p.typeface = Typeface.DEFAULT_BOLD
        p.color = if (on) Kf.ACCENT else Kf.MUTED
        c.drawText(caption, cx, h - dpf(11f), p)
    }
}

/** Horizontal "ruler" slider with a floating value bubble, tick haptics and fling. */
class RulerSlider(ctx: Context) : View(ctx) {
    var min = 0f
    var max = 100f
    var step = 1f
    var span = 60f
    var tickEvery = 10f
    var decimals = 0
    var suffix = ""
    var enabledLook = true
        set(v) { field = v; alpha = if (v) 1f else 0.38f }
    var value = 0f
        set(v) { field = v.coerceIn(min, max); invalidate() }
    var onChange: ((Float) -> Unit)? = null
    var onBegin: (() -> Unit)? = null
    var onBubbleTap: (() -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var raw = 0f
    private var lastX = 0f
    private var downX = 0f
    private var moved = false
    private var bubbleScale = 1f
    private var fling: ValueAnimator? = null
    private var vt: android.view.VelocityTracker? = null

    fun format(v: Float): String =
        (if (decimals <= 0) v.roundToInt().toString() else String.format(java.util.Locale.US, "%.${decimals}f", v)) + suffix

    private fun snap(v: Float): Float {
        val s = if (step > 0f) (Math.round(v / step) * step) else v
        return s.coerceIn(min, max)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f
        val ppu = w / span
        val minor = tickEvery / 10f
        val lo = value - span / 2f - minor
        val hi = value + span / 2f + minor
        val k0 = floor(lo / minor).toInt()
        val k1 = ceil(hi / minor).toInt()
        val baseY = h - dpf(8f)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.textSize = spf(11f)
        p.textAlign = Paint.Align.CENTER
        for (k in k0..k1) {
            val v = k * minor
            if (v < min - 0.0001f || v > max + 0.0001f) continue
            val x = cx + (v - value) * ppu
            val major = (k % 10 == 0)
            val fade = 1f - kotlin.math.min(1f, abs(x - cx) / (w / 2f)) * 0.7f
            p.strokeWidth = dpf(if (major) 1.6f else 1f)
            p.color = Color.argb((255 * fade * (if (major) 0.9f else 0.5f)).toInt(), 139, 149, 188)
            c.drawLine(x, baseY, x, baseY - dpf(if (major) 14f else 7f), p)
            if (major) {
                p.style = Paint.Style.FILL
                p.strokeWidth = 0f
                c.drawText(format(v).removeSuffix(suffix), x, baseY - dpf(18f), p)
                p.style = Paint.Style.STROKE
            }
        }
        // centre needle
        p.strokeWidth = dpf(2.2f); p.color = Kf.ACCENT
        c.drawLine(cx, baseY + dpf(3f), cx, dpf(22f), p)
        // bubble
        val txt = format(value)
        p.style = Paint.Style.FILL
        p.textSize = spf(14f); p.typeface = Typeface.DEFAULT_BOLD
        val bw = p.measureText(txt) + dpf(26f); val bh = dpf(26f)
        c.save()
        c.scale(bubbleScale, bubbleScale, cx, dpf(14f))
        p.color = Kf.ACCENT
        c.drawRoundRect(cx - bw / 2, dpf(1f), cx + bw / 2, dpf(1f) + bh, dpf(9f), dpf(9f), p)
        p.color = Kf.ON_ACCENT
        c.drawText(txt, cx, dpf(1f) + bh / 2f + spf(5f), p)
        c.restore()
        p.typeface = Typeface.DEFAULT
    }

    private fun setBubble(s: Float) {
        ValueAnimator.ofFloat(bubbleScale, s).apply {
            duration = 180
            interpolator = OvershootInterpolator(2.5f)
            addUpdateListener { bubbleScale = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled || !enabledLook) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                fling?.cancel()
                downX = e.x; lastX = e.x; moved = false; raw = value
                vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                setBubble(1.14f)
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (!moved && abs(e.x - downX) > dpf(4f)) { moved = true; onBegin?.invoke() }
                if (moved) {
                    val ppu = width / span
                    raw = (raw - (e.x - lastX) / ppu).coerceIn(min, max)
                    applyRaw()
                }
                lastX = e.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                setBubble(1f)
                val bubbleHit = !moved && e.actionMasked == MotionEvent.ACTION_UP && e.y < dpf(34f) &&
                    abs(e.x - width / 2f) < dpf(60f)
                if (bubbleHit) onBubbleTap?.invoke()
                if (moved && e.actionMasked == MotionEvent.ACTION_UP) {
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val ppu = width / span
                    if (abs(vx) > 700f) {
                        val start = raw
                        val target = (raw - (vx / ppu) * 0.22f).coerceIn(min, max)
                        fling = ValueAnimator.ofFloat(start, target).apply {
                            duration = 520
                            interpolator = DecelerateInterpolator(2.4f)
                            addUpdateListener { raw = it.animatedValue as Float; applyRaw() }
                            start()
                        }
                    }
                }
                vt?.recycle(); vt = null
            }
        }
        return true
    }

    private fun applyRaw() {
        val nv = snap(raw)
        if (nv != value) {
            value = nv
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onChange?.invoke(nv)
        }
    }
}

fun niceTick(span: Float): Float {
    val target = span / 5f
    val mag = 10.0.pow(floor(Math.log10(target.toDouble().coerceAtLeast(1e-6)))).toFloat()
    val n = target / mag
    val f = when { n < 1.5f -> 1f; n < 3.5f -> 2f; n < 7.5f -> 5f; else -> 10f }
    return f * mag
}

// =====================================================================================
//  PROJECT MODEL
// =====================================================================================

object Ease {
    val LINEAR = floatArrayOf(0f, 0f, 1f, 1f)
    val IN = floatArrayOf(0.42f, 0f, 1f, 1f)
    val OUT = floatArrayOf(0f, 0f, 0.58f, 1f)
    val IN_OUT = floatArrayOf(0.42f, 0f, 0.58f, 1f)
    val SMOOTH = floatArrayOf(0.65f, 0f, 0.35f, 1f)
    val BACK_OUT = floatArrayOf(0.34f, 1.56f, 0.64f, 1f)
    val BACK_IN = floatArrayOf(0.36f, 0f, 0.66f, -0.56f)
    val EXPO_OUT = floatArrayOf(0.16f, 1f, 0.3f, 1f)
    val EXPO_IN = floatArrayOf(0.7f, 0f, 0.84f, 0f)
    val CIRC_OUT = floatArrayOf(0f, 0.55f, 0.45f, 1f)

    val PRESETS: List<Pair<String, FloatArray>> = listOf(
        "Linear" to LINEAR, "Ease In" to IN, "Ease Out" to OUT, "Ease In-Out" to IN_OUT,
        "Smooth" to SMOOTH, "Back Out" to BACK_OUT, "Back In" to BACK_IN,
        "Expo Out" to EXPO_OUT, "Expo In" to EXPO_IN, "Circ Out" to CIRC_OUT
    )

    private fun bz(t: Float, a: Float, b: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * a + 3f * u * t * t * b + t * t * t
    }

    fun eval(c: FloatArray, x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f; var hi = 1f
        for (i in 0 until 28) {
            val mid = (lo + hi) * 0.5f
            if (bz(mid, c[0], c[2]) < x) lo = mid else hi = mid
        }
        return bz((lo + hi) * 0.5f, c[1], c[3])
    }
}

class Keyframe(var t: Long, var v: Float, var ease: FloatArray = Ease.IN_OUT.copyOf())

class Track(var base: Float) {
    val keys = ArrayList<Keyframe>()

    fun at(t: Long): Float {
        if (keys.isEmpty()) return base
        if (t <= keys.first().t) return keys.first().v
        if (t >= keys.last().t) return keys.last().v
        for (i in 0 until keys.size - 1) {
            val a = keys[i]; val b = keys[i + 1]
            if (t < b.t) {
                val p = (t - a.t).toFloat() / max(1L, b.t - a.t).toFloat()
                return a.v + (b.v - a.v) * Ease.eval(a.ease, p)
            }
        }
        return keys.last().v
    }

    fun keyAt(t: Long, tol: Long): Keyframe? = keys.firstOrNull { abs(it.t - t) <= tol }

    fun setKey(t: Long, v: Float, tol: Long) {
        val k = keyAt(t, tol)
        if (k != null) k.v = v else { keys.add(Keyframe(t, v)); keys.sortBy { it.t } }
    }
}

class EffectInst(val uid: String, val defId: String) {
    var enabled = true
    /** user rename; null = the effect's own name */
    var name: String? = null
    val colors = HashMap<String, Int>()
}

class Layer(val id: String, var type: String, var name: String) {
    var start = 0L
    var end = 5000L
    var w = 0
    var h = 0
    var color = 0xFF3B82F6.toInt()
    var shape = 0
    var corner = 0f
    var text = "Text"
    var textSize = 140f
    var textColor = 0xFFFFFFFF.toInt()
    var media: String? = null
    /** intrinsic length of the source file for a "video"/"audio" layer (ms), 0 = unknown (e.g. an older project). */
    var srcDur = 0L
    /** "video"/"audio" layers only: how far into the source file this layer's own start (timeline position
     *  [start]) points. Trimming the left edge advances this by the same amount so the frame at the cut
     *  stays the same; trimming the right edge or moving the whole layer leaves it untouched. */
    var mediaInMs = 0L
    /** "video"/"audio" layers only: keep the clip's own sound out of the mix without removing the layer. */
    var muted = false
    var visible = true
    var blend = 0
    var scaleLinked = true
    var labelColor = 0
    /** layer this one is linked to (usually a null object) */
    var parentId: String? = null
    /** parent's world transform when the link was made: a, b, c, d, tx, ty */
    var bind: DoubleArray? = null
    var groupId: String? = null
    /** "group" layers only: members are hidden in the timeline */
    var collapsed = false
    var shapeId: String? = null
    val shapeParams = HashMap<String, Float>()
    var strokeColor = 0xFFFFFFFF.toInt()
    var strokeWidth = 0f
    val tracks = LinkedHashMap<String, Track>()
    val effects = ArrayList<EffectInst>()

    fun track(key: String, def: Float): Track = tracks.getOrPut(key) { Track(def) }
    fun valueAt(key: String, def: Float, t: Long): Float = tracks[key]?.at(t) ?: def

    /** every effect is its own "world" ("fx.<uid>"); Position, Scale, Rotation and Opacity are four more separate worlds */
    fun scopeOf(key: String): String {
        if (key.startsWith("fx.")) {
            val i = key.indexOf('.', 3)
            return if (i < 0) key else key.substring(0, i)
        }
        return when (key) {
            "x", "y" -> "pos"
            "scale", "scaleY" -> "scale"
            "rot" -> "rot"
            "opacity" -> "opacity"
            else -> "pos"
        }
    }
    fun tracksIn(scope: String): List<Track> = tracks.entries.filter { scopeOf(it.key) == scope }.map { it.value }
}

class Project(var id: String, var name: String) {
    var aspW = 16
    var aspH = 9
    var res = 1080
    var fps = 30
    /** video length = end of the last layer (1 s for an empty project) */
    val durationMs: Long get() = layers.maxOfOrNull { it.end } ?: 1000L
    var bg = 0xFF000000.toInt()
    var updated = 0L
    val layers = ArrayList<Layer>()
    /** beat marks (ms on the project timeline), kept sorted and unique */
    val beats = ArrayList<Long>()
    /** frame used as the project cover/thumbnail; -1 = use the frame the editor was left on */
    var thumbMs = -1L

    private fun even(v: Double): Int = (Math.round(v).toInt()) and 1.inv()

    fun width(): Int = if (aspW >= aspH) even(res.toDouble() * aspW / aspH) else res
    fun height(): Int = if (aspW >= aspH) res else even(res.toDouble() * aspH / aspW)

    fun resLabel(): String = when (res) { 720 -> "720p"; 1080 -> "1080p"; 2160 -> "4K"; else -> "${res}p" }
    fun aspectLabel(): String = "$aspW:$aspH"
}

class Summary(val id: String, val name: String, val resLabel: String, val fps: Int, val aspect: String,
              val updated: Long, val thumb: File, val durationMs: Long = 0L)

// ---- JSON ----------------------------------------------------------------------------

private fun trackToJson(t: Track): JSONObject {
    val ks = JSONArray()
    for (k in t.keys) ks.put(JSONArray().put(k.t).put(k.v.toDouble())
        .put(k.ease[0].toDouble()).put(k.ease[1].toDouble()).put(k.ease[2].toDouble()).put(k.ease[3].toDouble()))
    return JSONObject().put("base", t.base.toDouble()).put("keys", ks)
}

private fun trackFromJson(o: JSONObject): Track {
    val t = Track(o.optDouble("base", 0.0).toFloat())
    val ks = o.optJSONArray("keys") ?: return t
    for (i in 0 until ks.length()) {
        val r = ks.getJSONArray(i)
        t.keys.add(Keyframe(r.getLong(0), r.getDouble(1).toFloat(),
            floatArrayOf(r.getDouble(2).toFloat(), r.getDouble(3).toFloat(), r.getDouble(4).toFloat(), r.getDouble(5).toFloat())))
    }
    return t
}

fun Project.toJson(): JSONObject {
    val o = JSONObject()
    o.put("version", 1).put("id", id).put("name", name).put("aspW", aspW).put("aspH", aspH)
        .put("res", res).put("fps", fps).put("duration", durationMs).put("bg", bg).put("updated", updated)
    if (thumbMs >= 0L) o.put("thumbMs", thumbMs)
    if (beats.isNotEmpty()) { val ba = JSONArray(); for (b in beats) ba.put(b); o.put("beats", ba) }
    val la = JSONArray()
    for (l in layers) {
        val lo = JSONObject()
        lo.put("id", l.id).put("type", l.type).put("name", l.name).put("start", l.start).put("end", l.end)
            .put("w", l.w).put("h", l.h).put("color", l.color).put("shape", l.shape).put("corner", l.corner.toDouble())
            .put("text", l.text).put("textSize", l.textSize.toDouble()).put("textColor", l.textColor)
            .put("visible", l.visible).put("blend", l.blend).put("linked", l.scaleLinked).put("label", l.labelColor)
            .put("stroke", l.strokeColor).put("strokeW", l.strokeWidth.toDouble())
            .put("srcDur", l.srcDur).put("muted", l.muted).put("mediaIn", l.mediaInMs)
        if (l.media != null) lo.put("media", l.media)
        if (l.parentId != null) lo.put("parent", l.parentId)
        l.bind?.let { b -> val a = JSONArray(); for (v in b) a.put(v); lo.put("bind", a) }
        if (l.groupId != null) lo.put("group", l.groupId)
        if (l.collapsed) lo.put("collapsed", true)
        if (l.shapeId != null) {
            lo.put("shapeId", l.shapeId)
            val sp = JSONObject()
            for ((k, v) in l.shapeParams) sp.put(k, v.toDouble())
            lo.put("shapeParams", sp)
        }
        val tr = JSONObject()
        for ((k, v) in l.tracks) tr.put(k, trackToJson(v))
        lo.put("tracks", tr)
        val fx = JSONArray()
        for (e in l.effects) {
            val eo = JSONObject().put("uid", e.uid).put("def", e.defId).put("enabled", e.enabled)
            if (e.name != null) eo.put("name", e.name)
            val co = JSONObject()
            for ((k, v) in e.colors) co.put(k, v)
            eo.put("colors", co)
            fx.put(eo)
        }
        lo.put("effects", fx)
        la.put(lo)
    }
    o.put("layers", la)
    return o
}

fun projectFromJson(o: JSONObject): Project {
    val p = Project(o.getString("id"), o.optString("name", "Project"))
    p.aspW = o.optInt("aspW", 16); p.aspH = o.optInt("aspH", 9)
    p.res = o.optInt("res", 1080); p.fps = o.optInt("fps", 30).coerceIn(1, 120)
    val savedMs = o.optLong("duration", 5000L).coerceAtLeast(500L)
    p.bg = o.optInt("bg", 0xFF000000.toInt()); p.updated = o.optLong("updated", 0L)
    p.thumbMs = o.optLong("thumbMs", -1L)
    val bj = o.optJSONArray("beats")
    if (bj != null) { for (i in 0 until bj.length()) p.beats.add(bj.getLong(i)); p.beats.sort() }
    val la = o.optJSONArray("layers") ?: JSONArray()
    for (i in 0 until la.length()) {
        val lo = la.getJSONObject(i)
        val l = Layer(lo.getString("id"), lo.optString("type", "solid"), lo.optString("name", "Layer"))
        l.start = lo.optLong("start", 0L); l.end = lo.optLong("end", savedMs)
        l.w = lo.optInt("w", 0); l.h = lo.optInt("h", 0)
        l.color = lo.optInt("color", l.color); l.shape = lo.optInt("shape", 0)
        l.corner = lo.optDouble("corner", 0.0).toFloat()
        l.text = lo.optString("text", "Text"); l.textSize = lo.optDouble("textSize", 140.0).toFloat()
        l.textColor = lo.optInt("textColor", l.textColor)
        l.visible = lo.optBoolean("visible", true); l.blend = lo.optInt("blend", 0)
        l.media = if (lo.has("media")) lo.getString("media") else null
        l.parentId = if (lo.has("parent")) lo.getString("parent") else null
        lo.optJSONArray("bind")?.let { a -> if (a.length() == 6) l.bind = DoubleArray(6) { a.getDouble(it) } }
        l.groupId = if (lo.has("group")) lo.getString("group") else null
        l.collapsed = lo.optBoolean("collapsed", false)
        l.srcDur = lo.optLong("srcDur", 0L); l.muted = lo.optBoolean("muted", false); l.mediaInMs = lo.optLong("mediaIn", 0L)
        l.scaleLinked = lo.optBoolean("linked", true); l.labelColor = lo.optInt("label", 0)
        l.strokeColor = lo.optInt("stroke", l.strokeColor); l.strokeWidth = lo.optDouble("strokeW", 0.0).toFloat()
        l.shapeId = if (lo.has("shapeId")) lo.getString("shapeId") else null
        val spo = lo.optJSONObject("shapeParams")
        if (spo != null) { val sit = spo.keys(); while (sit.hasNext()) { val k = sit.next(); l.shapeParams[k] = spo.getDouble(k).toFloat() } }
        val tr = lo.optJSONObject("tracks")
        if (tr != null) { val it = tr.keys(); while (it.hasNext()) { val k = it.next(); l.tracks[k] = trackFromJson(tr.getJSONObject(k)) } }
        val fx = lo.optJSONArray("effects")
        if (fx != null) for (j in 0 until fx.length()) {
            val eo = fx.getJSONObject(j)
            val e = EffectInst(eo.getString("uid"), eo.getString("def"))
            e.enabled = eo.optBoolean("enabled", true)
            if (eo.has("name")) e.name = eo.getString("name")
            val co = eo.optJSONObject("colors")
            if (co != null) { val it = co.keys(); while (it.hasNext()) { val k = it.next(); e.colors[k] = co.getInt(k) } }
            l.effects.add(e)
        }
        p.layers.add(l)
    }
    return p
}

// ---- storage -------------------------------------------------------------------------

object ProjectStore {
    fun root(ctx: Context): File = File(ctx.filesDir, "projects").also { it.mkdirs() }
    fun dir(ctx: Context, id: String): File = File(root(ctx), id).also { it.mkdirs() }
    fun mediaFile(ctx: Context, id: String, name: String): File = File(File(dir(ctx, id), "media").also { it.mkdirs() }, name)
    fun thumbFile(ctx: Context, id: String): File = File(dir(ctx, id), "thumb.jpg")

    fun save(ctx: Context, p: Project) {
        p.updated = System.currentTimeMillis()
        val d = dir(ctx, p.id)
        val tmp = File(d, "project.json.tmp")
        tmp.writeText(p.toJson().toString())
        val dst = File(d, "project.json")
        if (!tmp.renameTo(dst)) { dst.writeText(tmp.readText()); tmp.delete() }
    }

    fun load(ctx: Context, id: String): Project? = try {
        projectFromJson(JSONObject(File(dir(ctx, id), "project.json").readText()))
    } catch (e: Exception) { null }

    fun list(ctx: Context): List<Summary> {
        val out = ArrayList<Summary>()
        root(ctx).listFiles()?.forEach { d ->
            val f = File(d, "project.json")
            if (!f.exists()) return@forEach
            try {
                val o = JSONObject(f.readText())
                val p = projectFromJson(o)
                out.add(Summary(p.id, p.name, p.resLabel(), p.fps, p.aspectLabel(), p.updated, File(d, "thumb.jpg"),
                    if (p.layers.isEmpty()) 0L else p.durationMs))
            } catch (_: Exception) { }
        }
        out.sortByDescending { it.updated }
        return out
    }

    fun create(ctx: Context, name: String, aw: Int, ah: Int, res: Int, fps: Int): Project {
        val p = Project(newId(), name)
        p.aspW = aw; p.aspH = ah; p.res = res; p.fps = fps
        // New projects start empty — no auto-added Solid Color layer.
        save(ctx, p)
        return p
    }

    fun delete(ctx: Context, id: String) { File(root(ctx), id).deleteRecursively() }

    fun rename(ctx: Context, id: String, name: String) {
        val p = load(ctx, id) ?: return
        p.name = name; save(ctx, p)
    }

    fun duplicate(ctx: Context, id: String): Project? {
        val src = File(root(ctx), id)
        val p = load(ctx, id) ?: return null
        val nid = newId()
        val dst = File(root(ctx), nid)
        src.copyRecursively(dst, true)
        p.id = nid; p.name = p.name + " (Copy)"
        save(ctx, p)
        return p
    }

    fun dirSize(f: File): Long = if (f.isFile) f.length() else (f.listFiles()?.sumOf { dirSize(it) } ?: 0L)

    /** Project file with embedded media (base64) so it can be moved between devices. */
    fun toExportJson(ctx: Context, id: String): String? {
        val p = load(ctx, id) ?: return null
        val o = p.toJson()
        val media = JSONObject()
        for (l in p.layers) {
            val m = l.media ?: continue
            val f = mediaFile(ctx, id, m)
            if (f.exists() && f.length() < 12L * 1024 * 1024) media.put(m, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
        }
        o.put("embeddedMedia", media)
        return o.toString()
    }

    fun importJson(ctx: Context, text: String): Project {
        val o = JSONObject(text)
        val p = projectFromJson(o)
        val old = p.id
        p.id = newId()
        p.name = p.name + " (Imported)"
        val media = o.optJSONObject("embeddedMedia")
        if (media != null) {
            val it = media.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (k.contains('/') || k.contains('\\') || k.contains("..")) continue
                mediaFile(ctx, p.id, k).writeBytes(Base64.decode(media.getString(k), Base64.NO_WRAP))
            }
        }
        if (old.isEmpty()) throw IllegalArgumentException("not a project file")
        save(ctx, p)
        return p
    }
}

// =====================================================================================
//  THUMBNAIL VIEW (project cards)
// =====================================================================================

class ThumbView(ctx: Context) : View(ctx) {
    var bmp: Bitmap? = null
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = ctx.applicationInfo.loadIcon(ctx.packageManager).mutate().apply { alpha = 110 }
    private val src = android.graphics.Rect()
    private val dst = android.graphics.Rect()

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dpf(16f)) }
        }
    }

    override fun onDraw(c: Canvas) {
        val b = bmp
        if (b == null) {
            p.style = Paint.Style.FILL
            p.shader = android.graphics.LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                0xFF1E2A5E.toInt(), 0xFF121636.toInt(), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            p.shader = null
            val size = (min(width, height) * 0.5f).toInt()
            val x = (width - size) / 2; val y = (height - size) / 2
            icon.setBounds(x, y, x + size, y + size)
            icon.draw(c)
        } else {
            val vr = width.toFloat() / height; val br = b.width.toFloat() / b.height
            if (br > vr) { val nw = (b.height * vr).toInt(); src.set((b.width - nw) / 2, 0, (b.width + nw) / 2, b.height) }
            else { val nh = (b.width / vr).toInt(); src.set(0, (b.height - nh) / 2, b.width, (b.height + nh) / 2) }
            dst.set(0, 0, width, height)
            c.drawBitmap(b, src, dst, p)
        }
    }
}

// =====================================================================================
//  MAIN ACTIVITY – project list
// =====================================================================================

class MainActivity : Activity() {
    private lateinit var listHost: LinearLayout
    private lateinit var footer: TextView
    private lateinit var search: EditText
    private lateinit var viewToggle: IconView
    private var gridMode = true
    private lateinit var intro: LinearLayout
    private lateinit var listTitle: TextView
    private var all: List<Summary> = emptyList()
    private val thumbs = HashMap<String, Bitmap>()
    private var pendingExport: Summary? = null
    private var pendingAm: Pair<String, List<AmPendingMedia>>? = null
    private val ui = Handler(Looper.getMainLooper())

    companion object {
        const val REQ_IMPORT = 41
        const val REQ_EXPORT_PROJECT = 42
        const val REQ_AM_MEDIA = 43
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        EffectLib.init(applicationContext)
        ShapeLib.init(applicationContext)
        EffectThumbs.init(applicationContext)
        window.statusBarColor = Kf.BG2
        window.navigationBarColor = Kf.BG
        setContentView(buildUi())
        noAutoKeyboard(this)
    }

    override fun onResume() {
        super.onResume()
        reload(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (DialogStack.closeTop(this)) return
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun buildUi(): View {
        val root = FrameLayout(this)
        root.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF111A40.toInt(), Kf.BG, Kf.BG))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, 0, 0, dp(120)) }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), 0) }
        scroll.addView(page)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        // ---- brand bar
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(LogoView(this), lp(dp(44), dp(44)))
        val name = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        name.addView(label(this, "FlowX", 22f, Color.WHITE, true))
        name.addView(label(this, "Motion studio", 12f, Kf.MUTED), matchWrap().apply { topMargin = dp(3) })
        top.addView(name, lp(0, -2, 1f).apply { leftMargin = dp(12) })
        val gear = iconBtn(this, Ic.GEAR, 44, 11).apply {
            background = rounded(0x22FFFFFF, 22f)
            setOnClickListener { rotate360(this); showAbout() }
        }
        top.addView(gear)
        page.addView(top, matchWrap())

        // ---- create card + quick start (hidden while searching)
        intro = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hero = FrameLayout(this)
        hero.addView(HeroArt(this), FrameLayout.LayoutParams(-1, -1))
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(24), dp(22), dp(20)) }
        words.addView(label(this, "Make it\nmove.", 36f, Color.WHITE, true).apply { setLineSpacing(0f, 0.95f) })
        words.addView(label(this, "Keyframes, effects and layers", 13f, 0xFFB9C4F5.toInt()), matchWrap().apply { topMargin = dp(10) })
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun pill(text: String, fill: Int, ink: Int, act: () -> Unit) = label(this, text, 15f, ink, true).apply {
            gravity = Gravity.CENTER; background = rounded(fill, 24f); setPadding(dp(20), dp(14), dp(20), dp(14))
            pressable(0.94f); setOnClickListener { act() }
        }
        actions.addView(pill("+  New project", Color.WHITE, 0xFF141B4A.toInt()) { showNewProject() })
        actions.addView(pill("Import", 0x33FFFFFF, Color.WHITE) { pickImport() }, lp(-2, -2).apply { leftMargin = dp(10) })
        words.addView(actions, matchWrap().apply { topMargin = dp(22) })
        hero.addView(words, FrameLayout.LayoutParams(-1, -2))
        intro.addView(hero, matchWrap().apply { topMargin = dp(18) })

        intro.addView(label(this, "Quick start", 16f, Color.WHITE, true), matchWrap().apply { topMargin = dp(24) })
        val quick = LinearLayout(this)
        val presets = listOf(Triple(9 to 16, "Reels", 0xFF67E8F9.toInt()), Triple(16 to 9, "Video", 0xFFA78BFA.toInt()),
            Triple(1 to 1, "Square", 0xFFFFC857.toInt()), Triple(4 to 5, "Post", 0xFFFB7FB0.toInt()))
        presets.forEachIndexed { i, (ratio, title, color) ->
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = rounded(0xFF171F44.toInt(), 20f, 0xFF27315F.toInt()); setPadding(dp(4), dp(14), dp(4), dp(12))
                pressable(0.93f)
                setOnClickListener { quickCreate(ratio.first, ratio.second) }
            }
            tile.addView(RatioIcon(this, ratio.first, ratio.second, color), lp(dp(34), dp(34)))
            tile.addView(label(this, title, 13f, Kf.TEXT, true), lp(-2, -2).apply { topMargin = dp(10) })
            tile.addView(label(this, "${ratio.first}:${ratio.second}", 11f, Kf.MUTED), lp(-2, -2).apply { topMargin = dp(4) })
            quick.addView(tile, lp(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        intro.addView(quick, matchWrap().apply { topMargin = dp(12) })
        page.addView(intro, matchWrap())

        // ---- projects
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listTitle = label(this, "Projects", 20f, Color.WHITE, true)
        bar.addView(listTitle, lp(0, -2, 1f))
        viewToggle = iconBtn(this, Ic.LIST_VIEW, 40, 10).apply {
            background = rounded(0x1AFFFFFF, 20f)
            setOnClickListener { gridMode = !gridMode; set(if (gridMode) Ic.LIST_VIEW else Ic.GRID_VIEW); render(true) }
        }
        bar.addView(viewToggle)
        page.addView(bar, matchWrap().apply { topMargin = dp(28) })

        val sb = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xFF0E1431.toInt(), 24f, Kf.STROKE)
            setPadding(dp(16), 0, dp(12), 0)
        }
        sb.addView(IconView(this, Ic.SEARCH, Kf.MUTED), lp(dp(20), dp(20)))
        search = EditText(this).apply {
            hint = "Search projects"
            setHintTextColor(Kf.MUTED); setTextColor(Kf.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = null
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setPadding(dp(12), dp(12), dp(8), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { render(false) }
            })
        }
        sb.addView(search, lp(0, -2, 1f))
        page.addView(sb, matchWrap().apply { topMargin = dp(12) })

        listHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(listHost, matchWrap().apply { topMargin = dp(12) })
        footer = label(this, "", 12f, Kf.MUTED).apply { gravity = Gravity.CENTER }
        page.addView(footer, matchWrap().apply { topMargin = dp(20) })

        // intro animation
        intro.alpha = 0f; intro.translationY = dpf(24f)
        intro.animate().alpha(1f).translationY(0f).setDuration(520).setInterpolator(DecelerateInterpolator(2f)).start()
        return root
    }

    private fun pickImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(i, REQ_IMPORT)
    }

    private fun quickCreate(aw: Int, ah: Int) {
        val p = ProjectStore.create(this, "Project ${all.size + 1}", aw, ah, 1080, 30)
        open(Summary(p.id, p.name, p.resLabel(), p.fps, p.aspectLabel(), p.updated, ProjectStore.thumbFile(this, p.id)))
    }

    private fun rotate360(v: View) {
        v.animate().rotationBy(180f).setDuration(520).setInterpolator(OvershootInterpolator(1.2f)).start()
    }

    private fun reload(animate: Boolean) {
        all = ProjectStore.list(this)
        thumbs.clear()
        render(animate)
    }

    private fun thumbFor(s: Summary): Bitmap? {
        thumbs[s.id]?.let { return it }
        if (!s.thumb.exists()) return null
        val b = BitmapFactory.decodeFile(s.thumb.absolutePath) ?: return null
        thumbs[s.id] = b
        return b
    }

    private fun render(animate: Boolean) {
        val q = search.text.toString().trim().lowercase()
        val items = all.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        intro.visibility = if (q.isEmpty()) View.VISIBLE else View.GONE
        listTitle.text = if (all.isEmpty()) "Projects" else "Projects  (${items.size})"
        listHost.removeAllViews()
        // the newest project gets the wide card while browsing everything
        val latest = if (q.isEmpty()) items.firstOrNull() else null
        if (latest != null) {
            val v = latestCard(latest)
            listHost.addView(v, matchWrap().apply { bottomMargin = dp(12) }); intro(v, 0, animate)
        }
        val rest = if (latest != null) items.drop(1) else items
        if (!gridMode) {
            rest.forEachIndexed { i, s ->
                val v = rowCard(s)
                listHost.addView(v, matchWrap().apply { bottomMargin = dp(10) }); intro(v, i + 1, animate)
            }
        } else {
            var i = 0
            while (i < rest.size) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (j in 0 until 2) {
                    if (i + j < rest.size) {
                        val v = gridCard(rest[i + j])
                        row.addView(v, lp(0, -2, 1f).apply { if (j == 1) leftMargin = dp(12) })
                        intro(v, i + j + 1, animate)
                    } else row.addView(View(this), lp(0, 1, 1f).apply { leftMargin = dp(12) })
                }
                listHost.addView(row, matchWrap().apply { bottomMargin = dp(12) })
                i += 2
            }
        }
        val size = ProjectStore.dirSize(ProjectStore.root(this)) / 1048576.0
        footer.text = String.format(java.util.Locale.US, "%d project%s · %.1f MB on device", all.size, if (all.size == 1) "" else "s", size)
        if (items.isEmpty()) {
            val e = label(this, if (all.isEmpty()) "Nothing here yet.\nPick a size under Quick start to begin." else "No project matches that.", 14f, Kf.MUTED)
            e.gravity = Gravity.CENTER
            listHost.addView(e, matchWrap().apply { topMargin = dp(28) })
        }
    }

    private fun intro(v: View, i: Int, animate: Boolean) {
        if (!animate) return
        v.alpha = 0f; v.translationY = dpf(26f)
        v.animate().alpha(1f).translationY(0f).setStartDelay(60L + i * 55L).setDuration(420)
            .setInterpolator(DecelerateInterpolator(2.2f)).start()
    }

    private fun meta(s: Summary) = "${s.resLabel} · ${s.fps} FPS · ${s.aspect}"

    private fun edited(s: Summary): String =
        if (System.currentTimeMillis() - s.updated < 60_000L) "just now"
        else android.text.format.DateUtils.getRelativeTimeSpanString(s.updated, System.currentTimeMillis(), 60_000L).toString()

    private fun length(ms: Long): String = String.format(java.util.Locale.US, "%d:%02d", ms / 60000, ms / 1000 % 60)

    private fun badge(text: String) = label(this, text, 11f, Color.WHITE, true).apply {
        background = rounded(0xB0080C1C.toInt(), 10f); setPadding(dp(8), dp(5), dp(8), dp(5))
    }

    private fun title(s: Summary, sp: Float) = label(this, s.name, sp, Color.WHITE, true).apply {
        setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /** cover with aspect and length badges */
    private fun cover(s: Summary, ratio: Float): RatioFrame {
        val f = RatioFrame(this, ratio)
        val th = ThumbView(this); th.bmp = thumbFor(s)
        f.addView(th, FrameLayout.LayoutParams(-1, -1))
        f.addView(badge(s.aspect), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), 0, 0) })
        if (s.durationMs > 0L)
            f.addView(badge(length(s.durationMs)), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(8), dp(8)) })
        return f
    }

    private fun card(s: Summary): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(0xFF171F44.toInt(), 22f, 0xFF27315F.toInt())
        setPadding(dp(6), dp(6), dp(6), dp(8))
        pressable(0.97f)
        setOnClickListener { open(s) }
    }

    private fun footerRow(s: Summary, sp: Float, sub: String): View {
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(title(s, sp))
        t.addView(label(this, sub, 11f, Kf.MUTED).apply { setSingleLine(true) }, matchWrap().apply { topMargin = dp(4) })
        r.addView(t, lp(0, -2, 1f).apply { leftMargin = dp(8) })
        val d = iconBtn(this, Ic.DOTS, 40, 11, Kf.MUTED)
        d.setOnClickListener { projectMenu(it, s) }
        r.addView(d)
        return r
    }

    private fun latestCard(s: Summary): View {
        val card = card(s)
        card.addView(cover(s, 0.56f), matchWrap())
        card.addView(footerRow(s, 18f, "Edited ${edited(s)} · ${meta(s)}"), matchWrap().apply { topMargin = dp(8) })
        return card
    }

    private fun gridCard(s: Summary): View {
        val card = card(s)
        card.addView(cover(s, 1.1f), matchWrap())
        card.addView(footerRow(s, 14f, edited(s)), matchWrap().apply { topMargin = dp(6) })
        return card
    }

    private fun rowCard(s: Summary): View {
        val card = card(s).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(6), dp(8)) }
        val th = ThumbView(this); th.bmp = thumbFor(s)
        card.addView(th, lp(dp(60), dp(60)))
        card.addView(footerRow(s, 16f, "${edited(s)} · ${meta(s)}"), lp(0, -2, 1f).apply { leftMargin = dp(4) })
        return card
    }

    private fun open(s: Summary) {
        startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, s.id))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun projectMenu(anchor: View, s: Summary) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Rename"); m.menu.add(0, 2, 1, "Duplicate")
        m.menu.add(0, 3, 2, "Save project file…"); m.menu.add(0, 4, 3, "Delete")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> askName("Rename project", s.name) { n -> ProjectStore.rename(this, s.id, n); reload(false) }
                2 -> { ProjectStore.duplicate(this, s.id); reload(true) }
                3 -> {
                    pendingExport = s
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, s.name + ".flowx.json")
                    startActivityForResult(i, REQ_EXPORT_PROJECT)
                }
                4 -> confirmDelete(s)
            }
            true
        }
        m.show()
    }

    private fun confirmDelete(s: Summary) {
        val card = dialogCard(this)
        card.addView(label(this, "Delete “${s.name}”?", 20f, Color.WHITE, true))
        card.addView(label(this, "This removes the project and its media from this device.", 14f, Kf.MUTED), matchWrap().apply { topMargin = dp(8) })
        val row = LinearLayout(this)
        var dlg: KfDialog? = null
        val cancel = kfButton(this, "Cancel", false).apply { setOnClickListener { dlg?.close() } }
        val del = kfButton(this, "Delete", true, Kf.DANGER).apply {
            setOnClickListener { ProjectStore.delete(this@MainActivity, s.id); dlg?.close(); reload(false) }
        }
        row.addView(cancel, lp(0, -2, 1f).apply { rightMargin = dp(6) })
        row.addView(del, lp(0, -2, 1f).apply { leftMargin = dp(6) })
        card.addView(row, matchWrap().apply { topMargin = dp(20) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    private fun askName(title: String, initial: String, ok: (String) -> Unit) {
        val card = dialogCard(this)
        card.addView(label(this, title, 20f, Kf.ACCENT, true))
        val et = EditText(this).apply {
            setText(initial); setTextColor(Kf.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            background = rounded(Kf.CARD2, 14f, Kf.ACCENT, 1.5f)
            setPadding(dp(16), dp(14), dp(16), dp(14)); setSingleLine(true); selectAll()
        }
        card.addView(et, matchWrap().apply { topMargin = dp(14) })
        var dlg: KfDialog? = null
        val row = LinearLayout(this)
        row.addView(kfButton(this, "Cancel", false).apply { setOnClickListener { dlg?.close() } }, lp(0, -2, 1f).apply { rightMargin = dp(6) })
        row.addView(kfButton(this, "OK").apply {
            setOnClickListener { val n = et.text.toString().trim(); if (n.isNotEmpty()) { ok(n); dlg?.close() } }
        }, lp(0, -2, 1f).apply { leftMargin = dp(6) })
        card.addView(row, matchWrap().apply { topMargin = dp(18) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    private fun showAddChoice() {
        val card = dialogCard(this)
        var dlg: KfDialog? = null
        card.addView(kfButton(this, "IMPORT PROJECT (FlowX / Alight Motion)").apply {
            setOnClickListener {
                dlg?.close()
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                startActivityForResult(i, REQ_IMPORT)
            }
        }, matchWrap())
        card.addView(kfButton(this, "CREATE NEW PROJECT").apply { setOnClickListener { dlg?.close(); showNewProject() } },
            matchWrap().apply { topMargin = dp(12) })
        card.addView(kfButton(this, "Close", false).apply { setOnClickListener { dlg?.close() } },
            matchWrap().apply { topMargin = dp(12) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    private fun showNewProject() {
        val aspects = listOf(16 to 9, 9 to 16, 1 to 1, 4 to 5, 4 to 3, 3 to 4, 3 to 2, 21 to 9)
        var aspIdx = 0
        var res = 1080
        var fps = 30

        val card = dialogCard(this)
        card.setPadding(dp(18), dp(18), dp(18), dp(14))
        card.addView(label(this, "New Project", 24f, Kf.ACCENT, true))

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameBox = EditText(this).apply {
            setText("Project ${all.size + 1}"); setTextColor(Kf.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            background = rounded(0, 14f, Kf.ACCENT, 2f)
            setPadding(dp(16), dp(16), dp(16), dp(16)); setSingleLine(true); selectAll()
        }
        body.addView(nameBox, matchWrap().apply { topMargin = dp(14) })
        body.addView(label(this, "Aspect Ratio", 16f, Kf.TEXT, true), matchWrap().apply { topMargin = dp(18) })

        val chips = ArrayList<AspectChip>()
        val customW = EditText(this); val customH = EditText(this)
        val customChip = AspectChip(this, 16, 10, "Custom")
        fun selectAspect(i: Int) {
            aspIdx = i
            chips.forEachIndexed { k, c -> c.on = (k == i) }
            customChip.on = (i == aspects.size)
        }
        for (r in 0 until 2) {
            val row = LinearLayout(this)
            for (c in 0 until 4) {
                val idx = r * 4 + c
                val chip = AspectChip(this, aspects[idx].first, aspects[idx].second, "${aspects[idx].first}:${aspects[idx].second}")
                chip.on = idx == 0
                chip.setOnClickListener { selectAspect(idx) }
                chips.add(chip)
                row.addView(chip, lp(0, dp(78), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            body.addView(row, matchWrap().apply { topMargin = if (r == 0) dp(8) else 0 })
        }
        val customRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Kf.CARD2, 16f); setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        customChip.setOnClickListener { selectAspect(aspects.size) }
        customRow.addView(customChip, lp(dp(70), dp(54)))
        customRow.addView(View(this), lp(0, 1, 1f))
        for ((i, et) in listOf(customW, customH).withIndex()) {
            et.setText(if (i == 0) "16" else "10"); et.setTextColor(Kf.TEXT); et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            et.typeface = Typeface.DEFAULT_BOLD; et.gravity = Gravity.CENTER
            et.inputType = InputType.TYPE_CLASS_NUMBER; et.setSingleLine(true)
            et.background = rounded(0xFF0E1429.toInt(), 12f)
            et.setPadding(dp(8), dp(10), dp(8), dp(10))
            et.setOnFocusChangeListener { _, f -> if (f) selectAspect(aspects.size) }
            customRow.addView(et, lp(dp(64), -2))
            if (i == 0) customRow.addView(label(this, ":", 20f, Kf.MUTED, true), lp(-2, -2).apply { setMargins(dp(8), 0, dp(8), 0) })
        }
        body.addView(customRow, matchWrap().apply { topMargin = dp(6) })

        body.addView(label(this, "Resolution", 16f, Kf.TEXT, true), matchWrap().apply { topMargin = dp(18) })
        val resVals = listOf(720, 1080, 2160)
        body.addView(ChipRow(this, listOf("720p", "1080p", "4K"), 1) { res = resVals[it] }, matchWrap().apply { topMargin = dp(8) })

        body.addView(label(this, "Frame Rate (FPS)", 16f, Kf.TEXT, true), matchWrap().apply { topMargin = dp(18) })
        val ruler = RulerSlider(this).apply {
            min = 10f; max = 60f; step = 1f; span = 40f; tickEvery = 10f; suffix = " FPS"; value = 30f
            background = rounded(0xFF0E1429.toInt(), 14f)
        }
        val fpsChips = ChipRow(this, listOf("24 FPS", "30 FPS", "60 FPS"), 1) {
            fps = listOf(24, 30, 60)[it]; ruler.value = fps.toFloat()
        }
        ruler.onChange = { v -> fps = v.roundToInt() }
        body.addView(ruler, matchWrap().apply { topMargin = dp(8) }.also { it.height = dp(66) })
        body.addView(fpsChips, matchWrap().apply { topMargin = dp(10) })

        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(body) }
        card.addView(sv, lp(-1, min((resources.displayMetrics.heightPixels * 0.58f).toInt(), dp(560))))

        var dlg: KfDialog? = null
        val row = LinearLayout(this)
        row.addView(kfButton(this, "Cancel", false).apply { setOnClickListener { dlg?.close() } }, lp(0, -2, 1f).apply { rightMargin = dp(6) })
        row.addView(kfButton(this, "Create Project").apply {
            setOnClickListener {
                var aw: Int; var ah: Int
                if (aspIdx < aspects.size) { aw = aspects[aspIdx].first; ah = aspects[aspIdx].second }
                else {
                    aw = customW.text.toString().toIntOrNull() ?: 16
                    ah = customH.text.toString().toIntOrNull() ?: 10
                    aw = aw.coerceIn(1, 64); ah = ah.coerceIn(1, 64)
                }
                val nm = nameBox.text.toString().trim().ifEmpty { "Project ${all.size + 1}" }
                val p = ProjectStore.create(this@MainActivity, nm, aw, ah, res, fps.coerceIn(10, 60))
                dlg?.close()
                open(Summary(p.id, p.name, p.resLabel(), p.fps, p.aspectLabel(), p.updated, ProjectStore.thumbFile(this@MainActivity, p.id)))
            }
        }, lp(0, -2, 1f).apply { leftMargin = dp(6) })
        card.addView(row, matchWrap().apply { topMargin = dp(12) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    private fun showAbout() {
        val card = dialogCard(this)
        card.addView(label(this, "FlowX", 24f, Kf.ACCENT, true))
        val all = EffectLib.all()
        card.addView(label(this, "Motion editor", 14f, Kf.MUTED), matchWrap().apply { topMargin = dp(8) })
        card.addView(label(this, "${all.count { it.supported }} of ${all.size} effects usable · ${ShapeLib.all().size} shapes", 14f, Kf.TEXT, true),
            matchWrap().apply { topMargin = dp(10) })
        card.addView(label(this, "Effects and shapes are loaded from assets/effects and assets/shapes. Effects that need features the engine does not have yet are hidden.", 12f, Kf.MUTED),
            matchWrap().apply { topMargin = dp(8) })
        var dlg: KfDialog? = null
        card.addView(kfButton(this, "Close").apply { setOnClickListener { dlg?.close() } }, matchWrap().apply { topMargin = dp(18) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    private fun displayNameOf(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) { null }

    /** background import of an Alight Motion scene, then the report dialog (and the media picker when images are missing) */
    private fun importAlight(bytes: ByteArray) {
        toast(this, "Importing Alight Motion project…")
        Thread {
            try {
                val r = AlightImport.importProject(this, bytes)
                runOnUiThread { if (!isDestroyed) { reload(true); showAmReport(r) } }
            } catch (e: Exception) {
                runOnUiThread { if (!isDestroyed) toast(this, "Alight Motion import failed: ${e.message}") }
            }
        }.start()
    }

    private fun showAmReport(r: AmImportResult) {
        val card = dialogCard(this)
        card.addView(label(this, "Imported \"${r.project.name}\"", 17f, Kf.TEXT, true), matchWrap())
        card.addView(label(this, "${r.project.layers.size} layers, ${r.project.fps} fps, ${r.project.aspectLabel()}", 13f, Kf.MUTED),
            matchWrap().apply { topMargin = dp(4) })
        val notes = ArrayList<String>(r.report)
        if (r.pending.isNotEmpty())
            notes.add(0, "${r.pending.size} image(s) could not be read from the project: " + r.pending.joinToString { it.filename })
        if (notes.isNotEmpty()) {
            val sv = ScrollView(this)
            sv.addView(label(this, notes.joinToString("\n\n") { "• $it" }, 12f, Kf.MUTED))
            card.addView(sv, lp(-1, -2).apply { topMargin = dp(12) })
        }
        var dlg: KfDialog? = null
        if (r.pending.isNotEmpty()) {
            card.addView(kfButton(this, "PICK THE MISSING IMAGES").apply {
                setOnClickListener {
                    dlg?.close()
                    pendingAm = r.project.id to r.pending
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    startActivityForResult(i, REQ_AM_MEDIA)
                }
            }, matchWrap().apply { topMargin = dp(14) })
        }
        card.addView(kfButton(this, "Close", r.pending.isEmpty()).apply { setOnClickListener { dlg?.close() } },
            matchWrap().apply { topMargin = dp(10) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_AM_MEDIA) {
            val (pid, pend) = pendingAm ?: return
            pendingAm = null
            val uris = ArrayList<Uri>()
            data?.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
            if (uris.isEmpty()) data?.data?.let { uris.add(it) }
            val picked = uris.mapNotNull { u -> displayNameOf(u)?.let { it to u } }
            Thread {
                val n = AlightImport.attach(this, pid, pend, picked)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    reload(true)
                    toast(this, if (n == pend.size) "All images attached" else "$n of ${pend.size} images matched by file name")
                }
            }.start()
            return
        }
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            REQ_IMPORT -> try {
                val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                if (AlightImport.isAlight(bytes)) { importAlight(bytes); return }
                ProjectStore.importJson(this, bytes.toString(Charsets.UTF_8))
                reload(true)
                toast(this, "Project imported")
            } catch (e: Exception) { toast(this, "Not a valid project file: ${e.message}") }
            REQ_EXPORT_PROJECT -> try {
                val s = pendingExport ?: return
                val json = ProjectStore.toExportJson(this, s.id) ?: throw IllegalStateException("project missing")
                contentResolver.openOutputStream(uri)!!.use { it.write(json.toByteArray()) }
                toast(this, "Project file saved")
            } catch (e: Exception) { toast(this, "Save failed: ${e.message}") }
        }
    }
}
