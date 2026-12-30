package app.motion.flowx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import kotlin.math.min

/** The app's own launcher icon, so the in-app logo is always the same as the one on the home screen. */
class LogoView(ctx: Context) : View(ctx) {
    private val icon = ctx.applicationInfo.loadIcon(ctx.packageManager)
    override fun onDraw(c: Canvas) {
        val s = min(width, height)
        icon.setBounds(0, 0, s, s)
        icon.draw(c)
    }
}

/** Animated backdrop of the "create" card: easing curves with keyframes travelling along them. */
class HeroArt(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val born = android.os.SystemClock.uptimeMillis()

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dpf(28f)) }
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val t = (android.os.SystemClock.uptimeMillis() - born) / 1000f
        p.reset(); p.isAntiAlias = true
        p.shader = LinearGradient(0f, 0f, w, h, intArrayOf(0xFF1B2A78.toInt(), 0xFF2A1F6E.toInt(), 0xFF120F38.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * 0.88f, h * 0.12f, w * 0.6f, 0x8022B8F0.toInt(), 0x0022B8F0, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        val cols = intArrayOf(0xFF67E8F9.toInt(), 0xFFA78BFA.toInt(), 0xFFFFC857.toInt())
        for (i in 0 until 3) {
            val y0 = h * (0.92f - i * 0.1f); val y1 = h * (0.08f + i * 0.17f)
            val x0 = w * (0.38f + i * 0.07f)
            val ax = x0 + (w - x0) * 0.62f; val bx = x0 + (w - x0) * 0.3f
            path.reset(); path.moveTo(x0, y0); path.cubicTo(ax, y0, bx, y1, w * 1.04f, y1)
            p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2f); p.color = cols[i]; p.alpha = 90
            c.drawPath(path, p)
            // position along the same bezier
            val u = (t * 0.16f + i * 0.31f) % 1f; val v = 1f - u
            val x = v * v * v * x0 + 3 * v * v * u * ax + 3 * v * u * u * bx + u * u * u * w * 1.04f
            val y = v * v * v * y0 + 3 * v * v * u * y0 + 3 * v * u * u * y1 + u * u * u * y1
            val r = dpf(6f)
            path.reset(); path.moveTo(x, y - r); path.lineTo(x + r, y); path.lineTo(x, y + r); path.lineTo(x - r, y); path.close()
            p.style = Paint.Style.FILL; p.color = cols[i]
            c.drawPath(path, p)
        }
        if (isShown) postInvalidateDelayed(33L)
    }
}

/** A frame shape for the quick-start tiles. */
class RatioIcon(ctx: Context, private val aw: Int, private val ah: Int, private val color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val box = min(width, height).toFloat()
        val rw = if (aw >= ah) box else box * aw / ah
        val rh = if (ah >= aw) box else box * ah / aw
        val l = (width - rw) / 2f; val t = (height - rh) / 2f
        p.style = Paint.Style.FILL; p.color = color; p.alpha = 60
        c.drawRoundRect(l, t, l + rw, t + rh, dpf(5f), dpf(5f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2f); p.color = color
        c.drawRoundRect(l + dpf(1f), t + dpf(1f), l + rw - dpf(1f), t + rh - dpf(1f), dpf(5f), dpf(5f), p)
    }
}

/** keeps its height proportional to its width */
class RatioFrame(ctx: Context, private val ratio: Float) : FrameLayout(ctx) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec((w * ratio).toInt(), MeasureSpec.EXACTLY))
    }
}
