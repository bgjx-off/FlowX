package app.motion.flowx

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.TextPaint
import android.util.Log
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.log2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

// =====================================================================================
//  EFFECT + SHAPE LIBRARIES – read assets/effects/*.xml and assets/shapes/*.xml
// =====================================================================================

class TexDef(val id: String, val src: String)

class ParamDef(
    val id: String, val kind: String, val label: String,
    val def: Float, val min: Float, val max: Float, val step: Float, val unit: String,
    val choices: List<Pair<String, Int>>, val defColor: Int, val hasAlpha: Boolean
) {
    /** id of the switch that enables this parameter (from the switch's enableTargets), if any */
    var controller: String? = null
    /** 1 = scalar, 2 = point, 3 = xyz */
    var comps = 1
    var vdef: FloatArray = floatArrayOf(0f, 0f, 0f)
    var vmin: FloatArray = floatArrayOf(-4000f, -4000f, -4000f)
    var vmax: FloatArray = floatArrayOf(4000f, 4000f, 4000f)
    var intType = false
}

class ParsedParams(val params: List<ParamDef>, val textures: List<TexDef>, val tip: String, val unsupported: Set<String>)

class EffectDef(
    val id: String, val name: String, val desc: String, val category: String,
    val params: List<ParamDef>, val textures: List<TexDef>, val passes: List<String?>,
    val shader: String?, val script: String?, val supported: Boolean, val reason: String
) {
    val scripted: Boolean get() = script != null
    val scriptOnly: Boolean get() = script != null && (shader == null || shader.isBlank())
    val tail: String get() = id.substringAfterLast('.')
}

fun axName(i: Int): String = "xyz".substring(i, i + 1)

internal fun kids(e: Element): List<Element> {
    val out = ArrayList<Element>()
    val n = e.childNodes
    for (i in 0 until n.length) { val c = n.item(i); if (c is Element) out.add(c) }
    return out
}

object Labels {
    val DICT = mapOf(
        "angle" to "Angle", "axis" to "Axis", "crop" to "Crop", "distance" to "Distance", "solid" to "Solid",
        "color" to "Color", "thickness" to "Thickness", "lighting_enable" to "Enable Lighting",
        "lightsource" to "Light Source", "intensity" to "Intensity", "elevation" to "Elevation",
        "radius" to "Radius", "alpha" to "Alpha", "hardness" to "Hardness", "blendmode" to "Blend Mode",
        "normal" to "Normal", "multiply" to "Multiply", "screen" to "Screen", "freq" to "Frequency",
        "mag" to "Magnitude", "wave" to "Wave", "sine" to "Sine", "triangle" to "Triangle", "phase" to "Phase",
        "offset" to "Offset", "mirror" to "Mirror", "vertoffs" to "Offset Vertically", "spacing" to "Spacing",
        "magnitude" to "Magnitude", "warpangle" to "Warp Angle", "damping" to "Damping", "anchor" to "Anchor",
        "screenspace" to "Screen Space", "direction" to "Direction", "radius_out" to "Outer Radius",
        "radius_in" to "Inner Radius", "num_points" to "Points", "tail_width" to "Tail Width",
        "head_width" to "Head Width", "head_length" to "Head Length", "blendmode_" to "Blend Mode"
    )

    fun prettify(s: String): String =
        s.replace('_', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2").split(' ').filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    fun resolve(ref: String, strings: Map<String, String>, fallback: String): String {
        if (ref.isEmpty()) return prettify(fallback)
        if (!ref.startsWith("@am:string/") && !ref.startsWith("@string/")) return ref
        var key = ref.removePrefix("@am:string/").removePrefix("@string/")
        for (pre in listOf("effect_param_", "effect_section_", "effect_tip_", "shape_")) if (key.startsWith(pre)) key = key.removePrefix(pre)
        return strings[key] ?: DICT[key] ?: prettify(key)
    }
}

private fun numOr(s: String, d: Float): Float = s.trim().toFloatOrNull() ?: d

private fun floatsOf(s: String): FloatArray? {
    if (s.isBlank()) return null
    val parts = s.split(',').map { it.trim().toFloatOrNull() }
    if (parts.any { it == null }) return null
    return FloatArray(parts.size) { parts[it]!! }
}

object EffectLib {
    private val defs = LinkedHashMap<String, EffectDef>()
    private val latch = java.util.concurrent.CountDownLatch(1)
    @Volatile private var started = false

    fun init(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        Thread {
            try {
                val names = app.assets.list("effects") ?: emptyArray()
                val out = ArrayList<EffectDef>()
                for (n in names.sorted()) {
                    if (!n.endsWith(".xml")) continue
                    try {
                        val xml = app.assets.open("effects/$n").bufferedReader().use { it.readText() }
                        parse(xml)?.let { out.add(it) }
                    } catch (e: Exception) { Log.e("FlowX", "effect $n: ${e.message}") }
                }
                synchronized(defs) { for (d in out) defs[d.id] = d }
            } finally { latch.countDown() }
        }.start()
    }

    private fun await() { if (started) try { latch.await() } catch (_: InterruptedException) { } }

    fun all(): List<EffectDef> { await(); return synchronized(defs) { defs.values.sortedBy { it.name.lowercase() } } }
    fun get(id: String): EffectDef? { await(); return synchronized(defs) { defs[id] } }
    fun categories(): List<String> = all().filter { it.supported }.map { it.category }.distinct().sorted()

    /** shared by effects and shapes */
    fun parseParams(top: Element, strings: Map<String, String>): ParsedParams {
        val params = ArrayList<ParamDef>()
        val textures = ArrayList<TexDef>()
        val controllers = HashMap<String, String>()
        val bad = HashSet<String>()
        var tip = ""
        for (pe in kids(top)) {
            val pid = pe.getAttribute("id")
            val lbl = Labels.resolve(pe.getAttribute("label"), strings, pid)
            when (pe.tagName) {
                "texture" -> textures.add(TexDef(pid, pe.getAttribute("srcType")))
                "spinner", "slider" -> {
                    val typ = pe.getAttribute("type")
                    val d = ParamDef(pid, "spinner", lbl, numOr(pe.getAttribute("default"), 0f), numOr(pe.getAttribute("min"), 0f),
                        numOr(pe.getAttribute("max"), 1f), numOr(pe.getAttribute("step"), if (pe.tagName == "slider") 1f else 0.01f),
                        typ, emptyList(), 0, false)
                    d.intType = typ == "integer"
                    params.add(d)
                }
                "switch" -> {
                    params.add(ParamDef(pid, "switch", lbl, if (pe.getAttribute("default") == "true") 1f else 0f,
                        0f, 1f, 1f, "", emptyList(), 0, false))
                    pe.getAttribute("enableTargets").split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .forEach { controllers[it] = pid }
                }
                "color" -> {
                    var col = 0xFFFFFFFF.toInt()
                    try { col = Color.parseColor(pe.getAttribute("default")) } catch (_: Exception) { }
                    params.add(ParamDef(pid, "color", lbl, 0f, 0f, 1f, 1f, "", emptyList(), col, pe.getAttribute("alpha") != "false"))
                }
                "selector" -> {
                    val ch = ArrayList<Pair<String, Int>>()
                    for (c in kids(pe)) if (c.tagName == "choice")
                        ch.add(Labels.resolve(c.getAttribute("label"), strings, c.getAttribute("value")) to (c.getAttribute("value").toIntOrNull() ?: 0))
                    params.add(ParamDef(pid, "selector", lbl, numOr(pe.getAttribute("default"), 0f), 0f,
                        max(0, ch.size - 1).toFloat(), 1f, "", ch, 0, false))
                }
                "section" -> params.add(ParamDef("", "section", Labels.resolve(pe.getAttribute("text"), strings, "section"),
                    0f, 0f, 0f, 0f, "", emptyList(), 0, false))
                "point", "xyz" -> {
                    val n = if (pe.tagName == "point") 2 else 3
                    val typ = pe.getAttribute("type")
                    val d = ParamDef(pid, pe.tagName, lbl, 0f, 0f, 0f, numOr(pe.getAttribute("step"), 1f), typ, emptyList(), 0, false)
                    d.comps = n
                    val lim = if (typ == "rotate") 3600f else 4000f
                    val mn = floatsOf(pe.getAttribute("min")); val mx = floatsOf(pe.getAttribute("max")); val df = floatsOf(pe.getAttribute("default"))
                    for (i in 0 until n) {
                        d.vmin[i] = mn?.getOrNull(i) ?: -lim; d.vmax[i] = mx?.getOrNull(i) ?: lim; d.vdef[i] = df?.getOrNull(i) ?: 0f
                    }
                    params.add(d)
                }
                "tip" -> tip = Labels.resolve(pe.getAttribute("text"), strings, "")
                "orient", "hue-disc" -> bad.add(pe.tagName)
            }
        }
        for (p in params) p.controller = controllers[p.id]
        return ParsedParams(params, textures, tip, bad)
    }

    fun commentStrings(xml: String): Map<String, String> {
        val strings = HashMap<String, String>()
        Regex("<!--\\s*<string name=\"(\\w+)\">(.*?)</string>\\s*-->", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).forEach { m -> if (!strings.containsKey(m.groupValues[1])) strings[m.groupValues[1]] = m.groupValues[2].trim() }
        // real <strings><locale lang="en"><string name="name">Box Blur</string> entries (name="@string/name" effects)
        Regex("<string name=\"(\\w+)\">([^<]*)</string>")
            .findAll(xml).forEach { m -> if (!strings.containsKey(m.groupValues[1]) && m.groupValues[2].isNotBlank()) strings[m.groupValues[1]] = m.groupValues[2].trim() }
        return strings
    }

    private fun decodeHexId(id: String): String? {
        if (id.length < 8 || id.length % 2 != 0 || !id.all { it in '0'..'9' || it in 'a'..'f' }) return null
        val s = String(ByteArray(id.length / 2) { id.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8)
        return if (s.all { it.code in 32..126 }) s else null
    }

    private fun parse(xml: String): EffectDef? {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val root = doc.documentElement
        if (root.tagName != "effect") return null
        val id = root.getAttribute("id")
        if (id.isEmpty()) return null
        val strings = commentStrings(xml)

        val tail = id.substringAfterLast('.')
        val nameAttr = root.getAttribute("name")
        // some files use the hex of "com.alightcreative.effects.<name>" as id
        val readable = (decodeHexId(id) ?: id).substringAfterLast('.')
        val name = (strings["name"]?.takeIf { it.isNotBlank() } ?: when {
            nameAttr.startsWith("@am:string/") ->
                Labels.prettify(nameAttr.removePrefix("@am:string/").removePrefix("effect_").removeSuffix("_name"))
            nameAttr.startsWith("@string/") -> Labels.prettify(readable.trimEnd('0', '1', '2', '3', '4', '5', '6', '7', '8', '9').ifEmpty { readable })
            nameAttr.isNotBlank() -> if (nameAttr == nameAttr.lowercase()) Labels.prettify(nameAttr) else nameAttr
            else -> Labels.prettify(readable.trimEnd('0', '1', '2', '3', '4', '5', '6', '7', '8', '9').ifEmpty { readable })
        }).ifBlank { Labels.prettify(readable).ifBlank { id } }
        var passes: List<String?> = listOf(null)
        var parsed = ParsedParams(emptyList(), emptyList(), "", emptySet())
        var passEffectRef = false
        for (top in kids(root)) {
            when (top.tagName) {
                "params" -> parsed = parseParams(top, strings)
                "passes" -> {
                    val ps = kids(top).filter { it.tagName == "pass" }
                    if (ps.any { it.getAttribute("effect").isNotEmpty() }) passEffectRef = true
                    passes = ps.map { it.getAttribute("target").ifEmpty { null } }.ifEmpty { listOf(null) }
                }
            }
        }
        val shader = root.getElementsByTagName("shader").item(0)?.textContent
        val script = root.getElementsByTagName("script").item(0)?.textContent
        var reason = ""
        fun bad(r: String) { if (reason.isEmpty()) reason = r }
        val hasShader = !shader.isNullOrBlank()
        if (!hasShader && script == null) bad("nothing to run")
        if (hasShader && script != null) bad("script-driven shader groups")
        if (script != null && (script.contains("shaderGroups") || script.contains("el.text"))) bad("script needs engine features")
        if (script != null && !script.contains("animate")) bad("script has no animate()")
        for (t in parsed.textures) if (t.src != "content" && t.src != "comp" && t.src != "buffer") bad("texture ${t.src}")
        if (parsed.unsupported.isNotEmpty()) bad(parsed.unsupported.first())
        if (root.getElementsByTagName("iterations").length > 0 || passEffectRef) bad("iterations")
        if (hasShader && shader!!.contains("acLTS")) bad("acLTS")
        var cat = root.getAttribute("category").ifEmpty { "other" }
        if (cat == "distortion") cat = "distort"
        if (cat == "glow") cat = "stylize"
        val desc = (strings["desc"] ?: "") + (if (parsed.tip.isNotEmpty()) (if (strings["desc"] != null) "\n" else "") + parsed.tip else "")
        return EffectDef(id, name, desc, cat, parsed.params, parsed.textures, passes, shader, script, reason.isEmpty(), reason)
    }
}

// ---- shapes ---------------------------------------------------------------------------

class ShapeDef(val id: String, val name: String, val params: List<ParamDef>, val script: String)
class ShapeGeo(val path: Path, val hw: Float, val hh: Float)

private class PPt(val x: Float, val y: Float, val ix: Float?, val iy: Float?, val ox: Float?, val oy: Float?)

object ShapeLib {
    private val defs = LinkedHashMap<String, ShapeDef>()
    private val latch = java.util.concurrent.CountDownLatch(1)
    @Volatile private var started = false
    private val scopes = HashMap<String, org.mozilla.javascript.Scriptable>()

    fun init(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        Thread {
            try {
                val out = ArrayList<ShapeDef>()
                for (n in (app.assets.list("shapes") ?: emptyArray()).sorted()) {
                    if (!n.endsWith(".xml")) continue
                    try {
                        val xml = app.assets.open("shapes/$n").bufferedReader().use { it.readText() }
                        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
                        val id = root.getAttribute("id").substringAfterLast('.')
                        val nameAttr = root.getAttribute("name")
                        val name = if (nameAttr.startsWith("@am:string/")) Labels.prettify(nameAttr.removePrefix("@am:string/").removePrefix("shape_")) else nameAttr
                        var pp = ParsedParams(emptyList(), emptyList(), "", emptySet())
                        for (top in kids(root)) if (top.tagName == "params") pp = EffectLib.parseParams(top, emptyMap())
                        val script = root.getElementsByTagName("script").item(0)?.textContent ?: continue
                        out.add(ShapeDef(id, name, pp.params, script))
                    } catch (e: Exception) { Log.e("FlowX", "shape $n: ${e.message}") }
                }
                synchronized(defs) { for (d in out) defs[d.id] = d }
            } finally { latch.countDown() }
        }.start()
    }

    private fun await() { if (started) try { latch.await() } catch (_: InterruptedException) { } }
    fun all(): List<ShapeDef> { await(); return synchronized(defs) { defs.values.toList() } }
    fun get(id: String): ShapeDef? { await(); return synchronized(defs) { defs[id] } }

    fun defaults(def: ShapeDef): HashMap<String, Float> {
        val m = HashMap<String, Float>()
        for (p in def.params) when (p.kind) {
            "spinner", "switch" -> m[p.id] = p.def
            "point" -> for (i in 0 until p.comps) m["${p.id}.${axName(i)}"] = p.vdef[i]
        }
        return m
    }

    private fun num(o: Any?): Float = org.mozilla.javascript.Context.toNumber(o).toFloat()

    private fun pt(o: Any?): FloatArray? {
        if (o is org.mozilla.javascript.NativeArray) return if (o.size >= 2) floatArrayOf(num(o[0]), num(o[1])) else null
        if (o is org.mozilla.javascript.Scriptable) {
            val x = org.mozilla.javascript.ScriptableObject.getProperty(o, "x")
            val y = org.mozilla.javascript.ScriptableObject.getProperty(o, "y")
            if (x != org.mozilla.javascript.Scriptable.NOT_FOUND && y != org.mozilla.javascript.Scriptable.NOT_FOUND) return floatArrayOf(num(x), num(y))
        }
        return null
    }

    @Synchronized
    fun geometry(def: ShapeDef, values: Map<String, Float>): ShapeGeo? {
        val cx = org.mozilla.javascript.Context.enter()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = org.mozilla.javascript.Context.VERSION_ES6
            val scope = scopes.getOrPut(def.id) {
                val s = cx.initStandardObjects(); cx.evaluateString(s, def.script, def.id, 1, null); s
            }
            val fn = scope.get("getPath", scope) as? org.mozilla.javascript.Function ?: return null
            val po = cx.newObject(scope)
            for (pd in def.params) when (pd.kind) {
                "point" -> {
                    val o = cx.newObject(scope)
                    o.put("x", o, (values["${pd.id}.x"] ?: pd.vdef[0]).toDouble())
                    o.put("y", o, (values["${pd.id}.y"] ?: pd.vdef[1]).toDouble())
                    po.put(pd.id, po, o)
                }
                "switch" -> po.put(pd.id, po, (values[pd.id] ?: pd.def) >= 0.5f)
                "spinner" -> po.put(pd.id, po, (values[pd.id] ?: pd.def).toDouble())
            }
            val res = fn.call(cx, scope, scope, arrayOf<Any>(po))
            return toGeo(res)
        } catch (e: Exception) {
            Log.e("FlowX", "shape ${def.id}: ${e.message}")
            return null
        } finally { org.mozilla.javascript.Context.exit() }
    }

    private fun toGeo(res: Any?): ShapeGeo? {
        val arr = res as? org.mozilla.javascript.NativeArray ?: return null
        val path = Path()
        path.fillType = Path.FillType.EVEN_ODD
        var cur = ArrayList<PPt>()
        fun seg(a: PPt, b: PPt) {
            if (a.ox == null && b.ix == null) path.lineTo(b.x, b.y)
            else path.cubicTo(a.ox ?: a.x, a.oy ?: a.y, b.ix ?: b.x, b.iy ?: b.y, b.x, b.y)
        }
        fun flush(closed: Boolean) {
            if (cur.isEmpty()) return
            val f = cur[0]
            path.moveTo(f.x, f.y)
            for (i in 1 until cur.size) seg(cur[i - 1], cur[i])
            if (closed && cur.size > 1) { seg(cur[cur.size - 1], f); path.close() }
            cur = ArrayList()
        }
        for (i in 0 until arr.size) {
            val e = arr[i]
            if (e is org.mozilla.javascript.NativeArray) {
                val p = pt(e) ?: continue
                cur.add(PPt(p[0], p[1], null, null, null, null))
            } else if (e is org.mozilla.javascript.Scriptable) {
                val cl = org.mozilla.javascript.ScriptableObject.getProperty(e, "closed")
                if (cl != org.mozilla.javascript.Scriptable.NOT_FOUND) {
                    if (org.mozilla.javascript.Context.toBoolean(cl)) flush(true)
                    continue
                }
                val pp = org.mozilla.javascript.ScriptableObject.getProperty(e, "p")
                val p = (if (pp != org.mozilla.javascript.Scriptable.NOT_FOUND) pt(pp) else pt(e)) ?: continue
                val pin = org.mozilla.javascript.ScriptableObject.getProperty(e, "in")
                val pout = org.mozilla.javascript.ScriptableObject.getProperty(e, "out")
                val ci = if (pin != org.mozilla.javascript.Scriptable.NOT_FOUND) pt(pin) else null
                val co = if (pout != org.mozilla.javascript.Scriptable.NOT_FOUND) pt(pout) else null
                cur.add(PPt(p[0], p[1], ci?.get(0), ci?.get(1), co?.get(0), co?.get(1)))
            }
        }
        flush(false)
        val r = RectF()
        path.computeBounds(r, true)
        var hw = max(abs(r.left), abs(r.right)); var hh = max(abs(r.top), abs(r.bottom))
        if (hw < 1f) hw = 1f
        if (hh < 1f) hh = 1f
        return ShapeGeo(path, hw, hh)
    }

    fun extent(geo: ShapeGeo, strokeW: Float): IntArray =
        intArrayOf(max(8, ceil(2f * (geo.hw + strokeW / 2f + 2f)).toInt()), max(8, ceil(2f * (geo.hh + strokeW / 2f + 2f)).toInt()))

    fun bitmap(sl: SceneLayer, q: Float = 1f): Bitmap? {
        val def = get(sl.shapeId ?: return null) ?: return null
        val geo = geometry(def, sl.shapeParams) ?: return null
        // large shapes are capped lower than text: a 4096 px square would be 64 MB
        val sc = min(q, max(1f, 2048f / max(sl.w, sl.h))).coerceAtMost(4096f / max(sl.w, sl.h))
        val bmp = Bitmap.createBitmap(max(1, (sl.w * sc).toInt()), max(1, (sl.h * sc).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(sc, sc)
        c.translate(sl.w / 2f, sl.h / 2f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (Color.alpha(sl.color) > 0) { p.style = Paint.Style.FILL; p.color = sl.color; c.drawPath(geo.path, p) }
        if (sl.strokeWidth > 0f) {
            p.style = Paint.Style.STROKE; p.strokeWidth = sl.strokeWidth; p.color = sl.strokeColor
            p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
            c.drawPath(geo.path, p)
        }
        return bmp
    }

    /** small white preview used by the shape picker */
    fun preview(def: ShapeDef, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val geo = geometry(def, defaults(def)) ?: return bmp
        val c = Canvas(bmp)
        val s = size * 0.4f / max(geo.hw, geo.hh)
        c.translate(size / 2f, size / 2f); c.scale(s, s)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.FILL; p.color = 0x553B82F6
        c.drawPath(geo.path, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f / s; p.color = Color.WHITE
        p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
        c.drawPath(geo.path, p)
        return bmp
    }
}

// ---- JS host for transform/opacity script effects ------------------------------------------

class ElState(var x: Float, var y: Float, var sx: Float, var sy: Float, var angle: Float, var alpha: Float)

object ScriptHost {
    private val scopes = HashMap<String, org.mozilla.javascript.Scriptable>()
    private val failed = HashSet<String>()

    private const val PRELUDE = """
var AM = (function () {
  var perm = new Array(512);
  var grad3 = [[1,1,0],[-1,1,0],[1,-1,0],[-1,-1,0],[1,0,1],[-1,0,1],[1,0,-1],[-1,0,-1],[0,1,1],[0,-1,1],[0,1,-1],[0,-1,-1]];
  var seed = 1234567;
  function rnd() { seed = (seed * 1664525 + 1013904223) % 4294967296; return seed / 4294967296; }
  var p = [];
  for (var i = 0; i < 256; i++) p[i] = i;
  for (var i = 255; i > 0; i--) { var j = Math.floor(rnd() * (i + 1)); var t = p[i]; p[i] = p[j]; p[j] = t; }
  for (var i = 0; i < 512; i++) perm[i] = p[i & 255];
  function corner(t, g, x, y, z) { if (t < 0) return 0; t *= t; return t * t * (grad3[g][0] * x + grad3[g][1] * y + grad3[g][2] * z); }
  function noise(xin, yin, zin) {
    var F3 = 1 / 3, G3 = 1 / 6;
    var s = (xin + yin + zin) * F3;
    var i = Math.floor(xin + s), j = Math.floor(yin + s), k = Math.floor(zin + s);
    var t = (i + j + k) * G3;
    var x0 = xin - (i - t), y0 = yin - (j - t), z0 = zin - (k - t);
    var i1, j1, k1, i2, j2, k2;
    if (x0 >= y0) {
      if (y0 >= z0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0; }
      else if (x0 >= z0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1; }
      else { i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1; }
    } else {
      if (y0 < z0) { i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1; }
      else if (x0 < z0) { i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1; }
      else { i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0; }
    }
    var x1 = x0 - i1 + G3, y1 = y0 - j1 + G3, z1 = z0 - k1 + G3;
    var x2 = x0 - i2 + 2 * G3, y2 = y0 - j2 + 2 * G3, z2 = z0 - k2 + 2 * G3;
    var x3 = x0 - 1 + 3 * G3, y3 = y0 - 1 + 3 * G3, z3 = z0 - 1 + 3 * G3;
    var ii = i & 255, jj = j & 255, kk = k & 255;
    var g0 = perm[ii + perm[jj + perm[kk]]] % 12;
    var g1 = perm[ii + i1 + perm[jj + j1 + perm[kk + k1]]] % 12;
    var g2 = perm[ii + i2 + perm[jj + j2 + perm[kk + k2]]] % 12;
    var g3 = perm[ii + 1 + perm[jj + 1 + perm[kk + 1]]] % 12;
    return 32 * (corner(0.6 - x0*x0 - y0*y0 - z0*z0, g0, x0, y0, z0) + corner(0.6 - x1*x1 - y1*y1 - z1*z1, g1, x1, y1, z1)
               + corner(0.6 - x2*x2 - y2*y2 - z2*z2, g2, x2, y2, z2) + corner(0.6 - x3*x3 - y3*y3 - z3*z3, g3, x3, y3, z3));
  }
  return {
    log: function () {},
    triangle: function (x) { var f = x - 0.25; f = f - Math.floor(f); return 4 * Math.abs(f - 0.5) - 1; },
    simplexNoise: function (x, y, z) { return noise(x || 0, y || 0, z || 0); }
  };
})();
"""

    private fun f(v: Double): String = if (v.isNaN() || v.isInfinite()) "0" else String.format(java.util.Locale.US, "%.6f", v)

    @Synchronized
    fun run(def: EffectDef, tSec: Double, frame: Int, fps: Int, durSec: Double, p: Map<String, Float>, el: ElState): Boolean {
        if (failed.contains(def.id)) return false
        val src = def.script ?: return false
        val cx = org.mozilla.javascript.Context.enter()
        try {
            cx.optimizationLevel = -1
            cx.languageVersion = org.mozilla.javascript.Context.VERSION_ES6
            val scope = scopes.getOrPut(def.id) {
                val s = cx.initStandardObjects()
                cx.evaluateString(s, PRELUDE, "prelude", 1, null)
                cx.evaluateString(s, src, def.id, 1, null)
                s
            }
            val sb = StringBuilder()
            sb.append("(function(){var env={time:").append(f(tSec)).append(",absTime:").append(f(tSec)).append(",inTime:").append(f(tSec))
                .append(",frame:").append(frame).append(",fps:").append(fps).append(",duration:").append(f(durSec))
                .append(",velocity:{x:0,y:0},scaleVelocity:0,angularVelocity:0,editMode:false,selected:false};")
            sb.append("var el={alpha:").append(f(el.alpha.toDouble())).append(",transform:{location:{x:").append(f(el.x.toDouble()))
                .append(",y:").append(f(el.y.toDouble())).append(",z:0},scale:{x:").append(f(el.sx.toDouble()))
                .append(",y:").append(f(el.sy.toDouble())).append("},angle:").append(f(el.angle.toDouble())).append("}};")
            sb.append("var p={")
            for (pd in def.params) {
                when (pd.kind) {
                    "spinner", "selector" -> sb.append('"').append(pd.id).append("\":").append(f((p[pd.id] ?: pd.def).toDouble())).append(',')
                    "switch" -> sb.append('"').append(pd.id).append("\":").append(if ((p[pd.id] ?: pd.def) >= 0.5f) "true" else "false").append(',')
                    "point", "xyz" -> {
                        sb.append('"').append(pd.id).append("\":{")
                        for (i in 0 until pd.comps) sb.append(axName(i)).append(':').append(f((p["${pd.id}.${axName(i)}"] ?: pd.vdef[i]).toDouble())).append(',')
                        sb.append("},")
                    }
                }
            }
            sb.append("};var r=animate(env,el,p);if(!r)r=el;")
            sb.append("return [r.transform.location.x,r.transform.location.y,r.transform.scale.x,r.transform.scale.y,r.transform.angle,r.alpha];})()")
            val res = cx.evaluateString(scope, sb.toString(), "call", 1, null) as org.mozilla.javascript.NativeArray
            fun v(i: Int): Float = org.mozilla.javascript.Context.toNumber(res[i]).toFloat().let { if (it.isNaN() || it.isInfinite()) 0f else it }
            el.x = v(0); el.y = v(1); el.sx = v(2); el.sy = v(3); el.angle = v(4); el.alpha = v(5)
            return true
        } catch (e: Exception) {
            Log.e("FlowX", "script ${def.id}: ${e.message}")
            failed.add(def.id)
            return false
        } finally { org.mozilla.javascript.Context.exit() }
    }
}

// =====================================================================================
//  GEOMETRY
// =====================================================================================

class Aff(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) {
    operator fun times(o: Aff) = Aff(
        a * o.a + c * o.b, b * o.a + d * o.b, a * o.c + c * o.d, b * o.c + d * o.d,
        a * o.tx + c * o.ty + tx, b * o.tx + d * o.ty + ty)

    fun inverse(): Aff {
        val det = a * d - b * c
        val ia = d / det; val ib = -b / det; val ic = -c / det; val id = a / det
        return Aff(ia, ib, ic, id, -(ia * tx + ic * ty), -(ib * tx + id * ty))
    }

    fun mapX(x: Double, y: Double) = a * x + c * y + tx
    fun mapY(x: Double, y: Double) = b * x + d * y + ty

    /** column-major mat4 so that M * v == this(v) */
    fun toMat4(): FloatArray = floatArrayOf(a.toFloat(), b.toFloat(), 0f, 0f, c.toFloat(), d.toFloat(), 0f, 0f,
        0f, 0f, 1f, 0f, tx.toFloat(), ty.toFloat(), 0f, 1f)

    /** column-major mat4 of the transpose, so that  vec4(p,0,1) * M == this(p) in GLSL */
    fun toMat4Transposed(): FloatArray = floatArrayOf(a.toFloat(), c.toFloat(), 0f, tx.toFloat(), b.toFloat(), d.toFloat(), 0f,
        ty.toFloat(), 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    companion object {
        fun translate(x: Double, y: Double) = Aff(1.0, 0.0, 0.0, 1.0, x, y)
        fun scale(x: Double, y: Double) = Aff(x, 0.0, 0.0, y, 0.0, 0.0)
        fun rotate(deg: Double): Aff {
            val r = Math.toRadians(deg); val cs = Math.cos(r); val sn = Math.sin(r)
            return Aff(cs, sn, -sn, cs, 0.0, 0.0)
        }
    }
}

object Geo {
    /** layer unit square (u right, v UP, 0..1) -> render pixels (x right, y DOWN) */
    fun layerPx(sl: SceneLayer, rw: Float, rh: Float, rs: Float): Aff {
        var m = Aff.translate(rw / 2.0, rh / 2.0) * Aff.scale(rs.toDouble(), rs.toDouble())
        sl.world?.let { m *= it }
        return m * Aff.translate(sl.x.toDouble(), sl.y.toDouble()) * Aff.rotate(sl.rot.toDouble()) *
            Aff.scale(sl.sx.toDouble(), sl.sy.toDouble()) * Aff.translate(-sl.w / 2.0, sl.h / 2.0) *
            Aff.scale(sl.w.toDouble(), -sl.h.toDouble())
    }

    /** pixels (y down) -> screen-normalised coordinates (0..1, y UP, like the effect shaders expect) */
    fun pxToNorm(w: Float, h: Float): Aff = Aff.translate(0.0, 1.0) * Aff.scale(1.0 / w, -1.0 / h)

    /** corners TL, TR, BR, BL in pixels (y down) */
    fun corners(aff: Aff, scale: Float): FloatArray {
        val us = doubleArrayOf(0.0, 1.0, 1.0, 0.0); val vs = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
        val q = FloatArray(8)
        for (i in 0 until 4) { q[i * 2] = (aff.mapX(us[i], vs[i]) * scale).toFloat(); q[i * 2 + 1] = (aff.mapY(us[i], vs[i]) * scale).toFloat() }
        return q
    }

    fun inQuad(q: FloatArray, x: Float, y: Float): Boolean {
        var neg = false; var pos = false
        for (i in 0 until 4) {
            val x1 = q[i * 2]; val y1 = q[i * 2 + 1]
            val x2 = q[((i + 1) % 4) * 2]; val y2 = q[((i + 1) % 4) * 2 + 1]
            val cr = (x2 - x1) * (y - y1) - (y2 - y1) * (x - x1)
            if (cr < 0) neg = true else if (cr > 0) pos = true
        }
        return !(neg && pos)
    }
}

// =====================================================================================
//  SCENE (immutable snapshot of one frame, handed to the GL thread)
// =====================================================================================

class SceneEffect(val def: EffectDef, val values: Map<String, Float>, val colors: Map<String, Int>, val time: Float = 0f)

class SceneLayer(
    val key: String, val type: String, val w: Int, val h: Int,
    val color: Int = 0, val shape: Int = 0, val corner: Float = 0f,
    val text: String = "", val textSize: Float = 0f, val textColor: Int = 0, val mediaPath: String? = null,
    val x: Float = 0f, val y: Float = 0f, val sx: Float = 1f, val sy: Float = 1f, val rot: Float = 0f,
    val opacity: Float = 1f, val blend: Int = 0, val effects: List<SceneEffect> = emptyList(),
    val shapeId: String? = null, val shapeParams: Map<String, Float> = emptyMap(),
    val strokeColor: Int = 0, val strokeWidth: Float = 0f,
    /** "video" only: time into the source file to show (ms) — the clip's own time 0 lines up with the layer's start. */
    val mediaTimeMs: Long = 0L,
    /** parent/group transform in project pixels around the canvas centre; null = unlinked */
    val world: Aff? = null
)

/** [guides] are null objects and groups: selectable in the editor, never rendered */
class Scene(val w: Int, val h: Int, val bg: Int, val layers: List<SceneLayer>, val guides: List<SceneLayer> = emptyList())

object SceneBuilder {
    private fun tri(x: Float): Float = 4f * abs((x - 0.25f) - floor(x - 0.25f) - 0.5f) - 1f

    /** integral of a frequency (Hz) track = number of cycles elapsed */
    private fun cycles(tr: Track?, base: Float, localMs: Long): Float {
        if (tr == null || tr.keys.isEmpty()) return base * localMs / 1000f
        var acc = 0f; var t = 0L
        while (t < localMs) {
            val n = min(16L, localMs - t)
            acc += tr.at(t + n / 2) * n / 1000f
            t += n
        }
        return acc
    }

    fun build(p: Project, tMs: Long, popId: String? = null, pop: Float = 1f, mediaDir: ((String) -> String?)? = null): Scene {
        val out = ArrayList<SceneLayer>()
        val guides = ArrayList<SceneLayer>()
        for (l in p.layers) {
            if (l.type == "audio") continue // sound only: nothing to draw, so no GL passes for it
            if (!l.visible || tMs < l.start || tMs >= l.end || !Links.groupsShow(p, l, tMs)) continue
            val lt = tMs - l.start
            val world = if (l.parentId == null && l.groupId == null) null else Links.inherited(p, l, tMs)
            if (l.type == "null" || l.type == "group") {
                val gw = if (l.w > 0) l.w else p.width()
                val gh = if (l.h > 0) l.h else p.height()
                val gs = l.valueAt("scale", 100f, lt) / 100f
                guides.add(SceneLayer(key = l.id, type = l.type, w = gw, h = gh,
                    x = l.valueAt("x", 0f, lt), y = l.valueAt("y", 0f, lt), sx = gs,
                    sy = l.tracks["scaleY"]?.at(lt)?.div(100f) ?: gs, rot = l.valueAt("rot", 0f, lt), world = world))
                continue
            }
            val sxBase = l.valueAt("scale", 100f, lt) / 100f
            val syBase = l.tracks["scaleY"]?.at(lt)?.div(100f) ?: sxBase
            val el = ElState(l.valueAt("x", 0f, lt), l.valueAt("y", 0f, lt), sxBase, syBase, l.valueAt("rot", 0f, lt), 1f)
            val fx = ArrayList<SceneEffect>()
            for (e in l.effects) {
                if (!e.enabled) continue
                val def = EffectLib.get(e.defId) ?: continue
                if (!def.supported) continue
                val vals = HashMap<String, Float>()
                val cols = HashMap<String, Int>()
                for (pd in def.params) {
                    when (pd.kind) {
                        "spinner", "switch", "selector" -> {
                            val tr = l.tracks["fx.${e.uid}.${pd.id}"]
                            vals[pd.id] = if (def.scriptOnly && pd.unit == "hz") cycles(tr, pd.def, lt) else (tr?.at(lt) ?: pd.def)
                        }
                        "point", "xyz" -> for (c in 0 until pd.comps)
                            vals["${pd.id}.${axName(c)}"] = l.tracks["fx.${e.uid}.${pd.id}.${axName(c)}"]?.at(lt) ?: pd.vdef[c]
                        "color" -> cols[pd.id] = e.colors[pd.id] ?: pd.defColor
                    }
                }
                if (def.scriptOnly) {
                    when (def.tail) {
                        "blink2" -> { val c = vals["freq"] ?: 0f; if (c - floor(c) > 0.5f) el.alpha = 0f }
                        "oscillate2" -> {
                            val a = (vals["angle"] ?: 45f) * (PI.toFloat() / 180f)
                            val cyc = vals["freq"] ?: 0f
                            val ph = vals["phase"] ?: 0f
                            val mag = vals["mag"] ?: 25f
                            val m = if ((vals["type"] ?: 0f) < 0.5f) sin((cyc + ph * 2f) * 3.14159f) else tri((cyc + ph * 2f) / 2f + ph)
                            el.x += sin(a) * mag * m
                            el.y += cos(a) * mag * m
                        }
                        else -> ScriptHost.run(def, lt / 1000.0, (lt * p.fps / 1000).toInt(), p.fps, (l.end - l.start) / 1000.0, vals, el)
                    }
                } else fx.add(SceneEffect(def, vals, cols, lt / 1000f))
            }
            val lw = if (l.w > 0) l.w else p.width()
            val lh = if (l.h > 0) l.h else p.height()
            val popMul = if (l.id == popId) pop else 1f
            val media = l.media?.let { m -> mediaDir?.invoke(m) }
            // the source position at the layer's own start is l.mediaInMs (0 unless the left edge was
            // trimmed), so the frame right at a trim point keeps matching what was visible just before it;
            // once play runs past the source length it freezes on the last frame instead of looping or going blank.
            val rawMediaTime = lt + l.mediaInMs
            val mediaTimeMs = if (l.type == "video") rawMediaTime.coerceIn(0L, if (l.srcDur > 0L) l.srcDur - 1L else rawMediaTime) else 0L
            out.add(SceneLayer(
                key = l.id, type = l.type, w = lw, h = lh, color = l.color, shape = l.shape, corner = l.corner,
                text = l.text, textSize = l.textSize, textColor = l.textColor, mediaPath = media,
                x = el.x, y = el.y, sx = el.sx * popMul, sy = el.sy * popMul, rot = el.angle,
                opacity = (l.valueAt("opacity", 100f, lt) / 100f).coerceIn(0f, 1f) * el.alpha.coerceIn(0f, 1f) *
                    (if (l.id == popId) pop.coerceIn(0f, 1f) else 1f) * Links.groupOpacity(p, l, tMs),
                blend = l.blend, effects = fx, shapeId = l.shapeId, shapeParams = HashMap(l.shapeParams),
                strokeColor = l.strokeColor, strokeWidth = l.strokeWidth, mediaTimeMs = mediaTimeMs, world = world))
        }
        return Scene(p.width(), p.height(), p.bg, out, guides)
    }
}

// =====================================================================================
//  TEXT / MEDIA / SAMPLE BITMAPS
// =====================================================================================

object ContentArt {
    private fun paint(size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size; this.color = color; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    fun measureText(text: String, size: Float): IntArray {
        val p = paint(size, Color.WHITE)
        val lines = text.split("\n")
        var mw = 0f
        for (l in lines) mw = max(mw, p.measureText(l))
        val fm = p.fontMetrics
        val lh = fm.descent - fm.ascent
        val pad = size * 0.25f
        return intArrayOf(ceil(mw + pad * 2).toInt().coerceAtLeast(16), ceil(lh * lines.size + pad * 2).toInt().coerceAtLeast(16))
    }

    fun textBitmap(text: String, size: Float, color: Int, w: Int, h: Int, q: Float = 1f): Bitmap {
        val sc = min(q, 4096f / max(w, h))
        val bmp = Bitmap.createBitmap(max(1, (w * sc).toInt()), max(1, (h * sc).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(sc, sc)
        val p = paint(size, color).apply { isSubpixelText = true; isLinearText = true }
        val fm = p.fontMetrics
        val lh = fm.descent - fm.ascent
        val pad = size * 0.25f
        text.split("\n").forEachIndexed { i, line -> c.drawText(line, w / 2f, pad + i * lh - fm.ascent, p) }
        return bmp
    }

    fun decodeMedia(path: String, maxSide: Int = 2048): Bitmap? {
        val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var ss = 1
        while (max(o.outWidth, o.outHeight) / ss > maxSide) ss *= 2
        val o2 = BitmapFactory.Options(); o2.inSampleSize = ss
        return BitmapFactory.decodeFile(path, o2)
    }

    fun decodeVideoFrame(path: String, timeMs: Long, maxSide: Int = 2048): Bitmap? =
        VideoFrameCache.frameAt(path, timeMs * 1000L, maxSide)

    /** colourful test card used to render effect thumbnails */
    fun sample(sz: Int): Bitmap {
        val b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val s = sz.toFloat()
        p.shader = LinearGradient(0f, 0f, s, s, 0xFFFF6B6B.toInt(), 0xFF4D96FF.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(0f, 0f, s, s, s * 0.14f, s * 0.14f, p)
        p.shader = null
        p.color = 0xFFFFD93D.toInt(); c.drawCircle(s * 0.34f, s * 0.35f, s * 0.17f, p)
        p.color = 0xFF2BD9A4.toInt(); c.drawRoundRect(s * 0.5f, s * 0.2f, s * 0.86f, s * 0.5f, s * 0.05f, s * 0.05f, p)
        p.color = Color.WHITE; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = s * 0.27f; p.textAlign = Paint.Align.CENTER
        c.drawText("FX", s * 0.5f, s * 0.82f, p)
        p.color = 0x55000000; c.drawRect(s * 0.08f, s * 0.9f, s * 0.92f, s * 0.93f, p)
        return b
    }
}

/** Probes a freshly-imported video/audio file for the facts we must know before it can become a layer:
 *  the source is either read in full (ground truth from the file itself) or rejected — nothing here is guessed. */
object MediaProbe {
    class VideoInfo(val durationMs: Long, val w: Int, val h: Int)

    fun video(path: String): VideoInfo? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            // a portrait-shot clip carries its upright size as 90°/270° rotation metadata on a landscape frame buffer
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            if (dur <= 0L || w <= 0 || h <= 0) null else VideoInfo(dur, w, h)
        } catch (e: Exception) { Log.e("FlowX", "probe video ($path): ${e.message}"); null }
        finally { try { r.release() } catch (_: Exception) { } }
    }

    fun audioDurationMs(path: String): Long? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
        } catch (e: Exception) { Log.e("FlowX", "probe audio ($path): ${e.message}"); null }
        finally { try { r.release() } catch (_: Exception) { } }
    }
}

/** Keeps a handful of MediaMetadataRetriever instances open (re-opening + re-parsing a file on every single
 *  frame request would dominate render time) and decodes one frame at a time on demand. This is a plain
 *  seek-and-decode approach, not a decode pipeline: correct at any timestamp, but not built for many
 *  simultaneous video layers at full frame rate — see the status note this ships with. */
object VideoFrameCache {
    private val retrievers = LinkedHashMap<String, android.media.MediaMetadataRetriever?>()
    private const val MAX_OPEN = 6

    @Synchronized
    private fun retrieverFor(path: String): android.media.MediaMetadataRetriever? {
        if (retrievers.containsKey(path)) return retrievers[path]
        if (retrievers.size >= MAX_OPEN) {
            val oldest = retrievers.keys.iterator().next()
            retrievers.remove(oldest)?.let { try { it.release() } catch (_: Exception) { } }
        }
        val r = android.media.MediaMetadataRetriever()
        val ok = try { r.setDataSource(path); true } catch (e: Exception) { Log.e("FlowX", "open video ($path): ${e.message}"); false }
        val stored = if (ok) r else null
        retrievers[path] = stored
        return stored
    }

    /** Decodes the frame closest to [timeUs] (µs into the file), downscaled so neither side exceeds [maxSide]. */
    fun frameAt(path: String, timeUs: Long, maxSide: Int): Bitmap? {
        val r = retrieverFor(path) ?: return null
        val raw = try {
            r.getFrameAtTime(timeUs.coerceAtLeast(0L), android.media.MediaMetadataRetriever.OPTION_CLOSEST)
        } catch (e: Exception) { Log.e("FlowX", "frame decode ($path): ${e.message}"); null } ?: return null
        val m = max(raw.width, raw.height)
        if (m <= maxSide) return raw
        val sc = maxSide.toFloat() / m
        val scaled = Bitmap.createScaledBitmap(raw, max(1, (raw.width * sc).toInt()), max(1, (raw.height * sc).toInt()), true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    @Synchronized
    fun releaseAll() {
        for (r in retrievers.values) try { r?.release() } catch (_: Exception) { }
        retrievers.clear()
    }
}

// =====================================================================================
//  GL COMPOSITOR – renders a Scene into render targets; used by preview, export and thumbnails
//  Convention (matches the effect dialect): screen/layer normalised coordinates are y-UP,
//  render targets hold the image upright in GL orientation (row 0 = bottom).
// =====================================================================================

class RTarget(val w: Int, val h: Int, private val nearest: Boolean = false) {
    var tex = 0
    var fbo = 0

    fun create() {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0); tex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        val f = if (nearest) GLES30.GL_NEAREST else GLES30.GL_LINEAR
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, f)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, f)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, ids, 0); fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        val st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (st != GLES30.GL_FRAMEBUFFER_COMPLETE) throw RuntimeException("FBO incomplete: 0x" + Integer.toHexString(st) + " (${w}x$h)")
    }

    fun destroy() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
    }
}

class Prog(val id: Int) {
    private val locs = HashMap<String, Int>()
    fun loc(n: String): Int = locs.getOrPut(n) { GLES30.glGetUniformLocation(id, n) }
}

class FxProg(val prog: Prog, val intMode: Boolean)

class Compositor {
    /** effect id -> compile error text */
    val errors = HashMap<String, String>()
    private val reported = HashSet<String>()

    private var rw = 0
    private var rh = 0
    private var compA: RTarget? = null
    private var compB: RTarget? = null
    private var p0: RTarget? = null
    private var p1: RTarget? = null
    private val buffers = HashMap<String, RTarget>()
    private var dummyTex = 0

    private var progShape: Prog? = null
    private var progTex: Prog? = null
    private var progBlit: Prog? = null
    private var progComp: Prog? = null
    private var progOes: Prog? = null
    private class VidTex(val path: String, val dec: VideoDecoder?)
    private val vids = HashMap<String, VidTex>()
    private val seenVid = HashSet<String>()
    private val fxProgs = HashMap<String, FxProg?>()

    private class Tex(val id: Int, val key: String)
    private val texCache = HashMap<String, Tex>()
    private val seen = HashSet<String>()

    private val FS_MAT = floatArrayOf(2f, 0f, 0f, 0f, 0f, 2f, 0f, 0f, 0f, 0f, 1f, 0f, -1f, -1f, 0f, 1f)

    companion object {
        private const val VS = """#version 300 es
uniform mat4 uM;
out vec2 vUv;
void main() {
  vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
  vUv = c;
  gl_Position = uM * vec4(c, 0.0, 1.0);
}"""

        private const val FS_SHAPE = """#version 300 es
precision highp float;
in vec2 vUv;
uniform vec4 uColor;
uniform vec2 uSize;
uniform int uShape;
uniform float uCorner;
out vec4 o;
void main() {
  vec2 p = (vUv - 0.5) * uSize;
  vec2 hb = uSize * 0.5;
  float d;
  if (uShape == 1) {
    vec2 q = p / hb;
    d = (length(q) - 1.0) * min(hb.x, hb.y);
  } else {
    float r = min(uCorner, min(hb.x, hb.y));
    vec2 q = abs(p) - hb + r;
    d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
  }
  float w = max(fwidth(d), 0.0001);
  float a = clamp(0.5 - d / w, 0.0, 1.0) * uColor.a;
  o = vec4(uColor.rgb * a, a);
}"""

        // bitmaps have their first row at the top, layer v runs upwards -> flip when sampling
        private const val FS_TEX = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uTex;
out vec4 o;
void main() { o = texture(uTex, vec2(vUv.x, 1.0 - vUv.y)); }"""

        // video frames come from MediaCodec as an external (OES) texture; uST carries crop, rotation and the vertical flip
        private const val FS_OES = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vUv;
uniform samplerExternalOES uTex;
uniform mat4 uST;
out vec4 o;
void main() { o = vec4(texture(uTex, (uST * vec4(vUv, 0.0, 1.0)).xy).rgb, 1.0); }"""

        private const val FS_BLIT = """#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uTex;
uniform float uFlip;
out vec4 o;
void main() {
  vec2 uv = vec2(vUv.x, mix(vUv.y, 1.0 - vUv.y, uFlip));
  o = texture(uTex, uv);
}"""

        private const val FS_COMP = """#version 300 es
precision highp float;
uniform sampler2D uDst;
uniform sampler2D uSrc;
uniform vec2 uSize;
uniform float uOpacity;
uniform int uMode;
out vec4 o;
void main() {
  vec2 uv = gl_FragCoord.xy / uSize;
  vec4 d = texture(uDst, uv);
  vec4 s = texture(uSrc, uv);
  if (uMode == 4) { o = mix(d, s, uOpacity); return; }
  s *= uOpacity;
  if (uMode == 1) { o = d + s; }
  else if (uMode == 2) { o = vec4(s.rgb * (1.0 - d.a) + d.rgb * (1.0 - s.a) + s.rgb * d.rgb, s.a + d.a - s.a * d.a); }
  else if (uMode == 3) { o = vec4(s.rgb + d.rgb - s.rgb * d.rgb, s.a + d.a - s.a * d.a); }
  else { o = s + d * (1.0 - s.a); }
}"""

        private val RESERVED = listOf("common", "partition", "active", "filter", "resource", "flat", "smooth", "centroid", "layout",
            "patch", "sample", "input", "output", "half", "fixed", "long", "short", "unsigned", "superp", "namespace", "using",
            "sizeof", "cast", "class", "union", "enum", "typedef", "template", "this", "packed", "goto", "inline", "noinline",
            "volatile", "public", "static", "extern", "external", "interface", "double")
        private val BUILTIN_CLASH = setOf("round", "roundEven", "trunc", "transpose", "determinant", "inverse", "outerProduct",
            "sinh", "cosh", "tanh", "asinh", "acosh", "atanh", "isnan", "isinf", "texture", "textureLod", "texelFetch", "textureSize")
        private fun un(id: String): String = if (id in RESERVED) "kf_$id" else id
        private val FN_DECL = Regex("\\b(?:float|int|bool|void|vec[234]|ivec[234]|bvec[234]|mat[234])\\s+(\\w+)\\s*\\(")
    }

    // ---- GL helpers ----------------------------------------------------------------

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val st = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, st, 0)
        if (st[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            GLES30.glDeleteShader(s)
            throw RuntimeException(log)
        }
        return s
    }

    private fun link(vs: String, fs: String): Prog {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val st = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, st, 0)
        GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
        if (st[0] == 0) { val log = GLES30.glGetProgramInfoLog(p); GLES30.glDeleteProgram(p); throw RuntimeException(log) }
        return Prog(p)
    }

    fun initGl() {
        release()
        progShape = link(VS, FS_SHAPE)
        progTex = link(VS, FS_TEX)
        progBlit = link(VS, FS_BLIT)
        progComp = link(VS, FS_COMP)
        // no external-image extension on this GPU -> video falls back to the slow bitmap path instead of failing
        progOes = try { link(VS, FS_OES) } catch (e: Exception) { Log.e("FlowX", "OES video shader unavailable: ${e.message}"); null }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0); dummyTex = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, dummyTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
            ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()))
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
    }

    fun release() {
        for (t in listOfNotNull(compA, compB, p0, p1)) t.destroy()
        compA = null; compB = null; p0 = null; p1 = null
        for (t in buffers.values) t.destroy()
        buffers.clear()
        for (t in texCache.values) GLES30.glDeleteTextures(1, intArrayOf(t.id), 0)
        texCache.clear()
        for (v in vids.values) v.dec?.close(true)
        vids.clear()
        for (p in listOfNotNull(progShape, progTex, progBlit, progComp, progOes)) GLES30.glDeleteProgram(p.id)
        for (p in fxProgs.values) if (p != null) GLES30.glDeleteProgram(p.prog.id)
        fxProgs.clear()
        progShape = null; progTex = null; progBlit = null; progComp = null; progOes = null
        if (dummyTex != 0) { GLES30.glDeleteTextures(1, intArrayOf(dummyTex), 0); dummyTex = 0 }
        rw = 0; rh = 0
    }

    private fun ensure(w: Int, h: Int) {
        if (w == rw && h == rh && compA != null) return
        for (t in listOfNotNull(compA, compB, p0, p1)) t.destroy()
        for (t in buffers.values) t.destroy()
        buffers.clear()
        rw = w; rh = h
        compA = RTarget(w, h).also { it.create() }; compB = RTarget(w, h).also { it.create() }
        p0 = RTarget(w, h).also { it.create() }; p1 = RTarget(w, h).also { it.create() }
    }

    private fun bufferTarget(id: String): RTarget =
        buffers.getOrPut(id) { RTarget(rw, rh, true).also { it.create() } }

    private fun bindTarget(t: RTarget) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        GLES30.glViewport(0, 0, t.w, t.h)
    }

    private fun clear(r: Float, g: Float, b: Float, a: Float) {
        GLES30.glClearColor(r, g, b, a); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun quad(p: Prog, m: FloatArray) {
        GLES30.glUniformMatrix4fv(p.loc("uM"), 1, false, m, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun bindTex(unit: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
    }

    // ---- content textures (text / media / shapes / sample) ----------------------------

    private fun contentTex(sl: SceneLayer, shown: Float = 1f): Int {
        // text and shapes are vectors: draw them at the size they appear, in steps so animations don't redraw every frame
        val q = if (sl.type == "text" || sl.type == "shape")
            2.0.pow(ceil(log2(shown.coerceIn(1f, 8f).toDouble()) * 3.0 - 0.001) / 3.0).toFloat() else 1f
        val key = when {
            sl.type == "text" -> "t|${sl.text}|${sl.textSize}|${sl.textColor}|${sl.w}|${sl.h}|$q"
            sl.type == "media" -> "m|${sl.mediaPath}"
            sl.type == "video" -> "v|${sl.mediaPath}|${sl.mediaTimeMs}"
            sl.type == "sample" -> "sample"
            sl.type == "shape" && sl.shapeId != null ->
                "s|${sl.shapeId}|${sl.shapeParams.toSortedMap()}|${sl.color}|${sl.strokeColor}|${sl.strokeWidth}|${sl.w}|${sl.h}|$q"
            else -> return 0
        }
        seen.add(sl.key)
        val old = texCache[sl.key]
        if (old != null && old.key == key) return old.id
        if (old != null) { GLES30.glDeleteTextures(1, intArrayOf(old.id), 0); texCache.remove(sl.key) }
        val bmp: Bitmap = when (sl.type) {
            "text" -> ContentArt.textBitmap(sl.text, sl.textSize, sl.textColor, sl.w, sl.h, q)
            "sample" -> ContentArt.sample(512)
            "shape" -> ShapeLib.bitmap(sl, q) ?: return 0
            "video" -> (sl.mediaPath?.let { ContentArt.decodeVideoFrame(it, sl.mediaTimeMs) }) ?: return 0
            else -> (sl.mediaPath?.let { ContentArt.decodeMedia(it) }) ?: return 0
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        // mipmaps keep shrunken photos and text smooth instead of jagged; video frames change too often for them
        val mip = sl.type != "video"
        if (mip) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (mip) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        bmp.recycle()
        texCache[sl.key] = Tex(ids[0], key)
        return ids[0]
    }

    // ---- effect programs --------------------------------------------------------------

    private fun buildEffectSource(def: EffectDef, intMode: Boolean): String {
        var src = def.shader ?: ""
        src = src.replace(Regex("(?m)^\\s*#\\s*(version|extension).*$"), "")
        for (t in def.textures) {
            src = src.replace(Regex("\\b${t.id}\\.texture\\b"), "u_${t.id}_tex")
            src = src.replace(Regex("\\b${t.id}\\.size\\b"), "u_${t.id}_size")
        }
        // functions the user shader defines that are built-ins in GLSL ES 3.00
        for (m in FN_DECL.findAll(src)) {
            val n = m.groupValues[1]
            if (n in BUILTIN_CLASH) src = src.replace(Regex("\\b$n\\b"), "kf_$n")
        }
        // words that are reserved in GLSL ES 3.00 but plain identifiers in the effect dialect
        for (w in RESERVED) src = src.replace(Regex("\\b$w\\b"), "kf_$w")
        val sb = StringBuilder()
        sb.append("#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n")
        sb.append("uniform vec2 acScreenSize;\nuniform vec2 acLayerSize;\nuniform mat4 acLayerToScreen;\nuniform mat4 acScreenToLayer;\nuniform int acPass;\n")
        sb.append("uniform float acTime;\nuniform vec2 acLayerCenter;\nuniform vec2 acLayerCenterNorm;\nuniform vec2 acPreviewSize;\n")
        sb.append("uniform vec2 acLayerPivot;\nuniform bool acShowGuides;\nuniform vec2 acLayerSizeNorm;\nuniform vec2 acProjectSize;\n")
        sb.append("uniform vec2 acVelocity;\nuniform float acAngularVelocity;\nuniform float acScaleVelocity;\n")
        sb.append("out vec4 kf_fragColor;\n#define gl_FragColor kf_fragColor\n#define texture2D texture\n#define texture2DLod textureLod\n")
        sb.append("#define acScreenNorm (gl_FragCoord.xy / acScreenSize)\n")
        sb.append("#define acLayerNorm ((acScreenToLayer * vec4(acScreenNorm, 0.0, 1.0)).xy)\n")
        sb.append("vec2 getTexSize(vec2 s) { return s; }\n")
        sb.append("vec4 texture2DCv(sampler2D s, vec2 uv) { if (uv.x < 0.0 || uv.y < 0.0 || uv.x > 1.0 || uv.y > 1.0) return vec4(0.0); return texture(s, uv); }\n")
        for (t in def.textures) sb.append("uniform sampler2D u_${t.id}_tex;\nuniform vec2 u_${t.id}_size;\n")
        for (p in def.params) when (p.kind) {
            "spinner" -> sb.append(if (intMode && p.intType) "uniform int ${un(p.id)};\n" else "uniform float ${un(p.id)};\n")
            "switch" -> sb.append("uniform bool ${un(p.id)};\n")
            "selector" -> sb.append("uniform int ${un(p.id)};\n")
            "color" -> sb.append("uniform vec4 ${un(p.id)};\n")
            "point" -> sb.append("uniform vec2 ${un(p.id)};\n")
            "xyz" -> sb.append("uniform vec3 ${un(p.id)};\n")
        }
        sb.append(src)
        return sb.toString()
    }

    private fun programFor(def: EffectDef): FxProg? {
        if (fxProgs.containsKey(def.id)) return fxProgs[def.id]
        var res: FxProg? = null
        val hasInt = def.params.any { it.kind == "spinner" && it.intType }
        var lastErr = ""
        for (mode in (if (hasInt) listOf(false, true) else listOf(false))) {
            try {
                res = FxProg(link(VS, buildEffectSource(def, mode)), mode)
                break
            } catch (e: Exception) { lastErr = e.message ?: "compile error" }
        }
        if (res == null) {
            errors[def.id] = lastErr
            Log.e("FlowX", "effect ${def.id} failed: ${lastErr.take(400)}")
        }
        fxProgs[def.id] = res
        return res
    }

    fun takeNewErrors(): List<String> {
        val out = ArrayList<String>()
        for ((k, v) in errors) if (reported.add(k)) out.add("${EffectLib.get(k)?.name ?: k}: ${v.take(300)}")
        return out
    }

    // ---- frame ------------------------------------------------------------------------

    fun render(sc: Scene, w: Int, h: Int): RTarget {
        ensure(w, h)
        seen.clear()
        seenVid.clear()
        val rs = w.toFloat() / sc.w
        var cur = compA!!
        var other = compB!!
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        bindTarget(cur)
        clear(Color.red(sc.bg) / 255f, Color.green(sc.bg) / 255f, Color.blue(sc.bg) / 255f, 1f)

        for (sl in sc.layers) {
            val aff = Geo.layerPx(sl, w.toFloat(), h.toFloat(), rs)
            val content = p0!!
            if (sl.type == "adjust") {
                bindTarget(content)
                blit(cur.tex, 0f)
            } else {
                bindTarget(content)
                clear(0f, 0f, 0f, 0f)
                drawContent(sl, aff, w, h)
            }
            var inT = content
            var outT = p1!!
            for (se in sl.effects) {
                if (runEffect(se, inT, outT, cur, sl, aff, w, h, rs)) { val t = inT; inT = outT; outT = t }
            }
            // composite
            bindTarget(other)
            val pc = progComp!!
            GLES30.glUseProgram(pc.id)
            bindTex(0, cur.tex); bindTex(1, inT.tex)
            GLES30.glUniform1i(pc.loc("uDst"), 0); GLES30.glUniform1i(pc.loc("uSrc"), 1)
            GLES30.glUniform2f(pc.loc("uSize"), w.toFloat(), h.toFloat())
            GLES30.glUniform1f(pc.loc("uOpacity"), sl.opacity)
            GLES30.glUniform1i(pc.loc("uMode"), if (sl.type == "adjust") 4 else sl.blend)
            quad(pc, FS_MAT)
            val t = cur; cur = other; other = t
        }
        // a decoder is a hardware codec instance: keep a few for layers that just left the frame, drop the rest
        if (vids.size > 3) {
            val vit = vids.entries.iterator()
            while (vit.hasNext()) { val e = vit.next(); if (!seenVid.contains(e.key)) { e.value.dec?.close(true); vit.remove() } }
        }
        if (texCache.size > 16) {
            val it = texCache.entries.iterator()
            while (it.hasNext()) { val e = it.next(); if (!seen.contains(e.key)) { GLES30.glDeleteTextures(1, intArrayOf(e.value.id), 0); it.remove() } }
        }
        return cur
    }

    private fun blit(tex: Int, flip: Float) {
        val pb = progBlit!!
        GLES30.glUseProgram(pb.id)
        bindTex(0, tex)
        GLES30.glUniform1i(pb.loc("uTex"), 0)
        GLES30.glUniform1f(pb.loc("uFlip"), flip)
        quad(pb, FS_MAT)
    }

    private fun drawContent(sl: SceneLayer, aff: Aff, w: Int, h: Int) {
        val m = (Aff.translate(-1.0, -1.0) * Aff.scale(2.0, 2.0) * Geo.pxToNorm(w.toFloat(), h.toFloat()) * aff).toMat4()
        val bitmapBased = sl.type == "text" || sl.type == "media" || sl.type == "video" || sl.type == "sample" || (sl.type == "shape" && sl.shapeId != null)
        if (!bitmapBased && (sl.type == "solid" || sl.type == "shape")) {
            val p = progShape!!
            GLES30.glUseProgram(p.id)
            GLES30.glUniform4f(p.loc("uColor"), Color.red(sl.color) / 255f, Color.green(sl.color) / 255f,
                Color.blue(sl.color) / 255f, Color.alpha(sl.color) / 255f)
            GLES30.glUniform2f(p.loc("uSize"), sl.w.toFloat(), sl.h.toFloat())
            GLES30.glUniform1i(p.loc("uShape"), if (sl.type == "solid") 0 else sl.shape)
            GLES30.glUniform1f(p.loc("uCorner"), if (sl.type == "solid") 0f else sl.corner)
            quad(p, m)
        } else if (bitmapBased) {
            if (sl.type == "video" && drawVideoOes(sl, m)) return
            val shown = max(hypot(aff.a, aff.b) / sl.w, hypot(aff.c, aff.d) / sl.h).toFloat()
            val t = contentTex(sl, shown)
            if (t == 0) return
            val p = progTex!!
            GLES30.glUseProgram(p.id)
            bindTex(0, t)
            GLES30.glUniform1i(p.loc("uTex"), 0)
            quad(p, m)
        }
    }

    /** Hardware-decoded video straight into the layer. Returns false when this layer has to use the bitmap fallback. */
    private fun drawVideoOes(sl: SceneLayer, m: FloatArray): Boolean {
        val po = progOes ?: return false
        val path = sl.mediaPath ?: return false
        seenVid.add(sl.key)
        var v = vids[sl.key]
        if (v != null && v.path != path) { v.dec?.close(true); vids.remove(sl.key); v = null }
        if (v == null) { v = VidTex(path, VideoDecoder.open(path)); vids[sl.key] = v }
        val d = v.dec ?: return false
        d.frameAt(sl.mediaTimeMs * 1000L)
        if (d.broken) { d.close(true); vids[sl.key] = VidTex(path, null); return false }
        if (!d.hasFrame) return true
        GLES30.glUseProgram(po.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, d.texId)
        GLES30.glUniform1i(po.loc("uTex"), 0)
        GLES30.glUniformMatrix4fv(po.loc("uST"), 1, false, d.stMatrix, 0)
        quad(po, m)
        return true
    }

    private fun runEffect(se: SceneEffect, input: RTarget, out: RTarget, comp: RTarget, sl: SceneLayer, aff: Aff,
                          w: Int, h: Int, rs: Float): Boolean {
        val def = se.def
        val fx = programFor(def) ?: return false
        val prog = fx.prog
        GLES30.glUseProgram(prog.id)
        val cxPx = aff.mapX(0.5, 0.5).toFloat(); val cyPx = aff.mapY(0.5, 0.5).toFloat()
        GLES30.glUniform2f(prog.loc("acScreenSize"), w.toFloat(), h.toFloat())
        GLES30.glUniform2f(prog.loc("acLayerSize"), sl.w * rs, sl.h * rs)
        val fn = Geo.pxToNorm(w.toFloat(), h.toFloat()) * aff
        GLES30.glUniformMatrix4fv(prog.loc("acLayerToScreen"), 1, false, fn.toMat4Transposed(), 0)
        GLES30.glUniformMatrix4fv(prog.loc("acScreenToLayer"), 1, false, fn.inverse().toMat4(), 0)
        GLES30.glUniformMatrix4fv(prog.loc("uM"), 1, false, FS_MAT, 0)
        GLES30.glUniform1f(prog.loc("acTime"), se.time)
        GLES30.glUniform2f(prog.loc("acLayerCenter"), cxPx, cyPx)
        GLES30.glUniform2f(prog.loc("acLayerCenterNorm"), cxPx / w, 1f - cyPx / h)
        GLES30.glUniform2f(prog.loc("acPreviewSize"), w.toFloat(), h.toFloat())
        GLES30.glUniform2f(prog.loc("acLayerPivot"), 0f, 0f)
        GLES30.glUniform1i(prog.loc("acShowGuides"), 0)
        GLES30.glUniform2f(prog.loc("acLayerSizeNorm"), sl.w * rs / w, sl.h * rs / h)
        GLES30.glUniform2f(prog.loc("acProjectSize"), w / rs, h / rs)
        GLES30.glUniform2f(prog.loc("acVelocity"), 0f, 0f)
        GLES30.glUniform1f(prog.loc("acAngularVelocity"), 0f)
        GLES30.glUniform1f(prog.loc("acScaleVelocity"), 0f)
        for (pd in def.params) {
            val loc = prog.loc(un(pd.id))
            when (pd.kind) {
                "spinner" -> {
                    val v = se.values[pd.id] ?: pd.def
                    if (fx.intMode && pd.intType) GLES30.glUniform1i(loc, v.roundToInt()) else GLES30.glUniform1f(loc, v)
                }
                "switch" -> GLES30.glUniform1i(loc, if ((se.values[pd.id] ?: pd.def) >= 0.5f) 1 else 0)
                "selector" -> GLES30.glUniform1i(loc, (se.values[pd.id] ?: pd.def).roundToInt())
                "color" -> {
                    val c = se.colors[pd.id] ?: pd.defColor
                    GLES30.glUniform4f(loc, Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f,
                        if (pd.hasAlpha) Color.alpha(c) / 255f else 1f)
                }
                "point" -> GLES30.glUniform2f(loc, (se.values["${pd.id}.x"] ?: pd.vdef[0]) * rs, (se.values["${pd.id}.y"] ?: pd.vdef[1]) * rs)
                "xyz" -> GLES30.glUniform3f(loc, se.values["${pd.id}.x"] ?: pd.vdef[0], se.values["${pd.id}.y"] ?: pd.vdef[1], se.values["${pd.id}.z"] ?: pd.vdef[2])
            }
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        for ((k, target) in def.passes.withIndex()) {
            val dst = if (target != null) bufferTarget(target) else out
            for ((i, td) in def.textures.withIndex()) {
                val tex = when (td.src) {
                    "content" -> input.tex
                    "comp" -> comp.tex
                    else -> bufferTarget(td.id).tex
                }
                bindTex(i, if (tex == dst.tex) dummyTex else tex)
                GLES30.glUniform1i(prog.loc("u_${td.id}_tex"), i)
                GLES30.glUniform2f(prog.loc("u_${td.id}_size"), w.toFloat(), h.toFloat())
            }
            bindTarget(dst)
            clear(0f, 0f, 0f, 0f)
            GLES30.glUniform1i(prog.loc("acPass"), k)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        return def.passes.any { it == null }
    }

    /** draws a finished target into framebuffer [fbo] (0 = window); targets are already upright */
    fun present(t: RTarget, fbo: Int, vw: Int, vh: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, vw, vh)
        GLES30.glDisable(GLES30.GL_BLEND)
        blit(t.tex, 0f)
    }

    /** top row first (image orientation) */
    fun readPixels(t: RTarget): Bitmap {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.fbo)
        val buf = ByteBuffer.allocateDirect(t.w * t.h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, t.w, t.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val raw = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888)
        buf.rewind()
        raw.copyPixelsFromBuffer(buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val m = android.graphics.Matrix()
        m.preScale(1f, -1f)
        val flipped = Bitmap.createBitmap(raw, 0, 0, t.w, t.h, m, false)
        if (flipped !== raw) raw.recycle()
        return flipped
    }
}

// =====================================================================================
//  EFFECT THUMBNAILS (procedural, animated)
// =====================================================================================

object EffectArt {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun frac(x: Float) = x - floor(x)

    fun key(effectId: String): String =
        effectId.substringAfterLast('.').trimEnd('0', '1', '2', '3', '4', '5', '6', '7', '8', '9')

    fun draw(c: Canvas, effectId: String, w: Float, h: Float, t: Float) {
        p.reset(); p.isAntiAlias = true
        p.shader = LinearGradient(0f, 0f, w, h, 0xFF1A2658.toInt(), 0xFF0A0F2C.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        val m = min(w, h); val cx = w / 2f; val cy = h / 2f
        val tau = (2.0 * PI).toFloat()
        when (key(effectId)) {
            "blink" -> {
                val on = frac(t * 2f) < 0.5f
                val s = m * 0.42f
                p.shader = LinearGradient(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2, 0xFF60A5FA.toInt(), 0xFF8B5CF6.toInt(), Shader.TileMode.CLAMP)
                p.alpha = if (on) 255 else 30
                c.drawRoundRect(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2, s * 0.24f, s * 0.24f, p)
                p.shader = null
                if (on) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = m * 0.03f; p.strokeCap = Paint.Cap.ROUND
                    p.color = Color.argb(150, 255, 255, 255)
                    val r1 = s * 0.78f; val r2 = s * 0.95f
                    for (i in 0 until 4) {
                        val a = (PI / 4 + i * PI / 2).toFloat()
                        c.drawLine(cx + cos(a) * r1, cy + sin(a) * r1, cx + cos(a) * r2, cy + sin(a) * r2, p)
                    }
                }
            }
            "flip" -> {
                val a = tau * t
                val cs = cos(a); val sn = sin(a)
                val halfW = m * 0.27f * abs(cs) + 1f
                val hh = m * 0.30f
                val persp = 0.18f * sn
                val hl = hh * (1f + persp); val hr = hh * (1f - persp)
                val path = Path()
                path.moveTo(cx - halfW, cy - hl); path.lineTo(cx + halfW, cy - hr)
                path.lineTo(cx + halfW, cy + hr); path.lineTo(cx - halfW, cy + hl); path.close()
                val front = cs >= 0
                p.shader = LinearGradient(cx - halfW, cy - hh, cx + halfW, cy + hh,
                    if (front) 0xFF3B82F6.toInt() else 0xFFA855F7.toInt(), if (front) 0xFF22D3EE.toInt() else 0xFFEC4899.toInt(), Shader.TileMode.CLAMP)
                c.drawPath(path, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = m * 0.015f; p.color = Color.argb(110, 255, 255, 255)
                c.drawPath(path, p)
            }
            "glow" -> {
                val pulse = 0.5f + 0.5f * sin(tau * t)
                val rr = m * (0.34f + 0.07f * pulse)
                p.shader = RadialGradient(cx, cy, rr, intArrayOf(0xDD7DD3FC.toInt(), 0x667DD3FC.toInt(), 0x007DD3FC), floatArrayOf(0.1f, 0.5f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, rr, p); p.shader = null
                p.color = Color.WHITE
                c.drawCircle(cx, cy, m * 0.12f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = m * 0.025f; p.color = Color.argb(200, 255, 255, 255)
                c.drawCircle(cx, cy, m * 0.19f, p)
            }
            "oscillate" -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = m * 0.012f; p.color = Color.argb(50, 255, 255, 255)
                val d = 0.7071f
                c.drawLine(cx - d * m * 0.34f, cy + d * m * 0.34f, cx + d * m * 0.34f, cy - d * m * 0.34f, p)
                p.style = Paint.Style.FILL
                val alphas = intArrayOf(255, 110, 60, 28)
                for (k in 3 downTo 0) {
                    val off = sin(tau * (t - k * 0.035f)) * m * 0.24f
                    p.color = Color.argb(alphas[k], 96, 165, 250)
                    c.drawCircle(cx + d * off, cy - d * off, m * 0.115f, p)
                }
            }
            "tile" -> {
                val cell = m * 0.26f; val gap = m * 0.05f
                val off = sin(tau * t) * cell * 0.4f
                for (r in -1..1) for (cc in -1..1) {
                    val x = cx + cc * (cell + gap) + (if (abs(r) % 2 == 1) off else 0f)
                    val y = cy + r * (cell + gap)
                    p.shader = LinearGradient(x - cell / 2, y - cell / 2, x + cell / 2, y + cell / 2,
                        if ((r + cc) % 2 == 0) 0xFF3B82F6.toInt() else 0xFF8B5CF6.toInt(), 0xFF22D3EE.toInt(), Shader.TileMode.CLAMP)
                    c.drawRoundRect(x - cell / 2, y - cell / 2, x + cell / 2, y + cell / 2, cell * 0.22f, cell * 0.22f, p)
                }
                p.shader = null
            }
            "wavewarp" -> {
                val bands = 6
                val cols = intArrayOf(0xFF3B82F6.toInt(), 0xFF22D3EE.toInt(), 0xFF8B5CF6.toInt(), 0xFFEC4899.toInt(), 0xFFF59E0B.toInt(), 0xFF22C55E.toInt())
                val amp = m * 0.075f; val steps = 16
                val top = h * 0.2f; val bh = h * 0.6f / bands
                for (i in 0 until bands) {
                    val y0 = top + i * bh; val y1 = y0 + bh + 0.8f
                    val path = Path()
                    for (s in 0..steps) {
                        val x = w * 0.14f + s * (w * 0.72f / steps)
                        val yy = y0 + amp * sin(s * 0.62f - tau * t) * (0.25f + 0.75f * s / steps)
                        if (s == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
                    }
                    for (s in steps downTo 0) {
                        val x = w * 0.14f + s * (w * 0.72f / steps)
                        path.lineTo(x, y1 + amp * sin(s * 0.62f - tau * t) * (0.25f + 0.75f * s / steps))
                    }
                    path.close()
                    p.color = cols[i]
                    c.drawPath(path, p)
                }
            }
            else -> {
                val ic = Paint()
                drawIcon(c, Ic.FX, m * 0.5f, Color.WHITE, ic)
            }
        }
    }
}

private val ART_KEYS = setOf("blink", "flip", "glow", "oscillate", "tile", "wavewarp")

/** Renders real thumbnails of effects (default parameters on a test card) with an off-screen GL context and caches them. */
object EffectThumbs {
    private const val SIZE = 360
    /** bounded by bytes, not count: these bitmaps are about half a megabyte each */
    private val mem = object : android.util.LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var dir: File? = null
    private val queue = java.util.concurrent.LinkedBlockingDeque<String>()
    private val pending = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()
    @Volatile private var wanted: Set<String> = emptySet()
    private val pinned = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val broken = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val ui = Handler(Looper.getMainLooper())
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    private val AX = charArrayOf('x', 'y', 'z')

    fun init(ctx: Context) {
        if (dir != null) return
        val d = File(ctx.cacheDir, "fxthumb_v2")
        d.mkdirs()
        dir = d
        d.listFiles()?.forEach { if (it.name.endsWith(".bad")) broken[it.name.removeSuffix(".bad")] = true }
    }

    fun isBroken(id: String): Boolean = broken.containsKey(id)
    fun setWanted(ids: Set<String>) { wanted = ids }
    fun pin(id: String) { pinned[id] = true }

    fun peek(id: String): Bitmap? {
        mem.get(id)?.let { return it }
        val f = File(dir ?: return null, "$id.jpg")
        if (!f.exists()) return null
        val b = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        mem.put(id, b)
        return b
    }

    fun request(id: String, cb: (Bitmap?) -> Unit) {
        peek(id)?.let { cb(it); return }
        if (broken.containsKey(id)) { cb(null); return }
        synchronized(this) {
            val l = pending[id]
            if (l != null) { l.add(cb); return }
            pending[id] = arrayListOf(cb)
            queue.addFirst(id)
        }
        startWorker()
    }

    private fun startWorker() {
        if (!running.compareAndSet(false, true)) return
        Thread { loop() }.also { it.isDaemon = true; it.start() }
    }

    private fun finish(id: String, bmp: Bitmap?) {
        val cbs = synchronized(this) { pending.remove(id) } ?: return
        if (bmp != null) mem.put(id, bmp)
        ui.post { for (cb in cbs) cb(bmp) }
    }

    private fun loop() {
        var egl: EglCore? = null
        var comp: Compositor? = null
        try {
            egl = EglCore(null)
            comp = Compositor().also { it.initGl() }
            while (true) {
                val id = queue.pollFirst(6, java.util.concurrent.TimeUnit.SECONDS) ?: break
                if (!(wanted.contains(id) || pinned.containsKey(id))) { finish(id, null); continue }
                val def = EffectLib.get(id)
                var bmp: Bitmap? = null
                if (def != null && def.supported && !def.scriptOnly) {
                    try { bmp = renderOne(comp, def) } catch (e: Exception) { Log.e("FlowX", "thumb $id: ${e.message}") }
                    if (bmp == null && comp.errors.containsKey(id)) {
                        broken[id] = true
                        try { File(dir!!, "$id.bad").writeText(comp.errors[id] ?: "") } catch (_: Exception) { }
                    } else if (bmp != null) {
                        try { FileOutputStream(File(dir!!, "$id.jpg")).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) } } catch (_: Exception) { }
                    }
                }
                finish(id, bmp)
            }
        } catch (e: Throwable) {
            Log.e("FlowX", "thumb worker: ${e.message}")
            while (true) { val id = queue.pollFirst() ?: break; finish(id, null) }
        } finally {
            try { comp?.release() } catch (_: Exception) { }
            try { egl?.release() } catch (_: Exception) { }
            running.set(false)
            if (queue.isNotEmpty()) startWorker()
        }
    }

    private fun renderOne(comp: Compositor, def: EffectDef): Bitmap? {
        val vals = HashMap<String, Float>()
        val cols = HashMap<String, Int>()
        for (pd in def.params) when (pd.kind) {
            "spinner", "switch", "selector" -> vals[pd.id] = pd.def
            "point", "xyz" -> for (c in 0 until pd.comps) vals["${pd.id}.${AX[c]}"] = pd.vdef[c]
            "color" -> cols[pd.id] = pd.defColor
        }
        val sl = SceneLayer(key = "thumb", type = "sample", w = SIZE * 4 / 5, h = SIZE * 4 / 5, effects = listOf(SceneEffect(def, vals, cols, 1.2f)))
        val t = comp.render(Scene(SIZE, SIZE, 0xFF0B1030.toInt(), listOf(sl)), SIZE, SIZE)
        if (comp.errors.containsKey(def.id)) return null
        return comp.readPixels(t)
    }
}

class EffectThumbView(ctx: Context, private val effectId: String, var animated: Boolean = true, private val pin: Boolean = false) : View(ctx) {
    private var phase = 0.15f
    private var anim: ValueAnimator? = null
    private val clip = Path()
    private var bmp: Bitmap? = EffectThumbs.peek(effectId)
    private val def = EffectLib.get(effectId)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var requested = false

    private fun artKey(): String? {
        val k = EffectArt.key(effectId)
        if (k in ART_KEYS) return k
        val d = def
        if (d != null && d.scriptOnly) return if (d.category == "opacity") "blink" else "oscillate"
        return null
    }

    /** starts rendering the real thumbnail if it is not there yet */
    fun ensure() {
        if (bmp != null || requested) return
        val d = def ?: return
        if (d.scriptOnly || !d.supported) return
        requested = true
        if (pin) EffectThumbs.pin(effectId)
        EffectThumbs.request(effectId) { b -> requested = false; if (b != null) { bmp = b; stopAnim(); invalidate() } }
    }

    private fun stopAnim() { anim?.cancel(); anim = null }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        clip.reset()
        clip.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), dpf(14f), dpf(14f), Path.Direction.CW)
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pin) ensure()
        if (animated && bmp == null && artKey() != null) {
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2400; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
                addUpdateListener { phase = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() { stopAnim(); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        c.save(); c.clipPath(clip)
        val b = bmp
        val ak = artKey()
        if (b != null) c.drawBitmap(b, null, dst, paint)
        else if (ak != null) EffectArt.draw(c, ak, width.toFloat(), height.toFloat(), phase)
        else {
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), 0xFF1A2658.toInt(), 0xFF0A0F2C.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(dst, paint); paint.shader = null
            val s = min(width, height) * 0.4f
            c.save(); c.translate(Math.round((width - s) / 2f).toFloat(), Math.round((height - s) / 2f).toFloat())
            drawIcon(c, Ic.FX, Math.round(s).toFloat(), 0x66FFFFFF, Paint())
            c.restore()
        }
        c.restore()
    }
}

// =====================================================================================
//  VIEWS: preview, gizmo, timeline, bezier editor, switch
// =====================================================================================

fun fmtTime(ms: Long, fps: Int): String {
    val m = ms / 60000; val s = (ms / 1000) % 60; val f = ((ms % 1000) * fps / 1000)
    return String.format(java.util.Locale.US, "%02d:%02d:%02d", m, s, f)
}

class PreviewView(ctx: Context) : GLSurfaceView(ctx), GLSurfaceView.Renderer {
    @Volatile var scene: Scene? = null
    @Volatile var maxLong = 1280
    @Volatile var pendingThumb: ((Bitmap) -> Unit)? = null
    var onErrors: ((List<String>) -> Unit)? = null
    private var comp: Compositor? = null
    private var vw = 0
    private var vh = 0

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        comp?.release()
        comp = Compositor().also { it.initGl() }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { vw = w; vh = h }

    override fun onDrawFrame(gl: GL10?) {
        val c = comp ?: return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, vw, vh)
        GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val sc = scene ?: return
        try {
            // "Full" is one rendered pixel per screen pixel: shrinking a bigger picture made edges ragged
            val cb = pendingThumb
            val shown = if (cb != null) 1280 else if (maxLong >= 1280) max(vw, vh) else max(vw, vh) / 2
            val s = min(1f, max(2, shown).toFloat() / max(sc.w, sc.h))
            val rw = max(2, (sc.w * s).roundToInt()); val rh = max(2, (sc.h * s).roundToInt())
            val t = c.render(sc, rw, rh)
            c.present(t, 0, vw, vh)
            if (cb != null) { pendingThumb = null; cb(c.readPixels(t)) }
        } catch (e: Exception) {
            Log.e("FlowX", "render failed: ${e.message}")
        }
        val errs = c.takeNewErrors()
        if (errs.isNotEmpty()) onErrors?.invoke(errs)
    }
}

/** Centres its children in the largest rectangle that has the project's aspect ratio. */
class AspectFrame(ctx: Context) : ViewGroup(ctx) {
    var aspect = 16f / 9f
        set(v) { field = v; requestLayout() }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w, h)
        var fw = w; var fh = (w / aspect).toInt()
        if (fh > h) { fh = h; fw = (h * aspect).toInt() }
        for (i in 0 until childCount) getChildAt(i).measure(
            MeasureSpec.makeMeasureSpec(max(1, fw), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(max(1, fh), MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        for (i in 0 until childCount) {
            val ch = getChildAt(i)
            val x = (w - ch.measuredWidth) / 2; val y = (h - ch.measuredHeight) / 2
            ch.layout(x, y, x + ch.measuredWidth, y + ch.measuredHeight)
        }
    }
}

class GizmoView(ctx: Context) : View(ctx) {
    var quad: FloatArray? = null
    /** boxes of the other selected layers (multi-select) */
    var others: List<FloatArray> = emptyList()
        set(v) { field = v; invalidate() }
    /** outlines of visible null objects (editor only) */
    var nulls: List<FloatArray> = emptyList()
        set(v) { field = v; invalidate() }
    var showGrid = false
        set(v) { field = v; invalidate() }
    var onBegin: (() -> Unit)? = null
    var onMove: ((Float, Float) -> Unit)? = null
    var onScale: ((Float) -> Unit)? = null
    var onRotate: ((Float) -> Unit)? = null
    var onPick: ((Float, Float) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pop = 1f
    private var mode = 0 // 1 move 2 scale 3 rotate 4 pick
    private var lx = 0f; private var ly = 0f; private var ldist = 1f; private var lang = 0f
    private var dx0 = 0f; private var dy0 = 0f; private var moved = false
    private var began = false
    private var dash = 0f
    private var dashAnim: ValueAnimator? = null

    fun showQuad(q: FloatArray?) { quad = q; invalidate() }

    fun popIn() {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420; interpolator = OvershootInterpolator(2.6f)
            addUpdateListener { pop = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        dashAnim = ValueAnimator.ofFloat(0f, dpf(14f)).apply {
            duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { dash = it.animatedValue as Float; if (quad != null) invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { dashAnim?.cancel(); super.onDetachedFromWindow() }

    private fun rotHandle(q: FloatArray): PointF {
        val mx = (q[0] + q[2]) / 2f; val my = (q[1] + q[3]) / 2f
        val cx = (q[0] + q[4]) / 2f; val cy = (q[1] + q[5]) / 2f
        val vx = mx - cx; val vy = my - cy
        val len = max(1f, hypot(vx, vy))
        return PointF(mx + vx / len * dpf(30f), my + vy / len * dpf(30f))
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (showGrid) {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1f); p.color = Color.argb(70, 255, 255, 255)
            for (i in 1..2) { c.drawLine(w * i / 3f, 0f, w * i / 3f, h, p); c.drawLine(0f, h * i / 3f, w, h * i / 3f, p) }
            p.color = Color.argb(110, 59, 130, 246)
            c.drawLine(w / 2f, 0f, w / 2f, h, p); c.drawLine(0f, h / 2f, w, h / 2f, p)
            p.color = Color.argb(40, 255, 255, 255)
            c.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, p)
        }
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1f); p.color = Kf.ACCENT; p.alpha = 160
        p.pathEffect = DashPathEffect(floatArrayOf(dpf(5f), dpf(4f)), 0f)
        for (o in others) {
            val op = Path(); op.moveTo(o[0], o[1]); op.lineTo(o[2], o[3]); op.lineTo(o[4], o[5]); op.lineTo(o[6], o[7]); op.close()
            c.drawPath(op, p)
        }
        for (n in nulls) {
            val np = Path(); np.moveTo(n[0], n[1]); np.lineTo(n[2], n[3]); np.lineTo(n[4], n[5]); np.lineTo(n[6], n[7]); np.close()
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = 0x33FF5252
            c.drawPath(np, p)
            val ncx = (n[0] + n[4]) / 2f; val ncy = (n[1] + n[5]) / 2f; val r = dpf(6f)
            fun marks(width: Float, color: Int) {
                p.style = Paint.Style.STROKE; p.strokeWidth = width; p.color = color; p.strokeCap = Paint.Cap.ROUND
                c.drawPath(np, p)
                c.drawLine(ncx - r, ncy, ncx + r, ncy, p); c.drawLine(ncx, ncy - r, ncx, ncy + r, p)
            }
            marks(dpf(4f), 0x99000000.toInt()); marks(dpf(2f), 0xFFFF6B6B.toInt())
        }
        val q = quad ?: return
        p.reset(); p.isAntiAlias = true
        val path = Path()
        path.moveTo(q[0], q[1]); path.lineTo(q[2], q[3]); path.lineTo(q[4], q[5]); path.lineTo(q[6], q[7]); path.close()
        val rh = rotHandle(q)
        val mx = (q[0] + q[2]) / 2f; val my = (q[1] + q[3]) / 2f
        // dark edge under the bright line keeps it visible on light pictures too
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(4f); p.color = 0x80000000.toInt()
        c.drawPath(path, p); c.drawLine(mx, my, rh.x, rh.y, p)
        p.strokeWidth = dpf(2f); p.color = 0xFF4CC9FF.toInt()
        c.drawLine(mx, my, rh.x, rh.y, p)
        p.pathEffect = DashPathEffect(floatArrayOf(dpf(8f), dpf(5f)), dash)
        c.drawPath(path, p)
        p.pathEffect = null
        fun knob(x: Float, y: Float, radius: Float) {
            p.style = Paint.Style.FILL; p.color = 0x66000000; c.drawCircle(x, y + dpf(1f), radius + dpf(1.5f), p)
            p.color = Color.WHITE; c.drawCircle(x, y, radius, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2.2f); p.color = Kf.ACCENT; c.drawCircle(x, y, radius, p)
        }
        for (i in 0 until 4) knob(q[i * 2], q[i * 2 + 1], dpf(6f) * pop)
        knob(rh.x, rh.y, dpf(7f) * pop)
        val cx = (q[0] + q[4]) / 2f; val cy = (q[1] + q[5]) / 2f
        knob(cx, cy, dpf(5f) * pop)
        p.style = Paint.Style.FILL; p.color = Kf.ACCENT; c.drawCircle(cx, cy, dpf(1.8f), p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val q = quad
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lx = e.x; ly = e.y; dx0 = e.x; dy0 = e.y; moved = false; began = false; mode = 4
                if (q != null) {
                    val cx = (q[0] + q[4]) / 2f; val cy = (q[1] + q[5]) / 2f
                    val rh = rotHandle(q)
                    if (hypot(e.x - rh.x, e.y - rh.y) < dpf(26f)) { mode = 3; lang = atan2(e.y - cy, e.x - cx) }
                    else {
                        var corner = false
                        for (i in 0 until 4) if (hypot(e.x - q[i * 2], e.y - q[i * 2 + 1]) < dpf(24f)) corner = true
                        if (corner) { mode = 2; ldist = max(1f, hypot(e.x - cx, e.y - cy)) }
                        else if (Geo.inQuad(q, e.x, e.y)) mode = 1
                    }
                }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && hypot(e.x - dx0, e.y - dy0) > dpf(5f)) moved = true
                if (moved && mode != 4 && q != null) {
                    if (!began) { began = true; onBegin?.invoke() }
                    val cx = (q[0] + q[4]) / 2f; val cy = (q[1] + q[5]) / 2f
                    when (mode) {
                        1 -> onMove?.invoke(e.x - lx, e.y - ly)
                        2 -> { val d = max(1f, hypot(e.x - cx, e.y - cy)); onScale?.invoke(d / ldist); ldist = d }
                        3 -> {
                            val a = atan2(e.y - cy, e.x - cx)
                            var d = Math.toDegrees((a - lang).toDouble()).toFloat()
                            while (d > 180f) d -= 360f
                            while (d < -180f) d += 360f
                            onRotate?.invoke(d); lang = a
                        }
                    }
                }
                lx = e.x; ly = e.y
            }
            MotionEvent.ACTION_UP -> { if (!moved && mode == 4) onPick?.invoke(e.x, e.y); if (!moved && mode == 1) onPick?.invoke(e.x, e.y) }
        }
        return true
    }
}

class KfSwitch(ctx: Context, on: Boolean) : View(ctx) {
    var checked = on
        set(v) { if (field != v) { field = v; animateTo(if (v) 1f else 0f) } }
    var onToggle: ((Boolean) -> Unit)? = null
    private var f = if (on) 1f else 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        layoutParams = LinearLayout.LayoutParams(dp(50), dp(28))
        setOnClickListener { checked = !checked; onToggle?.invoke(checked) }
        pressable(0.92f)
    }

    private fun animateTo(t: Float) {
        ValueAnimator.ofFloat(f, t).apply {
            duration = 220; interpolator = OvershootInterpolator(1.8f)
            addUpdateListener { f = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.style = Paint.Style.FILL
        p.color = if (checked) Kf.ACCENT else 0xFF2A3566.toInt()
        c.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, p)
        p.color = Color.WHITE
        val r = h / 2f - dpf(3f)
        c.drawCircle(h / 2f + (w - h) * f.coerceIn(-0.2f, 1.2f), h / 2f, r, p)
    }
}

class GateLayout(ctx: Context) : LinearLayout(ctx) {
    var blocked = false
    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = blocked
}

class BezierEditorView(ctx: Context) : View(ctx) {
    var ease: FloatArray = Ease.IN_OUT.copyOf()
        set(v) { field = v; invalidate() }
    var onBegin: (() -> Unit)? = null
    var onChange: ((FloatArray) -> Unit)? = null
    /** where the timeline playhead sits inside this segment (0..1), -1 = hide */
    var playP = -1f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    /** 0 ease (editable), 1 value, 2 speed (both previews) */
    var view = 0
        set(v) { field = v; invalidate() }
    var fromValue = 0f
    var toValue = 1f
    var segmentSec = 1f
    private val yMin = -0.5f
    private val yMax = 1.5f
    private var drag = -1
    private val pad = dpf(18f)

    private fun px(x: Float) = pad + x * (width - pad * 2)
    private fun py(y: Float) = pad + (yMax - y) / (yMax - yMin) * (height - pad * 2)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.reset(); p.isAntiAlias = true
        if (view != 0) { drawPreview(c, w, h); return }
        p.style = Paint.Style.FILL; p.color = 0xFF0E1429.toInt()
        c.drawRoundRect(0f, 0f, w, h, dpf(16f), dpf(16f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1f); p.color = 0xFF263056.toInt()
        for (x in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) c.drawLine(px(x), py(yMin), px(x), py(yMax), p)
        for (y in listOf(0f, 0.5f, 1f)) c.drawLine(px(0f), py(y), px(1f), py(y), p)
        p.color = 0xFF3A4678.toInt(); p.strokeWidth = dpf(1.4f)
        c.drawLine(px(0f), py(0f), px(1f), py(1f), p)
        p.style = Paint.Style.FILL; p.color = Kf.MUTED; p.textSize = spf(11f)
        c.drawText("0", dpf(3f), py(0f) + dpf(4f), p); c.drawText("1", dpf(3f), py(1f) + dpf(4f), p)
        p.textSize = spf(11f); p.typeface = Kf.MONO
        c.drawText(String.format(java.util.Locale.US, "cubic-bezier(%.2f, %.2f, %.2f, %.2f)", ease[0], ease[1], ease[2], ease[3]), pad + dpf(6f), dpf(14f), p)
        p.typeface = Typeface.DEFAULT
        // curve
        val path = Path()
        for (i in 0..64) {
            val t = i / 64f; val u = 1f - t
            val x = 3f * u * u * t * ease[0] + 3f * u * t * t * ease[2] + t * t * t
            val y = 3f * u * u * t * ease[1] + 3f * u * t * t * ease[3] + t * t * t
            if (i == 0) path.moveTo(px(x), py(y)) else path.lineTo(px(x), py(y))
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(3f); p.color = Color.WHITE; p.strokeCap = Paint.Cap.ROUND
        c.drawPath(path, p)
        if (playP >= 0f) {
            val ex = px(playP); val ey = py(Ease.eval(ease, playP))
            p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.4f); p.color = Kf.ACCENT; p.alpha = 160
            c.drawLine(ex, py(yMin), ex, py(yMax), p)
            p.alpha = 255; p.style = Paint.Style.FILL; p.color = Color.WHITE
            c.drawCircle(ex, ey, dpf(4.5f), p)
            p.color = Kf.ACCENT; c.drawCircle(ex, ey, dpf(2.6f), p)
            p.style = Paint.Style.STROKE
        }
        // handles
        p.strokeWidth = dpf(1.6f); p.color = Kf.ACCENT
        c.drawLine(px(0f), py(0f), px(ease[0]), py(ease[1]), p)
        p.color = Kf.ORANGE
        c.drawLine(px(1f), py(1f), px(ease[2]), py(ease[3]), p)
        p.style = Paint.Style.FILL
        p.color = Kf.ACCENT; c.drawCircle(px(ease[0]), py(ease[1]), dpf(10f), p)
        p.color = Kf.ORANGE; c.drawCircle(px(ease[2]), py(ease[3]), dpf(10f), p)
    }

    private fun drawPreview(c: Canvas, w: Float, h: Float) {
        p.style = Paint.Style.FILL; p.color = 0xFF0E1429.toInt()
        c.drawRoundRect(0f, 0f, w, h, dpf(16f), dpf(16f), p)
        val n = 64
        val ys = FloatArray(n + 1) { i ->
            val x = i / n.toFloat()
            if (view == 1) fromValue + (toValue - fromValue) * Ease.eval(ease, x)
            else {
                val a = max(0f, x - 0.005f); val b = min(1f, x + 0.005f)
                (toValue - fromValue) * (Ease.eval(ease, b) - Ease.eval(ease, a)) / ((b - a) * segmentSec)
            }
        }
        var lo = ys[0]; var hi = ys[0]
        for (v in ys) { lo = min(lo, v); hi = max(hi, v) }
        val range = if (hi - lo < 1e-3f) 1f else hi - lo
        fun yOf(v: Float) = h - pad - (v - lo) / range * (h - pad * 2)
        val path = Path()
        for (i in 0..n) { val x = px(i / n.toFloat()); if (i == 0) path.moveTo(x, yOf(ys[i])) else path.lineTo(x, yOf(ys[i])) }
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(3f); p.color = Color.WHITE
        c.drawPath(path, p)
        if (playP >= 0f) { p.strokeWidth = dpf(1.4f); p.color = Kf.ACCENT; c.drawLine(px(playP), pad, px(playP), h - pad, p) }
        p.style = Paint.Style.FILL; p.color = Kf.MUTED; p.textSize = spf(11f)
        c.drawText(String.format(java.util.Locale.US, if (view == 1) "%.1f to %.1f" else "peak %.1f per second",
            if (view == 1) fromValue else max(abs(lo), abs(hi)), toValue), pad, dpf(14f), p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (view != 0) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val d0 = hypot(e.x - px(ease[0]), e.y - py(ease[1]))
                val d1 = hypot(e.x - px(ease[2]), e.y - py(ease[3]))
                drag = if (min(d0, d1) > dpf(42f)) -1 else if (d0 <= d1) 0 else 1
                if (drag >= 0) onBegin?.invoke()
            }
            MotionEvent.ACTION_MOVE -> if (drag >= 0) {
                val x = ((e.x - pad) / (width - pad * 2)).coerceIn(0f, 1f)
                val y = (yMax - (e.y - pad) / (height - pad * 2) * (yMax - yMin)).coerceIn(yMin, yMax)
                ease[drag * 2] = x; ease[drag * 2 + 1] = y
                invalidate(); onChange?.invoke(ease)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drag = -1
        }
        return true
    }
}

class MiniCurve(ctx: Context, val ease: FloatArray, val caption: String) : View(ctx) {
    var on = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { pressable(0.92f) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.reset(); p.isAntiAlias = true
        p.style = Paint.Style.FILL; p.color = if (on) 0xFF1B2D5C.toInt() else Kf.CARD2
        c.drawRoundRect(0f, 0f, w, h, dpf(12f), dpf(12f), p)
        if (on) { p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.8f); p.color = Kf.ACCENT; c.drawRoundRect(dpf(1f), dpf(1f), w - dpf(1f), h - dpf(1f), dpf(12f), dpf(12f), p) }
        val x0 = w * 0.2f; val x1 = w * 0.8f; val y1 = h * 0.2f; val y0 = h * 0.62f
        val path = Path()
        for (i in 0..24) {
            val t = i / 24f; val u = 1f - t
            val x = 3f * u * u * t * ease[0] + 3f * u * t * t * ease[2] + t * t * t
            val y = 3f * u * u * t * ease[1] + 3f * u * t * t * ease[3] + t * t * t
            val X = x0 + (x1 - x0) * x; val Y = y0 - (y0 - y1) * y
            if (i == 0) path.moveTo(X, Y) else path.lineTo(X, Y)
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2f); p.color = if (on) Kf.ACCENT else Color.WHITE; p.strokeCap = Paint.Cap.ROUND
        c.drawPath(path, p)
        p.style = Paint.Style.FILL; p.textSize = spf(9f); p.textAlign = Paint.Align.CENTER; p.color = Kf.MUTED
        c.drawText(caption, w / 2f, h - dpf(5f), p)
    }
}

/** one colour for beat marks on the ruler AND for the playhead while it sits on a mark */
private val BEAT_COLOR: Int = 0xFFFFC857.toInt()

private val GROUP_MARK = 0xFFF5C542.toInt()

class TimelineView(ctx: Context) : View(ctx) {
    var project: Project? = null
    var timeMs = 0L
        set(v) { field = v; recenterScroll() }
    var fps = 30
    var selectedId: String? = null
    var selKey = -1L
    var onSeek: ((Long) -> Unit)? = null
    var onSelect: ((String?) -> Unit)? = null
    var onEditBegin: (() -> Unit)? = null
    var onEdited: (() -> Unit)? = null
    var onKeyTap: ((Layer, Long) -> Unit)? = null
    var onToggleVis: ((Layer) -> Unit)? = null
    /** absolute path of a layer's media file, so audio layers can draw their waveform */
    var mediaPathOf: ((Layer) -> String?)? = null
    var onEyeLong: ((Layer) -> Unit)? = null
    /** true when the selected layer was picked by long-pressing its eye */
    var eyePicked = false
    var picked: Set<String> = emptySet()
    var onPickToggle: ((Layer) -> Unit)? = null
    private var groupOrig: List<Triple<Layer, Long, Long>> = emptyList()
    var onShiftKeys: ((Layer, Long) -> Unit)? = null
    var onReordered: (() -> Unit)? = null
    /** fired when the time bubble on the playhead is tapped (not dragged) */
    var onTimerTap: (() -> Unit)? = null
    /** fired when the time bubble is long-pressed */
    var onTimerLong: (() -> Unit)? = null
    private val bubbleRect = RectF()
    private var bubbleDown = false
    private var longFired = false
    private var beatCur: Long? = null
    private var beatEnter = 0L
    private var beatLastOn = 0L
    /** When true (default) the playhead stays fixed in the middle of the view and the
     *  timeline content scrolls underneath it as time changes or as the user drags. */
    var centerPlayhead = true

    /** wider when the project has groups, to make room for the expand chevron beside the eye */
    private val gutter: Float get() = dpf(if (project?.layers?.any { it.type == "group" } == true) 64f else 46f)
    var onToggleGroup: ((Layer) -> Unit)? = null
    private val rulerH = dpf(34f)
    private val rowH = dpf(28f)
    private val gap = dpf(4f)
    private var pxPerMs = 0f
    private var scrollMs = 0f
    private var rowScroll = 0f

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ip = Paint()
    private var mode = 0 // 1 scrub 2 move 3 trimL 4 trimR 5 pan 6 key 7 reorder 8 graph
    private var downX = 0f; private var downY = 0f
    private var moved = false
    private var editBegun = false
    private var dragLayer: Layer? = null
    private var origStart = 0L; private var origEnd = 0L; private var origMediaIn = 0L
    private var panScroll = 0f; private var panRow = 0f
    private var keyLocal = 0L
    private var tapLayer: Layer? = null
    private var lastScrubX = 0f

    // ---- long-press-to-reorder state
    private var reorderLayer: Layer? = null
    private var reorderTouchOffsetY = 0f
    private var lastTouchX = 0f; private var lastTouchY = 0f
    private var longPressRunnable: Runnable? = null
    private val reorderTick = object : Runnable {
        override fun run() {
            if (mode != 7) return
            val edge = dpf(42f)
            val top = rulerH + edge
            val bot = height - edge
            var dy = 0f
            if (lastTouchY < top) dy = -((top - lastTouchY) / edge).coerceIn(0f, 1f) * dpf(14f)
            else if (lastTouchY > bot) dy = ((lastTouchY - bot) / edge).coerceIn(0f, 1f) * dpf(14f)
            if (dy != 0f) {
                val pr = project
                if (pr != null) {
                    val maxRow = max(0f, rows().size * (rowH + gap) + gap - (height - rulerH) + dpf(60f))
                    rowScroll = (rowScroll + dy).coerceIn(0f, maxRow)
                    updateReorderHover()
                    invalidate()
                }
            }
            postDelayed(this, 16)
        }
    }

    private fun rowIndexAtY(y: Float): Int {
        val pr = project ?: return 0
        val idx = floor((y - rulerH - gap + rowScroll) / (rowH + gap)).toInt()
        return idx.coerceIn(0, max(0, rows().size - 1))
    }

    private fun updateReorderHover() {
        val pr = project ?: return
        val rl = reorderLayer ?: return
        val targetVisualIdx = rowIndexAtY(lastTouchY)
        var target: Layer = rows().getOrNull(targetVisualIdx) ?: return
        // climb to the layer that is a sibling of the dragged one
        var n = 0
        while (target.groupId != rl.groupId && n++ < 32) target = Links.find(pr, target.groupId) ?: return
        if (target === rl || target.groupId != rl.groupId) return
        fun block(root: Layer) = pr.layers.filter { it === root || Links.dependsOnGroup(pr, it, root.id) }
        val moving = block(rl); val other = block(target)
        if (moving.isEmpty() || other.isEmpty()) return
        val up = pr.layers.indexOf(other.last()) > pr.layers.indexOf(moving.last())
        pr.layers.removeAll(moving)
        val at = if (up) pr.layers.indexOf(other.last()) + 1 else pr.layers.indexOf(other.first())
        pr.layers.addAll(at.coerceIn(0, pr.layers.size), moving)
    }

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val fit = fitPx()
            val focusT = scrollMs + (d.focusX - gutter) / pxPerMs
            pxPerMs = (pxPerMs * d.scaleFactor).coerceIn(fit * 0.4f, 1.6f)
            if (centerPlayhead) recenterScroll()
            else scrollMs = (focusT - (d.focusX - gutter) / pxPerMs).coerceAtLeast(0f)
            invalidate()
            return true
        }
    })

    private fun fitPx(): Float {
        val dur = max(5000L, project?.durationMs ?: 5000L)
        return max(0.001f, (width - gutter - dpf(20f)) / dur)
    }

    fun refit() { pxPerMs = fitPx(); scrollMs = 0f; invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (pxPerMs == 0f) pxPerMs = fitPx() }

    private fun xOf(t: Long) = gutter + (t - scrollMs) * pxPerMs
    private fun tOf(x: Float) = scrollMs + (x - gutter) / pxPerMs
    private fun snap(ms: Float): Long = (Math.round(ms * fps / 1000.0) * 1000.0 / fps).roundToLong()

    /** which world's keyframes the timeline shows: "layer" or "fx.<uid>" */
    var scope: String = "pos"
    var showAllKeys = false
        set(v) { field = v; invalidate() }

    /** the group being worked inside: set while one of its members is the selected layer */
    private fun focusGroup(pr: Project): String? {
        if (eyePicked) return null
        val g = Links.find(pr, Links.find(pr, selectedId)?.groupId)
        return if (g != null && g.type == "group") g.id else null
    }

    /** timeline rows from top to bottom (a group sits above its members); members of a collapsed group
     *  are left out, and while a member is selected only that group's contents are listed */
    private fun rows(): List<Layer> {
        val pr = project ?: return emptyList()
        val focus = focusGroup(pr)
        return pr.layers.asReversed().filter { focus == null || Links.dependsOnGroup(pr, it, focus) }.filter { l ->
            var g = Links.find(pr, l.groupId); var n = 0; var open = true
            while (g != null && n++ < 32) { if (g.collapsed) open = false; g = Links.find(pr, g.groupId) }
            open
        }
    }
    fun keyTimes(l: Layer): List<Long> = l.tracksIn(scope).flatMap { t -> t.keys.map { it.t } }.distinct().sorted()

    private fun colorFor(l: Layer): Int = if (l.labelColor != 0) l.labelColor else when (l.type) {
        "solid" -> 0xFF3B5BA8.toInt(); "shape" -> 0xFF7C3AED.toInt(); "text" -> 0xFF0E9F8E.toInt()
        "media" -> 0xFFD97706.toInt(); "null" -> 0xFFEF4444.toInt(); "group" -> 0xFF3F4658.toInt(); "video" -> 0xFF2563EB.toInt(); "audio" -> 0xFF16A34A.toInt(); else -> 0xFFBE3A7B.toInt()
    }

    private fun layerAtRow(y: Float): Layer? {
        val pr = project ?: return null
        val idx = floor((y - rulerH - gap + rowScroll) / (rowH + gap)).toInt()
        val shown = rows()
        if (idx < 0 || idx >= shown.size) return null
        val top = rulerH + gap + idx * (rowH + gap) - rowScroll
        if (y < top || y > top + rowH) return null
        return shown[idx]
    }

    /** X of the fixed playhead: the exact horizontal center of the view. */
    private fun playheadX() = width / 2f

    /** Keeps the playhead glued to the center of the view: scrollMs is derived from timeMs.
     *  Deliberately NOT clamped, so at t=0 the timeline starts in the middle of the screen
     *  and at the end it ends there, instead of the playhead sliding to the left edge. */
    private fun recenterScroll() {
        if (!centerPlayhead || pxPerMs <= 0f || width <= 0) return
        scrollMs = timeMs - (playheadX() - gutter) / pxPerMs
    }

    /** eye toggle in its own small rounded box; layers scroll underneath it */
    private fun drawEye(c: Canvas, l: Layer, top: Float) {
        val on = eyePicked && l.id in picked
        val cx = dpf(23f); val cy = top + rowH / 2f
        val box = RectF(cx - dpf(15f), cy - dpf(13f), cx + dpf(15f), cy + dpf(13f))
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = Kf.CARD2
        c.drawRoundRect(box, dpf(6f), dpf(6f), p)
        if (on) { p.color = Kf.ACCENT; p.alpha = 55; c.drawRoundRect(box, dpf(6f), dpf(6f), p) }
        p.style = Paint.Style.STROKE; p.strokeWidth = dpf(if (on) 1.6f else 1f); p.color = if (on) Kf.ACCENT else Kf.STROKE
        c.drawRoundRect(box, dpf(6f), dpf(6f), p)
        drawIconSnapped(c, if (l.visible) Ic.EYE else Ic.EYE_OFF, cx - dpf(8f), cy - dpf(8f), dpf(16f), if (on) Kf.ACCENT else if (l.visible) Kf.TEXT else Kf.MUTED, ip)
        if (l.type == "group") {
            drawIconSnapped(c, if (l.collapsed) Ic.CHEV_DOWN else Ic.CHEV_UP, dpf(43f), cy - dpf(8f), dpf(16f), GROUP_MARK, ip)
        }
    }

    /** Waveform bars for an audio layer, aligned to the source time (trim-aware) so beat marks can be placed on peaks.
     *  Returns false while the audio is still being analysed or when the file has no sound. */
    private fun drawWave(c: Canvas, l: Layer, rect: RectF, top: Float): Boolean {
        val path = mediaPathOf?.invoke(l) ?: return false
        if (l.srcDur > PcmCache.MAX_MS) return false
        val pk = Waveform.get(path) { postInvalidate() }
        if (pk == null) { postInvalidateDelayed(300L); return false }
        if (pk.isEmpty()) return false
        val x0 = max(rect.left, gutter)
        val x1 = min(rect.right, width.toFloat())
        if (x1 <= x0) return true
        val step = dpf(2f)
        val mid = top + rowH / 2f
        val maxH = rowH / 2f - dpf(2f)
        p.style = Paint.Style.FILL; p.color = Color.argb(235, 214, 255, 226)
        var x = x0
        while (x < x1) {
            val ta = l.mediaInMs + (tOf(x) - l.start)
            val tb = l.mediaInMs + (tOf(x + step) - l.start)
            val ia = max(0, floor(ta / Waveform.BUCKET_MS).toInt())
            val ib = max(ia + 1, ceil(tb / Waveform.BUCKET_MS).toInt())
            var m = 0f
            var i = ia
            while (i < ib && i < pk.size) { if (pk[i] > m) m = pk[i]; i++ }
            val hh = max(dpf(1f), m * maxH)
            c.drawRect(x, mid - hh, x + step * 0.7f, mid + hh, p)
            x += step
        }
        return true
    }

    private fun drawRow(c: Canvas, l: Layer, top: Float, sel: Boolean, floating: Boolean) {
        val xl = xOf(l.start); val xr = xOf(l.end)
        val rect = RectF(xl, top, xr, top + rowH)
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL
        val base = colorFor(l)
        p.color = base
        p.shader = LinearGradient(0f, top, 0f, top + rowH, android.animation.ArgbEvaluator().evaluate(0.18f, base, Color.WHITE) as Int,
            base, Shader.TileMode.CLAMP)
        p.alpha = if (!l.visible) 100 else 255
        c.drawRoundRect(rect, dpf(8f), dpf(8f), p)
        p.shader = null
        c.save(); c.clipRect(rect)
        if (!(l.type == "audio" && drawWave(c, l, rect, top))) {
            // clear of the trim handle when the clip is selected
            val textX = max(rect.left, gutter) + dpf(if (sel) 18f else 9f)
            drawIconSnapped(c, typeIcon(l.type), textX, top + rowH / 2f - dpf(8f), dpf(16f), if (l.type == "group") GROUP_MARK else Color.WHITE, ip)
            p.reset(); p.isAntiAlias = true; p.color = Color.WHITE; p.textSize = spf(12f); p.typeface = Typeface.DEFAULT_BOLD
            p.setShadowLayer(dpf(2f), 0f, dpf(1f), 0x66000000)
            c.drawText(l.name, textX + dpf(22f), top + rowH / 2f + spf(4.5f), p)
            p.clearShadowLayer(); p.typeface = Typeface.DEFAULT
        }
        // members of an open group carry a coloured edge
        if (l.groupId != null) {
            p.reset(); p.style = Paint.Style.FILL; p.color = GROUP_MARK
            val ex = max(rect.left, gutter)
            c.drawRect(ex, rect.top, ex + dpf(3f), rect.bottom, p)
        }
        c.restore()
        if (floating) {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2.4f); p.color = Kf.ACCENT
            c.drawRoundRect(rect, dpf(8f), dpf(8f), p)
            return
        }
        if (!sel) {
            val on = eyePicked && l.id in picked
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(if (on) 2f else 1f); p.color = if (on) Color.WHITE else Color.argb(60, 255, 255, 255)
            c.drawRoundRect(rect, dpf(8f), dpf(8f), p)
        }
        if (sel) {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(2f); p.color = Color.WHITE
            c.drawRoundRect(rect, dpf(8f), dpf(8f), p)
            p.style = Paint.Style.FILL; p.color = Color.WHITE
            val hw = dpf(12f)
            c.drawRoundRect(RectF(xl, top, xl + hw, top + rowH), dpf(8f), dpf(8f), p)
            c.drawRoundRect(RectF(xr - hw, top, xr, top + rowH), dpf(8f), dpf(8f), p)
            p.color = 0xFF1B2D5C.toInt()
            val cyy = top + rowH / 2f; val ts = dpf(3.5f)
            val tpl = Path(); tpl.moveTo(xl + hw / 2f + ts / 2f, cyy - ts); tpl.lineTo(xl + hw / 2f - ts / 2f, cyy); tpl.lineTo(xl + hw / 2f + ts / 2f, cyy + ts); tpl.close()
            c.drawPath(tpl, p)
            val tpr = Path(); tpr.moveTo(xr - hw / 2f - ts / 2f, cyy - ts); tpr.lineTo(xr - hw / 2f + ts / 2f, cyy); tpr.lineTo(xr - hw / 2f - ts / 2f, cyy + ts); tpr.close()
            c.drawPath(tpr, p)
        }
        if (sel || showAllKeys) {
            val kts = if (showAllKeys) l.tracks.values.flatMap { t -> t.keys.map { it.t } }.distinct() else keyTimes(l)
            for (kt in kts) {
                val kx = xOf(l.start + kt)
                val on = sel && kt == selKey
                val r = dpf(if (on) 6f else 5f)
                val d = Path(); d.moveTo(kx, top + rowH / 2f - r); d.lineTo(kx + r, top + rowH / 2f); d.lineTo(kx, top + rowH / 2f + r); d.lineTo(kx - r, top + rowH / 2f); d.close()
                p.reset(); p.isAntiAlias = true
                p.style = Paint.Style.FILL; p.color = if (on) Kf.ACCENT else Color.WHITE
                c.drawPath(d, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.4f); p.color = if (on) Color.WHITE else 0xFF1B2D5C.toInt()
                c.drawPath(d, p)
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val pr = project ?: return
        recenterScroll()
        val w = width.toFloat(); val h = height.toFloat()
        rowScroll = rowScroll.coerceIn(0f, max(0f, rows().size * (rowH + gap) + gap - (h - rulerH) + dpf(60f)))
        val layers = pr.layers
        c.save(); c.clipRect(0f, rulerH, w, h)
        // before-start / after-end shade
        val startX = xOf(0L)
        val endX = xOf(pr.durationMs)
        p.reset(); p.style = Paint.Style.FILL; p.color = Color.argb(70, 0, 0, 0)
        if (startX > 0f) c.drawRect(0f, rulerH, min(startX, w), h, p)
        if (endX < w) c.drawRect(max(endX, 0f), rulerH, w, h, p)
        val shown = rows()
        for (i in shown.indices) {
            val l = shown[i]
            val top = rulerH + gap + i * (rowH + gap) - rowScroll
            if (top + rowH < rulerH || top > h) continue
            if (mode == 7 && l === reorderLayer) continue // drawn floating below instead
            val sel = l.id == selectedId
            drawRow(c, l, top, sel, false)
        }
        if (mode == 7 && reorderLayer != null) {
            val rl = reorderLayer!!
            val floatTop = (lastTouchY - reorderTouchOffsetY).coerceIn(rulerH, h - rowH)
            drawRow(c, rl, floatTop, rl.id == selectedId, true)
        }
        c.restore()
        // eye toggles live in the fixed gutter and stay visible however the tracks scroll
        c.save(); c.clipRect(0f, rulerH, gutter, h)
        p.reset()
        for (i in shown.indices) {
            val l = shown[i]
            val top = rulerH + gap + i * (rowH + gap) - rowScroll
            if (top + rowH < rulerH || top > h) continue
            if (mode == 7 && l === reorderLayer) continue
            drawEye(c, l, top)
        }
        c.restore()
        // ruler
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = 0xFF0F1630.toInt()
        c.drawRect(0f, 0f, w, rulerH, p)
        val steps = longArrayOf(100, 200, 500, 1000, 2000, 5000, 10000, 30000, 60000)
        var step = steps.last()
        for (s in steps) if (s * pxPerMs >= dpf(52f)) { step = s; break }
        val empty = layers.isEmpty()
        var t0 = (floor(scrollMs / step) * step).toLong()
        p.textSize = spf(11f); p.textAlign = Paint.Align.LEFT
        while (!empty && t0 <= pr.durationMs && xOf(t0) < w) {
            val x = xOf(t0)
            if (t0 >= 0L && x >= gutter - 1f) {
                p.color = Kf.MUTED; p.strokeWidth = dpf(1.2f); p.style = Paint.Style.STROKE
                c.drawLine(x, rulerH - dpf(12f), x, rulerH, p)
                p.style = Paint.Style.FILL
                val lbl = if (step >= 1000) (t0 / 1000).toString() else String.format(java.util.Locale.US, "%.1f", t0 / 1000f)
                c.drawText(lbl, x + dpf(3f), rulerH - dpf(16f), p)
            }
            for (k in 1 until 4) {
                val xm = x + (step * pxPerMs) * k / 4f
                if (t0 >= 0L && xm >= gutter && t0 + step * k / 4 <= pr.durationMs) { p.style = Paint.Style.STROKE; p.color = 0xFF3A4678.toInt(); c.drawLine(xm, rulerH - dpf(6f), xm, rulerH, p) }
            }
            t0 += step
        }
        // beat marks (amber flags) and the thumbnail frame (pink frame marker)
        for (bt in if (empty) emptyList<Long>() else pr.beats) {
            val bx0 = xOf(bt)
            if (bt > pr.durationMs || bx0 < gutter - 6f || bx0 > w + 6f) continue
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = BEAT_COLOR
            val fl = Path(); val fy = rulerH - dpf(15f)
            fl.moveTo(bx0, rulerH); fl.lineTo(bx0, fy); fl.lineTo(bx0 + dpf(9f), fy + dpf(4f)); fl.lineTo(bx0, fy + dpf(8f)); fl.close()
            c.drawPath(fl, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.4f)
            c.drawLine(bx0, fy, bx0, rulerH, p)
            p.color = Color.argb(46, Color.red(BEAT_COLOR), Color.green(BEAT_COLOR), Color.blue(BEAT_COLOR)); p.strokeWidth = dpf(1f)
            c.drawLine(bx0, rulerH, bx0, h, p)
        }
        if (!empty && pr.thumbMs >= 0L) {
            val tx = xOf(pr.thumbMs)
            if (tx >= gutter - 8f && tx <= w + 8f) {
                p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = dpf(1.6f); p.color = 0xFFFF6FA5.toInt()
                val r = RectF(tx - dpf(6f), rulerH - dpf(14f), tx + dpf(6f), rulerH - dpf(4f))
                c.drawRoundRect(r, dpf(2f), dpf(2f), p)
                p.style = Paint.Style.FILL
                c.drawCircle(tx, rulerH - dpf(9f), dpf(1.8f), p)
            }
        }
        // playhead
        val px = if (centerPlayhead) playheadX() else xOf(timeMs)
        run {
            // reaction to beat marks: playhead + bubble fade to the mark's colour, pop and send out a ring
            val now = android.os.SystemClock.uptimeMillis()
            val win = max(1000L / max(1, fps), 40L)
            val hit = pr.beats.firstOrNull { abs(it - timeMs) <= win }
            if (hit != null) {
                if (beatCur != hit) {
                    beatCur = hit; beatEnter = now
                    if (mode == 1 || mode == 5) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                beatLastOn = now
            } else beatCur = null
            val amt = if (hit != null) 1f else (1f - (now - beatLastOn) / 380f).coerceIn(0f, 1f)
            val pk = (now - beatEnter) / 520f
            val pulsing = beatEnter > 0L && pk in 0f..1f
            val col = android.animation.ArgbEvaluator().evaluate(amt, Kf.ACCENT, BEAT_COLOR) as Int

            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE
            if (amt > 0f) { p.strokeWidth = dpf(7f); p.color = col; p.alpha = (70 * amt).toInt(); c.drawLine(px, rulerH - dpf(2f), px, h, p) }
            p.strokeWidth = dpf(2f); p.color = col
            c.drawLine(px, rulerH - dpf(2f), px, h, p)
            if (pulsing) {
                p.strokeWidth = dpf(2.4f) * (1f - pk) + dpf(0.8f); p.color = BEAT_COLOR; p.alpha = (210 * (1f - pk)).toInt()
                c.drawCircle(px, dpf(15f), dpf(14f) + dpf(30f) * pk, p)
            }
            val txt = fmtTime(timeMs, fps)
            p.style = Paint.Style.FILL; p.textSize = spf(12f); p.typeface = Typeface.DEFAULT_BOLD
            val bw = p.measureText(txt) + dpf(20f)
            val bx = (px - bw / 2f).coerceIn(2f, w - bw - 2f)
            bubbleRect.set(bx, dpf(2f), bx + bw, dpf(28f))
            val pop = if (pulsing) 1f + 0.14f * kotlin.math.sin(Math.PI * pk).toFloat() else 1f
            c.save(); c.scale(pop, pop, bx + bw / 2f, dpf(15f))
            p.color = col
            c.drawRoundRect(bx, dpf(2f), bx + bw, dpf(28f), dpf(13f), dpf(13f), p)
            p.color = Kf.ON_ACCENT
            c.drawText(txt, bx + dpf(10f), dpf(20f), p)
            c.restore()
            if ((hit == null && amt > 0f) || pulsing) postInvalidateOnAnimation()
        }
    }

    private fun seekTo(x: Float) {
        val pr = project ?: return
        if (pr.layers.isEmpty()) return
        onSeek?.invoke(snap(tOf(x)).coerceIn(0L, pr.durationMs))
        timeMs = snap(tOf(x)).coerceIn(0L, pr.durationMs)
    }

    /** Scrubs by a pixel delta instead of jumping to an absolute tapped position — this is
     *  what makes dragging feel like "the timeline moves, the playhead stays put". */
    private fun scrubBy(dxPx: Float) {
        val pr = project ?: return
        if (pr.layers.isEmpty()) return
        val nt = snap(timeMs - dxPx / pxPerMs).coerceIn(0L, pr.durationMs)
        timeMs = nt
        onSeek?.invoke(nt)
        invalidate()
    }

    private fun cancelPendingLongPress() { longPressRunnable?.let { removeCallbacks(it) }; longPressRunnable = null }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pr = project ?: return false
        scale.onTouchEvent(e)
        if (scale.isInProgress) { mode = 0; cancelPendingLongPress(); removeCallbacks(reorderTick); return true }
        lastTouchX = e.x; lastTouchY = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; moved = false; editBegun = false; mode = 0; tapLayer = null
                panScroll = scrollMs; panRow = rowScroll; lastScrubX = e.x
                cancelPendingLongPress()
                if (e.y < rulerH) {
                    mode = 1
                    bubbleDown = RectF(bubbleRect).apply { inset(-dpf(8f), -dpf(6f)) }.contains(e.x, e.y)
                    longFired = false
                    if (bubbleDown) {
                        val r = Runnable {
                            if (!moved && bubbleDown) {
                                longFired = true
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                onTimerLong?.invoke(); invalidate()
                            }
                        }
                        longPressRunnable = r
                        postDelayed(r, 420)
                    }
                }
                else {
                    val l = layerAtRow(e.y)
                    if (l == null) mode = 5
                    else if (e.x < gutter && l.type == "group" && e.x > dpf(40f)) { mode = 12; tapLayer = l }
                    else if (e.x < gutter) {
                        mode = 9; tapLayer = l
                        val r = Runnable {
                            if (!moved && mode == 9) {
                                mode = 0
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                onEyeLong?.invoke(l)
                            }
                        }
                        longPressRunnable = r
                        postDelayed(r, 320)
                    }
                    else if (eyePicked) {
                        // multi-select: tap toggles, dragging a picked clip moves all picked clips
                        dragLayer = l; origStart = l.start; origEnd = l.end; origMediaIn = l.mediaInMs; tapLayer = l
                        val main = l.id == selectedId
                        val xl = xOf(l.start); val xr = xOf(l.end)
                        mode = if (main && abs(e.x - xl) < dpf(18f)) 3 else if (main && abs(e.x - xr) < dpf(18f)) 4
                        else if (l.id in picked && e.x in xl..xr) 10 else 11
                    }
                    else {
                        dragLayer = l; origStart = l.start; origEnd = l.end; origMediaIn = l.mediaInMs; tapLayer = l
                        val sel = l.id == selectedId
                        val xl = xOf(l.start); val xr = xOf(l.end)
                        val rowTop = run {
                            val idx = rows().indexOf(l)
                            rulerH + gap + idx * (rowH + gap) - rowScroll
                        }
                        if (sel) {
                            var kHit: Pair<Long, Float>? = null
                            for (kt in keyTimes(l)) {
                                val d = abs(e.x - xOf(l.start + kt))
                                val cur = kHit
                                if (d < dpf(14f) && (cur == null || d < cur.second)) kHit = Pair(kt, d)
                            }
                            if (kHit != null) { mode = 6; keyLocal = kHit.first }
                        }
                        if (mode == 0) {
                            mode = if (sel && abs(e.x - xl) < dpf(18f)) 3 else if (sel && abs(e.x - xr) < dpf(18f)) 4
                            else if (e.x in xl..xr) 2 else 5
                        }
                        if (!sel && mode != 5) { onSelect?.invoke(l.id) }
                        // Long-press on a clip (modes 2/5 over a row) arms drag-to-reorder.
                        if (mode == 2 || mode == 5) {
                            val armLayer = l
                            val r = Runnable {
                                if (!moved && dragLayer === armLayer) {
                                    mode = 7; reorderLayer = armLayer
                                    reorderTouchOffsetY = downY - rowTop
                                    onEditBegin?.invoke()
                                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    invalidate()
                                    post(reorderTick)
                                }
                            }
                            longPressRunnable = r
                            postDelayed(r, 320)
                        }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX; val dy = e.y - downY
                if (!moved && (abs(dx) > dpf(5f) || abs(dy) > dpf(5f))) { moved = true; if (mode != 7) cancelPendingLongPress() }
                val l = dragLayer
                when (mode) {
                    1 -> { scrubBy(e.x - lastScrubX); lastScrubX = e.x }
                    2 -> if (moved && l != null) {
                        if (!editBegun) {
                            editBegun = true; onEditBegin?.invoke()
                            groupOrig = if (l.type != "group") emptyList() else pr.layers
                                .filter { it !== l && Links.dependsOnGroup(pr, it, l.id) }.map { Triple(it, it.start, it.end) }
                        }
                        var ns = max(0L, snap(origStart + dx / pxPerMs))
                        if (l.type == "group") {
                            ns = max(ns, origStart - (groupOrig.minOfOrNull { it.second } ?: origStart))
                            for ((g, a, b) in groupOrig) { g.start = a + ns - origStart; g.end = b + ns - origStart }
                        }
                        l.end = ns + (origEnd - origStart); l.start = ns
                        onEdited?.invoke(); invalidate()
                    }
                    3 -> if (moved && l != null) {
                        if (!editBegun) { editBegun = true; onEditBegin?.invoke() }
                        // a video/audio clip can't reveal more of its own start than it has: capped so
                        // mediaInMs (origMediaIn plus however far the start has moved so far) never goes below 0
                        val floor = if ((l.type == "video" || l.type == "audio") && origMediaIn > 0L) max(0L, origStart - origMediaIn) else 0L
                        val ns = snap(origStart + dx / pxPerMs).coerceIn(floor, origEnd - 100L)
                        val dl = ns - l.start
                        // the left edge is the trim-in point for a video/audio clip: advance mediaInMs by the
                        // same amount so the frame at the new start still matches what was showing there before
                        if (dl != 0L) { onShiftKeys?.invoke(l, -dl); l.mediaInMs += dl; l.start = ns }
                        onEdited?.invoke(); invalidate()
                    }
                    4 -> if (moved && l != null) {
                        if (!editBegun) { editBegun = true; onEditBegin?.invoke() }
                        l.end = max(origStart + 100L, snap(origEnd + dx / pxPerMs))
                        onEdited?.invoke(); invalidate()
                    }
                    5 -> if (moved) {
                        scrubBy(e.x - lastScrubX); lastScrubX = e.x
                        val maxRow = max(0f, rows().size * (rowH + gap) + gap - (height - rulerH) + dpf(60f))
                        rowScroll = (panRow - dy).coerceIn(0f, maxRow)
                        invalidate()
                    }
                    7 -> { updateReorderHover(); invalidate() }
                    10 -> if (moved) {
                        if (!editBegun) {
                            editBegun = true; onEditBegin?.invoke()
                            groupOrig = pr.layers.filter { l -> l.id in picked || picked.any { Links.dependsOnGroup(pr, l, it) } }.map { Triple(it, it.start, it.end) }
                        }
                        val d = max(snap(dx / pxPerMs), -(groupOrig.minOfOrNull { it.second } ?: 0L))
                        for ((g, a, b) in groupOrig) { g.start = a + d; g.end = b + d }
                        onEdited?.invoke(); invalidate()
                    }
                    11 -> if (moved) {
                        scrubBy(e.x - lastScrubX); lastScrubX = e.x
                        val maxRow = max(0f, rows().size * (rowH + gap) + gap - (height - rulerH) + dpf(60f))
                        rowScroll = (panRow - dy).coerceIn(0f, maxRow)
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelPendingLongPress()
                if (!moved) {
                    val l = tapLayer
                    when (mode) {
                        12 -> if (l != null) onToggleGroup?.invoke(l)
                        9 -> if (l != null) { if (eyePicked) onPickToggle?.invoke(l) else onToggleVis?.invoke(l) }
                        3, 4, 10, 11 -> if (l != null && eyePicked) onPickToggle?.invoke(l)
                        6 -> if (l != null) onKeyTap?.invoke(l, keyLocal)
                        5 -> if (e.y >= rulerH) onSelect?.invoke(null)
                        1 -> if (bubbleDown) { if (!longFired) onTimerTap?.invoke() } else seekTo(e.x)
                    }
                }
                if (mode == 7) { removeCallbacks(reorderTick); reorderLayer = null; onReordered?.invoke() }
                mode = 0; bubbleDown = false; longFired = false
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPendingLongPress(); bubbleDown = false
                if (mode == 7) { removeCallbacks(reorderTick); reorderLayer = null; onReordered?.invoke() }
                mode = 0
            }
        }
        return true
    }
}

// =====================================================================================
//  EDITOR ACTIVITY
// =====================================================================================

/** no container at all — a bare icon straight on the dark panel, per the reference screenshot:
 *  no fill, no border, no corner radius. [radius] is kept only so existing call sites compile. */
private fun chip(v: View, radius: Float = 0f) { v.background = null }

/** icon drawn on whole device pixels (origin and size rounded), so straight edges stay sharp even when the
 *  caller's position is fractional, e.g. layer rows that are laid out from float row heights. */
private fun drawIconSnapped(c: Canvas, kind: Int, x: Float, y: Float, sizePx: Float, color: Int, p: Paint) {
    c.save()
    c.translate(Math.round(x).toFloat(), Math.round(y).toFloat())
    drawIcon(c, kind, Math.round(sizePx).toFloat(), color, p)
    c.restore()
}

/** bare icon with its name underneath, used by the add bar and the layer toolbar. No background,
 *  no border, no per-type colour wash — every icon is plain white/muted like the reference, same
 *  as the top toolbar. [color] is accepted but intentionally unused: this row carries no colour. */
private fun Activity.toolCell(name: String, icon: Int, @Suppress("UNUSED_PARAMETER") color: Int, size: Float = 11f): LinearLayout {
    val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; pressable(0.9f) }
    val tile = IconView(this, icon, Kf.TEXT).apply { setPadding(dp(5), dp(5), dp(5), dp(5)) }
    cell.addView(tile, lp(dp(46), dp(40)))
    cell.addView(label(this, name, size, Kf.MUTED, true).apply { gravity = Gravity.CENTER; setSingleLine(true) }, matchWrap().apply { topMargin = dp(4) })
    return cell
}

class EditorActivity : Activity() {
    companion object {
        const val EXTRA_ID = "id"
        const val REQ_MEDIA = 51
        const val REQ_ADD = 61
        const val TAB_ATTR = 0
        const val TAB_FX = 1
        const val TAB_LAYER = 2
        const val TAB_EASE = 3
        const val TAB_BLEND = 4
    }

    internal lateinit var project: Project
    internal lateinit var glView: PreviewView
    internal lateinit var frame: AspectFrame
    internal lateinit var gizmo: GizmoView
    internal lateinit var timeline: TimelineView
    internal lateinit var panelHost: FrameLayout
    internal lateinit var tlWrap: FrameLayout
    internal var rootView: View? = null
    internal var layoutAnim: ValueAnimator? = null
    internal lateinit var titleTv: TextView
    internal lateinit var subTv: TextView
    internal lateinit var moreBtn: IconView
    internal lateinit var linkBtn: IconView
    internal lateinit var layersBtn: IconView
    /** property the rail keyframe button acts on */
    internal var activeKey = "x"
    internal val builtRows = LinkedHashMap<String, Float>()
    internal var graphView = 0
    internal lateinit var cutBar: LinearLayout
    internal lateinit var gearBtn: IconView
    internal lateinit var playBtn: IconView
    internal lateinit var undoBtn: IconView
    internal lateinit var redoBtn: IconView
    internal lateinit var qualityBtn: TextView
    internal lateinit var gridBtn: IconView

    internal val ui = Handler(Looper.getMainLooper())
    internal var timeMs = 0L
    internal var selected: String? = null
    internal var selKey = -1L
    internal var tab = -1
    internal var playing = false
    internal var playBaseNs = 0L
    internal var playBaseMs = 0L
    internal val previewAudio = PreviewAudio()
    internal var audioChecked = 0L
    internal val mediaDirPath: String by lazy { ProjectStore.mediaFile(this, project.id, "x").parentFile!!.absolutePath }
    internal val undo = ArrayList<String>()
    internal val redo = ArrayList<String>()
    internal val bindings = ArrayList<() -> Unit>()
    internal val expandedFx = HashSet<String>()
    internal var popId: String? = null
    internal var popVal = 1f
    internal var saveRunnable: Runnable? = null
    internal var leaving = false
    internal var panelKey = "?"
    internal var contentHost: LinearLayout? = null
    internal var contentScroll: ScrollView? = null
    internal var easeEditor: BezierEditorView? = null
    internal val palette = intArrayOf(0xFF3B82F6.toInt(), 0xFFEC4899.toInt(), 0xFF22C55E.toInt(), 0xFFF59E0B.toInt(),
        0xFF8B5CF6.toInt(), 0xFF06B6D4.toInt(), 0xFFEF4444.toInt(), 0xFFFFFFFF.toInt())

    // ---------------------------------------------------------------- helpers

    internal fun sel(): Layer? { val id = selected ?: return null; return project.layers.firstOrNull { it.id == id } }
    internal fun tol(): Long = max(1L, 500L / project.fps)
    internal fun lt(l: Layer): Long = (timeMs - l.start).coerceIn(0L, max(0L, l.end - l.start))
    internal fun typeName(t: String) = when (t) { "solid" -> "Solid Color"; "shape" -> "Shape"; "text" -> "Text"; "media" -> "Media"; "video" -> "Video"; "audio" -> "Audio"; "null" -> "Null Object"; "group" -> "Group"; else -> "Adjustment" }
    internal fun scene(t: Long): Scene = SceneBuilder.build(project, t, popId, popVal) { ProjectStore.mediaFile(this, project.id, it).absolutePath }
    internal fun snapFrame(ms: Long): Long = (Math.round(ms * project.fps / 1000.0) * 1000.0 / project.fps).roundToLong()

    internal fun snapshot(): String = project.toJson().toString()

    internal fun pushUndo() {
        undo.add(snapshot()); if (undo.size > 60) undo.removeAt(0)
        redo.clear(); updateUndoUi()
    }

    internal fun updateUndoUi() {
        undoBtn.alpha = if (undo.isEmpty()) 0.35f else 1f
        redoBtn.alpha = if (redo.isEmpty()) 0.35f else 1f
    }

    internal fun doUndo() { if (undo.isEmpty()) return; redo.add(snapshot()); restore(undo.removeAt(undo.size - 1)) }
    internal fun doRedo() { if (redo.isEmpty()) return; undo.add(snapshot()); restore(redo.removeAt(redo.size - 1)) }

    internal fun restore(json: String) {
        project = projectFromJson(org.json.JSONObject(json))
        timeline.project = project
        frame.aspect = project.width().toFloat() / project.height()
        timeline.fps = project.fps
        multi.retainAll(project.layers.map { it.id }.toSet())
        if (selected != null && sel() == null) selected = multi.lastOrNull()
        if (selected == null) { eyePick = false; multi.clear() }
        timeline.eyePicked = eyePick; timeline.picked = multi
        selKey = -1L; if (tab == TAB_EASE) tab = TAB_ATTR
        timeline.selectedId = selected; timeline.selKey = -1L
        panelKey = "?"
        refreshTop(); refreshPanel(); refreshFrame(true); updateUndoUi(); scheduleSave()
    }

    internal fun scheduleSave() {
        saveRunnable?.let { ui.removeCallbacks(it) }
        val r = Runnable { saveNow() }
        saveRunnable = r
        ui.postDelayed(r, 600)
    }

    internal fun saveNow() { try { ProjectStore.save(this, project) } catch (e: Exception) { Log.e("FlowX", "save: ${e.message}") } }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = intent.getStringExtra(EXTRA_ID)?.let { ProjectStore.load(this, it) }
        if (p == null) { finish(); return }
        project = p
        EffectLib.init(applicationContext)
        ShapeLib.init(applicationContext)
        EffectThumbs.init(applicationContext)
        window.statusBarColor = Kf.BG2
        window.navigationBarColor = Kf.BG
        setContentView(buildUi())
        noAutoKeyboard(this)
        glView.onErrors = { list -> ui.post { for (m in list) toast(this, "Effect error — $m") } }
        refreshTop(); refreshPanel(); refreshFrame(true); updateUndoUi()
        glView.post { refreshFrame(true) }
        frame.alpha = 0f
        frame.animate().alpha(1f).setDuration(450).start()
    }

    override fun onResume() { super.onResume(); if (::glView.isInitialized) glView.onResume() }

    override fun onPause() {
        if (!::glView.isInitialized) { super.onPause(); return }
        if (playing) togglePlay()
        saveNow()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        previewAudio.release()
        PcmCache.clear()
        Waveform.clear()
        VideoDecoder.closeAllNoGl()
        VideoFrameCache.releaseAll()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (DialogStack.closeTop(this)) return
        if (closeFxPage()) return
        if (tab >= 0 && selected != null) { tab = -1; selKey = -1L; timeline.selKey = -1L; refreshPanel() }
        else if (selected != null) select(null)
        else leave()
    }

    internal fun leave() {
        if (leaving) return
        leaving = true
        if (playing) togglePlay()
        saveNow()
        val done = Runnable {
            if (!isFinishing) {
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        }
        if (project.thumbMs >= 0L) glView.scene = scene(project.thumbMs.coerceIn(0L, project.durationMs))
        glView.pendingThumb = { bmp ->
            try {
                val tw = min(bmp.width, 720); val th = max(1, (tw * bmp.height.toFloat() / bmp.width).roundToInt())
                val s = Bitmap.createScaledBitmap(bmp, tw, th, true)
                java.io.FileOutputStream(ProjectStore.thumbFile(this, project.id)).use { s.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            } catch (e: Exception) { Log.e("FlowX", "thumb: ${e.message}") }
            runOnUiThread(done)
        }
        glView.requestRender()
        ui.postDelayed(done, 1500)
    }

    // ---------------------------------------------------------------- UI construction

    internal fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Kf.BG) }
        rootView = root

        val top = FrameLayout(this).apply { setBackgroundColor(Kf.BG2) }
        val back = iconBtn(this, Ic.BACK, 44, 11)
        back.setOnClickListener { onBackPressed() }
        chip(back)
        top.addView(back, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(8) })
        val tb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleTv = label(this, project.name, 18f, Color.WHITE, true).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END }
        subTv = label(this, "", 12f, Kf.MUTED).apply { typeface = Kf.MONO }
        tb.addView(titleTv); tb.addView(subTv, matchWrap().apply { topMargin = dp(3) })
        top.addView(tb, FrameLayout.LayoutParams(dp(170), -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(56) })
        val right = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        moreBtn = iconBtn(this, Ic.DOTS, 42, 10); moreBtn.setOnClickListener { showLayerMenu(it) }
        gearBtn = iconBtn(this, Ic.GEAR, 42, 10); gearBtn.setOnClickListener { showSettings() }
        val export = kfButton(this, "Export").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(16), dp(8), dp(16), dp(12))
            setOnClickListener { saveNow(); startActivity(Intent(this@EditorActivity, ExportActivity::class.java).putExtra(EXTRA_ID, project.id)) }
        }
        linkBtn = iconBtn(this, Ic.LINK, 42, 10); linkBtn.setOnClickListener { showLinkMenu(it) }
        for (v in listOf(linkBtn, moreBtn, gearBtn)) chip(v)
        right.addView(linkBtn, lp(dp(38), dp(38))); right.addView(moreBtn, lp(dp(38), dp(38)).apply { leftMargin = dp(6) })
        right.addView(gearBtn, lp(dp(38), dp(38)).apply { leftMargin = dp(6) })
        right.addView(export, lp(-2, -2).apply { leftMargin = dp(4); rightMargin = dp(10) })
        top.addView(right, FrameLayout.LayoutParams(-2, -1, Gravity.END))
        root.addView(top, lp(-1, dp(60)))

        frame = AspectFrame(this).apply { setBackgroundColor(0xFF05070D.toInt()); aspect = project.width().toFloat() / project.height() }
        glView = PreviewView(this)
        gizmo = GizmoView(this)
        frame.addView(glView); frame.addView(gizmo)
        root.addView(frame, lp(-1, 0, 1f))
        wireGizmo()

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0); setBackgroundColor(Kf.BG) }
        gridBtn = iconBtn(this, Ic.GRID, 38, 6, Kf.MUTED)
        gridBtn.setOnClickListener { gizmo.showGrid = !gizmo.showGrid; gridBtn.set(Ic.GRID, if (gizmo.showGrid) Kf.ACCENT else Kf.MUTED) }
        qualityBtn = label(this, "Full", 13f, Kf.TEXT, true).apply {
            gravity = Gravity.CENTER; background = rounded(0, 10f, Kf.STROKE); setPadding(dp(6), dp(6), dp(6), dp(6)); pressable()
            setOnClickListener {
                val full = glView.maxLong >= 1280
                glView.maxLong = if (full) 640 else 1280
                text = if (full) "Half" else "Full"
                refreshFrame(false)
            }
        }
        val bookmarkBtn = iconBtn(this, Ic.BOOKMARK, 38, 6); bookmarkBtn.setOnClickListener { toggleBeat() }
        val prev = iconBtn(this, Ic.SKIP_PREV, 38, 6); prev.setOnClickListener { jumpKey(-1) }
        // no circle, no container — a plain icon like the rest of the bar, just drawn bigger
        // so the primary transport control still reads as the most important one in the row
        playBtn = iconBtn(this, Ic.PLAY, 46, 9, Kf.TEXT).apply {
            background = null
            setOnClickListener { togglePlay() }
        }
        val next = iconBtn(this, Ic.SKIP_NEXT, 38, 6); next.setOnClickListener { jumpKey(1) }
        layersBtn = iconBtn(this, Ic.LAYERS, 38, 6); layersBtn.setOnClickListener { showLayersMenu(it) }
        undoBtn = iconBtn(this, Ic.UNDO, 38, 6); undoBtn.setOnClickListener { doUndo() }
        redoBtn = iconBtn(this, Ic.REDO, 38, 6); redoBtn.setOnClickListener { doRedo() }
        for (v in listOf<View>(gridBtn, bookmarkBtn, prev, next, layersBtn, undoBtn, redoBtn)) chip(v)
        // nine equal cells keep every control evenly spaced and centred on one line
        for (v in listOf<View>(gridBtn, qualityBtn, bookmarkBtn, prev, playBtn, next, layersBtn, undoBtn, redoBtn)) {
            val size = if (v === playBtn) dp(54) else dp(36)
            val cell = FrameLayout(this)
            cell.addView(v, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            bar.addView(cell, lp(0, -1, 1f))
        }
        root.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(-1, dp(1)))
        root.addView(bar, lp(-1, dp(54)))
        root.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(-1, dp(1)))

        timeline = TimelineView(this).apply { project = this@EditorActivity.project; fps = this@EditorActivity.project.fps }
        tlWrap = FrameLayout(this)
        tlWrap.addView(timeline, FrameLayout.LayoutParams(-1, -1))
        cutBar = buildCutBar()
        cutBar.visibility = View.GONE
        tlWrap.addView(cutBar, FrameLayout.LayoutParams(-1, dp(40), Gravity.BOTTOM).apply { setMargins(dp(28), 0, dp(28), dp(8)) })
        root.addView(tlWrap, lp(-1, dp(222)))
        wireTimeline()

        panelHost = FrameLayout(this).apply { setBackgroundColor(Kf.BG) }
        root.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(-1, dp(1)))
        root.addView(panelHost, lp(-1, dp(72)))
        return root
    }

    internal fun wireTimeline() {
        timeline.mediaPathOf = { l -> l.media?.let { mediaDirPath + "/" + it } }
        timeline.onSeek = { seek(it) }
        timeline.onSelect = { select(it) }
        timeline.onEditBegin = { pushUndo() }
        timeline.onShiftKeys = { l, d -> shiftKeys(l, d) }
        timeline.onEdited = { renderNow() }
        timeline.onTimerTap = { toggleBeat() }
        timeline.onTimerLong = { toggleThumb() }
        timeline.onKeyTap = { l, t -> selKey = t; seek(l.start + t) }
        timeline.onToggleVis = { l -> pushUndo(); l.visible = !l.visible; renderNow() }
        timeline.onEyeLong = { togglePick(it) }
        timeline.onToggleGroup = { toggleGroup(it) }
        timeline.onPickToggle = { togglePick(it) }
        timeline.onReordered = { scheduleSave(); timeline.invalidate() }
    }

    internal fun wireGizmo() {
        gizmo.onBegin = { pushUndo() }
        gizmo.onMove = { dx, dy ->
            val targets = if (eyePick) picks() else listOfNotNull(sel())
            if (targets.isNotEmpty()) {
                val gs = gizmo.width.toFloat() / project.width()
                for (l in targets) {
                    // a linked layer whose parent is also being dragged already follows it
                    if (targets.any { it !== l && Links.dependsOn(project, l, it.id) }) continue
                    val (ldx, ldy) = toLocalDelta(l, dx / gs, dy / gs)
                    setTrack(l, "x", 0f, l.valueAt("x", 0f, lt(l)) + ldx)
                    setTrack(l, "y", 0f, l.valueAt("y", 0f, lt(l)) + ldy)
                }
                renderNow()
            }
        }
        gizmo.onScale = { f ->
            val l = sel()
            if (l != null) {
                setTrack(l, "scale", 100f, clampScale(l.valueAt("scale", 100f, lt(l)) * f))
                if (l.tracks.containsKey("scaleY")) setTrack(l, "scaleY", 100f, clampScale(l.valueAt("scaleY", 100f, lt(l)) * f))
                renderNow()
            }
        }
        gizmo.onRotate = { d ->
            val l = sel()
            if (l != null) { setTrack(l, "rot", 0f, l.valueAt("rot", 0f, lt(l)) + d); renderNow() }
        }
        gizmo.onPick = { x, y -> pickAt(x, y) }
    }

    // ---------------------------------------------------------------- frame / playback

    internal fun refreshTop() {
        val l = sel()
        val many = eyePick && multi.size > 1
        titleTv.text = if (many) "${multi.size} layers selected" else l?.name ?: project.name
        moreBtn.visibility = if (l != null && !many) View.VISIBLE else View.GONE
        gearBtn.visibility = if (l == null) View.VISIBLE else View.GONE
        linkBtn.visibility = if (l != null && !many && l.type != "audio") View.VISIBLE else View.GONE
        if (l != null) linkBtn.set(Ic.LINK, if (l.parentId != null) Kf.ACCENT else Kf.TEXT)
        subTv.text = fmtTime(timeMs, project.fps) + " / " + fmtTime(if (project.layers.isEmpty()) 0L else project.durationMs, project.fps)
        updateCutBar()
    }

    internal fun refreshFrame(updateBindings: Boolean) {
        // last layer removed (delete / undo): go back to the start and stop playing
        if (project.layers.isEmpty()) { timeMs = 0L; if (playing) togglePlay() }
        else if (timeMs > project.durationMs) timeMs = project.durationMs
        syncAudioSpecs()
        val sc = scene(timeMs)
        glView.scene = sc
        glView.requestRender()
        timeline.timeMs = timeMs
        timeline.invalidate()
        subTv.text = fmtTime(timeMs, project.fps) + " / " + fmtTime(if (project.layers.isEmpty()) 0L else project.durationMs, project.fps)
        updateGizmo(sc)
        if (updateBindings) for (b in bindings) b()
        syncEaseSegment()
    }

    internal fun renderNow() { refreshFrame(true); scheduleSave() }

    internal fun updateGizmo(sc: Scene) {
        val l = sel()
        val scale = gizmo.width.toFloat() / project.width()
        gizmo.others = if (!eyePick || gizmo.width == 0) emptyList() else sc.layers.filter { it.key in multi && it.key != selected }
            .map { Geo.corners(Geo.layerPx(it, project.width().toFloat(), project.height().toFloat(), 1f), scale) }
        gizmo.nulls = if (gizmo.width == 0) emptyList() else sc.guides.filter { it.type == "null" }
            .map { Geo.corners(Geo.layerPx(it, project.width().toFloat(), project.height().toFloat(), 1f), scale) }
        val sl = if (l == null) null else (sc.layers + sc.guides).firstOrNull { it.key == l.id }
        if (sl != null && sl.type == "group" && gizmo.width > 0) { gizmo.showQuad(groupQuad(sc, sl, gizmo.width.toFloat() / project.width())); return }
        if (sl == null || gizmo.width == 0) { gizmo.showQuad(null); return }
        val gs = gizmo.width.toFloat() / project.width()
        gizmo.showQuad(Geo.corners(Geo.layerPx(sl, project.width().toFloat(), project.height().toFloat(), 1f), gs))
    }

    /** box around what the group actually contains, turned with the group (not the whole canvas) */
    internal fun groupQuad(sc: Scene, g: SceneLayer, scale: Float): FloatArray? {
        val pw = project.width().toFloat(); val ph = project.height().toFloat()
        var base = Aff.translate(pw / 2.0, ph / 2.0)
        g.world?.let { base *= it }
        base = base * Aff.translate(g.x.toDouble(), g.y.toDouble()) * Aff.rotate(g.rot.toDouble()) * Aff.scale(g.sx.toDouble(), g.sy.toDouble())
        if (abs(base.a * base.d - base.b * base.c) < 1e-9) return null
        val inv = base.inverse()
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (s in sc.layers + sc.guides) {
            if (s.type == "group") continue
            val member = Links.find(project, s.key) ?: continue
            if (!Links.dependsOnGroup(project, member, g.key)) continue
            val q = Geo.corners(Geo.layerPx(s, pw, ph, 1f), 1f)
            for (i in 0 until 4) {
                val x = q[i * 2].toDouble(); val y = q[i * 2 + 1].toDouble()
                val lx = inv.mapX(x, y); val ly = inv.mapY(x, y)
                x0 = minOf(x0, lx); x1 = maxOf(x1, lx); y0 = minOf(y0, ly); y1 = maxOf(y1, ly)
            }
        }
        if (x1 < x0) return null
        val xs = doubleArrayOf(x0, x1, x1, x0); val ys = doubleArrayOf(y0, y0, y1, y1)
        val out = FloatArray(8)
        for (i in 0 until 4) {
            out[i * 2] = (base.mapX(xs[i], ys[i]) * scale).toFloat()
            out[i * 2 + 1] = (base.mapY(xs[i], ys[i]) * scale).toFloat()
        }
        return out
    }

    internal fun pickAt(x: Float, y: Float) {
        val sc = glView.scene ?: return
        val gs = gizmo.width.toFloat() / project.width()
        for (sl in (sc.layers + sc.guides.filter { it.type == "null" }).asReversed()) {
            val q = Geo.corners(Geo.layerPx(sl, project.width().toFloat(), project.height().toFloat(), 1f), gs)
            if (Geo.inQuad(q, x, y)) {
                // tapping something inside a closed group picks the group itself
                var hit = sl.key
                var g = Links.find(project, Links.find(project, sl.key)?.groupId); var n = 0
                while (g != null && n++ < 32) { if (g.collapsed) hit = g.id; g = Links.find(project, g.groupId) }
                if (eyePick) { multi.add(hit); selected = hit; showPicks() } else select(hit)
                return
            }
        }
        select(null)
    }

    internal fun seek(ms: Long) {
        timeMs = if (project.layers.isEmpty()) 0L else ms.coerceIn(0L, project.durationMs)
        refreshFrame(true)
    }

    internal val frameCb = object : Choreographer.FrameCallback {
        override fun doFrame(ns: Long) {
            if (!playing) return
            if (playBaseNs == 0L) { playBaseNs = ns; playBaseMs = timeMs }
            var t = playBaseMs + (ns - playBaseNs) / 1_000_000L
            var wrapped = false
            if (t >= project.durationMs) { t %= project.durationMs; playBaseNs = ns; playBaseMs = t; wrapped = true }
            timeMs = t
            refreshFrame(true)
            if (wrapped) previewAudio.start(t)
            else if (SystemClock.uptimeMillis() - audioChecked > 500L) {
                audioChecked = SystemClock.uptimeMillis()
                // resync only on a real drift (Bluetooth output latency is allowed to be large)
                val ap = previewAudio.positionMs()
                if (previewAudio.running && ap >= 0L && SystemClock.uptimeMillis() - previewAudio.startedAtMs > 1500L &&
                    abs(t - ap) > 400L) previewAudio.start(t)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    internal fun togglePlay() {
        if (!playing && project.layers.isEmpty()) return
        playing = !playing
        playBtn.set(if (playing) Ic.PAUSE else Ic.PLAY, Color.WHITE)
        if (playing) {
            if (timeMs >= project.durationMs - 1) timeMs = 0L
            playBaseNs = 0L
            syncAudioSpecs()
            previewAudio.start(timeMs)
            audioChecked = SystemClock.uptimeMillis()
            Choreographer.getInstance().postFrameCallback(frameCb)
        } else previewAudio.stop()
    }

    /** hands the audio engine an immutable snapshot of what should be audible and starts decoding new sources */
    internal fun syncAudioSpecs() {
        val specs = ArrayList<PreviewAudio.Spec>()
        for (l in project.layers) {
            if (l.muted || (l.type != "video" && l.type != "audio")) continue
            val name = l.media ?: continue
            if (l.srcDur > PcmCache.MAX_MS) continue
            val path = mediaDirPath + "/" + name
            PcmCache.prefetch(path)
            specs.add(PreviewAudio.Spec(path, l.start, l.end - l.start, l.mediaInMs))
        }
        previewAudio.setSpecs(specs)
    }

    /** Video layer -> standalone audio file on a new audio layer, video muted (the "Extract Audio" button). */
    internal fun extractAudio(l: Layer) {
        if (l.type != "video") return
        val src = l.media ?: return
        if (playing) togglePlay()
        toast(this, "Extracting audio…")
        val projectId = project.id
        val layerId = l.id
        Thread {
            val name = newId() + ".aud"
            val dst = ProjectStore.mediaFile(this, projectId, name)
            val ok = try { AudioExtract.toM4a(ProjectStore.mediaFile(this, projectId, src).absolutePath, dst) } catch (e: Exception) { Log.e("FlowX", "extract audio: ${e.message}"); false }
            val dur = if (ok) MediaProbe.audioDurationMs(dst.absolutePath) else null
            ui.post {
                if (isDestroyed) return@post
                val v = project.layers.firstOrNull { it.id == layerId }
                if (!ok || dur == null || v == null) {
                    dst.delete()
                    if (v != null) toast(this, if (ok) "Could not read the extracted audio" else "This video has no audio to extract")
                    return@post
                }
                pushUndo()
                val a = Layer(newId(), "audio", v.name.substringBeforeLast('.') + " (audio)")
                a.media = name; a.srcDur = dur
                a.start = v.start; a.end = v.end; a.mediaInMs = v.mediaInMs
                a.w = project.width(); a.h = project.height()
                v.muted = true
                project.layers.add(project.layers.indexOf(v) + 1, a)
                select(a.id)
                renderNow()
                toast(this, "Audio extracted to a new track (video muted)")
            }
        }.start()
    }

    /** active keyframe world: "layer" (Move/Blend/Edit) or "fx.<uid>" (one effect). Ease/graph, delete and jumping only touch this world. */
    internal var keyScope = "pos"
    internal val layerScopes = setOf("pos", "scale", "rot", "opacity")

    internal fun scopeTracks(l: Layer): List<Track> = l.tracksIn(keyScope)
    internal fun scopeKeyTimes(l: Layer): List<Long> = scopeTracks(l).flatMap { t -> t.keys.map { it.t } }.distinct().sorted()

    internal fun setScope(s: String) {
        if (keyScope == s) return
        keyScope = s; timeline.scope = s
        val l = sel()
        if (selKey >= 0 && (l == null || scopeTracks(l).none { it.keyAt(selKey, tol()) != null })) {
            selKey = -1L; timeline.selKey = -1L
            if (tab == TAB_EASE) { tab = TAB_ATTR; panelKey = "?" }
        }
        timeline.invalidate()
    }

    /** which effect world to show when the Effects tab opens */
    internal fun fxScopeFor(l: Layer): String {
        if (keyScope.startsWith("fx.") && l.effects.any { "fx.${it.uid}" == keyScope }) return keyScope
        val e = l.effects.firstOrNull { expandedFx.contains(it.uid) } ?: l.effects.firstOrNull()
        return if (e != null) "fx.${e.uid}" else "fx.none"
    }

    internal fun keyTimesAbs(l: Layer): List<Long> =
        scopeKeyTimes(l).map { l.start + it }

    internal fun jumpKey(dir: Int) {
        val l = sel()
        if (project.beats.isNotEmpty()) {
            val tb = tol()
            val bt = if (dir < 0) project.beats.filter { it < timeMs - tb }.maxOrNull() else project.beats.filter { it > timeMs + tb }.minOrNull()
            if (bt != null) seek(bt) else toast(this, "No more beat marks")
            return
        }
        if (l == null) { toast(this, "Select a layer to jump between its keyframes"); return }
        val times = keyTimesAbs(l)
        val tl = tol()
        val target = if (dir < 0) times.filter { it < timeMs - tl }.maxOrNull() else times.filter { it > timeMs + tl }.minOrNull()
        if (target != null) seek(target) else toast(this, "No more keyframes")
    }

    // ---------------------------------------------------------------- selection & layer ops

    /** multi-select mode, started by long-pressing an eye: only the cut bar is shown at the bottom */
    internal var eyePick = false
    /** selected layers while [eyePick] is on; [selected] is the main one (handles) */
    internal val multi = LinkedHashSet<String>()

    internal fun togglePick(l: Layer) {
        if (!eyePick) { select(l.id); eyePick = true; multi.add(l.id) }
        else if (!multi.remove(l.id)) { multi.add(l.id); selected = l.id }
        else if (multi.isEmpty()) { select(null); return }
        else if (selected == l.id) selected = multi.last()
        showPicks()
    }

    internal fun showPicks() {
        selKey = -1L; tab = -1
        timeline.selectedId = selected; timeline.selKey = -1L
        timeline.eyePicked = eyePick; timeline.picked = multi
        refreshTop(); refreshPanel(); refreshFrame(true); timeline.invalidate()
    }

    internal fun picks(): List<Layer> = project.layers.filter { it.id in multi }

    /** trim start (0), split (1) or trim end (2) every picked layer that is under the playhead */
    internal fun multiCut(kind: Int) {
        val m = max(1L, 1000L / project.fps); val t = timeMs
        val hit = picks().filter { (kind != 1 || it.type != "group") && t > it.start + m && t < it.end - m }
        if (hit.isEmpty()) { toast(this, "Move the playhead inside the layer first"); return }
        pushUndo()
        for (l in hit) when (kind) {
            0 -> { val delta = t - l.start; shiftKeys(l, -delta); l.mediaInMs += delta; l.start = t }
            2 -> l.end = t
            else -> {
                val second = cloneLayer(l, "")
                shiftKeys(second, -(t - l.start))
                second.mediaInMs = l.mediaInMs + (t - l.start)
                second.start = t; second.end = l.end; l.end = t
                project.layers.add(project.layers.indexOf(l) + 1, second)
                multi.remove(l.id); multi.add(second.id)
                if (selected == l.id) selected = second.id
            }
        }
        timeline.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showPicks(); renderNow()
    }

    internal fun select(id: String?) {
        if (selected == id && id == null) return
        selected = id; selKey = -1L; tab = -1
        eyePick = false; multi.clear(); timeline.eyePicked = false
        timeline.selectedId = id; timeline.selKey = -1L
        setScope("pos")
        refreshTop(); refreshPanel(); refreshFrame(true)
        if (id != null) gizmo.popIn()
    }

    internal fun popAnim(id: String) {
        popId = id
        ValueAnimator.ofFloat(0.5f, 1f).apply {
            duration = 480; interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { popVal = it.animatedValue as Float; refreshFrame(false) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { popId = null; popVal = 1f; refreshFrame(false) }
            })
            start()
        }
    }

    /** Where a new layer goes: from the playhead to the current end, or 5 s long when there is no room left.
     *  Call it before the layer is added, because the project length follows the layers. */
    internal fun placeNew(l: Layer) {
        val total = project.durationMs
        l.start = snapFrame(timeMs)
        l.end = if (project.layers.isNotEmpty() && l.start <= total - 500L) total else l.start + 5000L
    }

    internal fun addLayer(type: String) {
        pushUndo()
        val n = project.layers.count { it.type == type } + 1
        val l = Layer(newId(), type, "${typeName(type)} $n")
        placeNew(l)
        val minDim = min(project.width(), project.height())
        l.color = palette[(project.layers.size) % palette.size]
        when (type) {
            "null" -> { l.w = (minDim * 0.14f).toInt(); l.h = l.w }
            "shape" -> { val s = (minDim * 0.45f).toInt(); l.w = s; l.h = s; l.corner = s * 0.12f }
            "text" -> {
                l.textSize = project.height() * 0.12f; l.textColor = Color.WHITE
                val d = ContentArt.measureText(l.text, l.textSize); l.w = d[0]; l.h = d[1]
            }
        }
        project.layers.add(l)
        popAnim(l.id)
        select(l.id)
        scheduleSave()
    }

    internal fun cloneLayer(l: Layer, suffix: String): Layer {
        val c = Layer(newId(), l.type, l.name + suffix)
        c.start = l.start; c.end = l.end; c.w = l.w; c.h = l.h; c.color = l.color; c.shape = l.shape; c.corner = l.corner
        c.text = l.text; c.textSize = l.textSize; c.textColor = l.textColor; c.media = l.media; c.visible = l.visible; c.blend = l.blend
        c.scaleLinked = l.scaleLinked; c.labelColor = l.labelColor; c.shapeId = l.shapeId; c.shapeParams.putAll(l.shapeParams)
        c.parentId = l.parentId; c.bind = l.bind?.copyOf(); c.groupId = l.groupId; c.collapsed = l.collapsed
        c.strokeColor = l.strokeColor; c.strokeWidth = l.strokeWidth; c.srcDur = l.srcDur; c.muted = l.muted; c.mediaInMs = l.mediaInMs
        for ((k, t) in l.tracks) {
            val nt = Track(t.base)
            for (kf in t.keys) nt.keys.add(Keyframe(kf.t, kf.v, kf.ease.copyOf()))
            c.tracks[k] = nt
        }
        // effect uids are part of the track keys, so remap them
        for (e in l.effects) {
            val ne = EffectInst(newId().take(5), e.defId); ne.enabled = e.enabled; ne.name = e.name; ne.colors.putAll(e.colors)
            val prefix = "fx.${e.uid}."
            for ((k, t) in l.tracks) if (k.startsWith(prefix)) {
                val nt = Track(t.base)
                for (kf in t.keys) nt.keys.add(Keyframe(kf.t, kf.v, kf.ease.copyOf()))
                c.tracks["fx.${ne.uid}.${k.removePrefix(prefix)}"] = nt
                c.tracks.remove(k)
            }
            c.effects.add(ne)
        }
        return c
    }

    internal fun duplicateLayer() {
        val l = sel() ?: return
        if (l.type == "group") { copyLayers(listOf(l)); pasteLayers(keepTime = true); return }
        pushUndo()
        val c = cloneLayer(l, " Copy")
        project.layers.add(project.layers.indexOf(l) + 1, c)
        popAnim(c.id)
        select(c.id)
        scheduleSave()
    }

    internal fun deleteLayer() {
        val l = sel() ?: return
        pushUndo()
        removeLayers(if (eyePick) picks() else listOf(l))
        // select(null) returns early when selected is already null, so the toolbar and cut bar stayed on screen: let it clear the selection itself
        select(null)
        updateCutBar()
        timeline.invalidate()
        renderNow()
    }

    // ---------------------------------------------------------------- track editing

    internal fun setTrack(l: Layer, key: String, def: Float, v: Float) {
        val tr = l.track(key, def)
        setScope(l.scopeOf(key))
        if (tr.keys.isEmpty()) tr.base = v else tr.setKey(lt(l), v, tol())
    }

    internal fun askNumber(title: String, cur: Float, ok: (Float) -> Unit) {
        val card = dialogCard(this)
        card.addView(label(this, title, 18f, Kf.ACCENT, true))
        val et = EditText(this).apply {
            setText(if (cur == cur.roundToInt().toFloat()) cur.roundToInt().toString() else cur.toString())
            setTextColor(Kf.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            background = rounded(Kf.CARD2, 14f, Kf.ACCENT, 1.5f); setPadding(dp(16), dp(12), dp(16), dp(12)); setSingleLine(true); selectAll()
        }
        card.addView(et, matchWrap().apply { topMargin = dp(12) })
        var dlg: KfDialog? = null
        val row = LinearLayout(this)
        row.addView(kfButton(this, "Cancel", false).apply { setOnClickListener { dlg?.close() } }, lp(0, -2, 1f).apply { rightMargin = dp(6) })
        row.addView(kfButton(this, "OK").apply {
            setOnClickListener { et.text.toString().toFloatOrNull()?.let { ok(it); dlg?.close() } }
        }, lp(0, -2, 1f).apply { leftMargin = dp(6) })
        card.addView(row, matchWrap().apply { topMargin = dp(16) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    // ---------------------------------------------------------------- panel

    internal fun refreshPanel() {
        val l = sel()
        timeline.selKey = selKey
        val key = if (eyePick) "picks" else (l?.id ?: "none") + "|" + tab
        val changed = key != panelKey
        panelKey = key
        val view: View
        val toolOpen = l != null && tab >= 0
        if (l == null) view = buildAddBar()
        else if (eyePick && tab < 0) view = FrameLayout(this).apply {
            addView(buildCutBar(), FrameLayout.LayoutParams(-1, dp(40), Gravity.CENTER).apply { setMargins(dp(28), 0, dp(28), 0) })
        }
        else if (tab < 0) view = buildToolbar(l)
        else view = buildProps(l)
        bindings.clear()
        panelHost.removeAllViews()
        panelHost.addView(view, FrameLayout.LayoutParams(-1, -1))
        if (l != null && tab >= 0) rebuildContent(false)
        if (changed) {
            view.alpha = 0f; view.translationY = dpf(26f)
            view.animate().alpha(1f).translationY(0f).setDuration(340).setInterpolator(DecelerateInterpolator(2f)).start()
        }
        animateLayout(toolOpen)
    }

    /** Resizes the timeline and the bottom panel together. With a tool panel open the timeline
     *  shrinks and the panel is capped so the preview keeps at least ~a third of the screen
     *  instead of being squeezed to a thin strip. */
    internal fun toolPanelH(): Int {
        val rootH = (rootView?.height?.takeIf { it > 0 }) ?: (resources.displayMetrics.heightPixels - dp(80))
        val chrome = dp(60 + 54 + 3)
        val previewMin = max(dp(220), (rootH * 0.33f).toInt())
        return (rootH - chrome - previewMin - dp(140)).coerceIn(dp(200), dp(318))
    }

    internal fun animateLayout(toolOpen: Boolean) {
        val tlT: Int; val pnT: Int
        if (!toolOpen) { tlT = dp(222); pnT = dp(72) }
        else { tlT = dp(140); pnT = toolPanelH() }
        val pl = panelHost.layoutParams; val tlp = tlWrap.layoutParams
        val pFrom = pl.height; val tFrom = tlp.height
        if (pFrom == pnT && tFrom == tlT) return
        layoutAnim?.cancel()
        layoutAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320; interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                val f = it.animatedValue as Float
                pl.height = (pFrom + (pnT - pFrom) * f).toInt(); panelHost.layoutParams = pl
                tlp.height = (tFrom + (tlT - tFrom) * f).toInt(); tlWrap.layoutParams = tlp
            }
            start()
        }
    }

    internal fun buildAddBar(): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(5), dp(6), dp(5)) }
        val items = listOf(Triple("Media", Ic.MEDIA, "media"), Triple("Text", Ic.TEXT, "text"), Triple("Solid", Ic.SOLID, "solid"),
            Triple("Shape", Ic.SHAPE, "shape"), Triple("Adjust", Ic.ADJUST, "adjust"), Triple("Null", Ic.NULL, "null"))
        items.forEachIndexed { i, (name, icon, type) ->
            val color = when (type) { "media" -> 0xFFFFA63D; "text" -> 0xFF2DD4BF; "solid" -> 0xFF6EA8FF
                "shape" -> 0xFFB794FF; "adjust" -> 0xFFFF7AB8; else -> 0xFFFF6B6B }.toInt()
            val cell = toolCell(name, icon, color)
            cell.setOnClickListener {
                if (type == "media") showAddMedia()
                else if (type == "shape") showShapePicker()
                else addLayer(type)
            }
            row.addView(cell, lp(0, -2, 1f))
            cell.alpha = 0f; cell.translationY = dpf(20f)
            cell.animate().alpha(1f).translationY(0f).setStartDelay(i * 50L).setDuration(360).setInterpolator(OvershootInterpolator(1.6f)).start()
        }
        return row
    }

    internal fun toolTitle(t: Int): String = when (t) {
        TAB_ATTR -> "Move"; TAB_FX -> "Effects"; TAB_LAYER -> "Edit"; TAB_EASE -> "Ease"; else -> "Blend"
    }

    internal fun rebuildContent(animate: Boolean) {
        val host = contentHost ?: return
        val l = sel() ?: return
        val sy = contentScroll?.scrollY ?: 0
        bindings.clear()
        builtRows.clear()
        host.removeAllViews()
        host.setPadding(dp(12), dp(10), dp(12), dp(24))
        easeEditor = null
        when (tab) {
            TAB_ATTR -> buildAttr(l, host)
            TAB_FX -> buildFx(l, host)
            TAB_LAYER -> buildLayerTab(l, host)
            TAB_EASE -> buildEase(l, host)
            TAB_BLEND -> buildBlend(l, host)
        }
        if (builtRows.isNotEmpty() && activeKey !in builtRows) activeKey = builtRows.keys.first()
        for (b in bindings) b()
        if (animate) { host.alpha = 0f; host.translationY = dpf(14f); host.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator(2f)).start() }
        else contentScroll?.post { contentScroll?.scrollTo(0, sy) }
    }

    // ---- reusable rows

    internal fun addRow(host: LinearLayout, v: View) { host.addView(v, matchWrap().apply { bottomMargin = dp(8) }) }

    internal fun propRow(l: Layer, key: String, def: Float, name: String, dmin: Float, dmax: Float, dstep: Float,
                        span: Float, decimals: Int, suffix: String, mul: Float = 1f): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(10), dp(6), dp(10), dp(2)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = label(this, name, 13f, Kf.TEXT, true)
        val diamond = IconView(this, Ic.DIAMOND, Kf.MUTED)
        head.addView(title, lp(0, -2, 1f).apply { leftMargin = dp(4) })
        head.addView(diamond, lp(dp(14), dp(14)))
        builtRows[key] = def
        head.setPadding(0, dp(6), dp(4), 0)
        box.addView(head)
        val rs = RulerSlider(this).apply {
            min = dmin; max = dmax; step = dstep; this.span = span; tickEvery = niceTick(span)
            this.decimals = decimals; this.suffix = suffix
        }
        box.addView(rs, lp(-1, dp(60)))
        val refresh: () -> Unit = {
            val tr = l.tracks[key]
            rs.value = (tr?.at(lt(l)) ?: def) * mul
            val has = tr != null && tr.keys.isNotEmpty()
            val onKey = tr?.keyAt(lt(l), tol()) != null
            diamond.set(if (onKey) Ic.DIAMOND_FILLED else Ic.DIAMOND, if (has) Kf.ACCENT else Kf.MUTED)
            title.setTextColor(if (activeKey == key) Kf.ACCENT else Kf.TEXT)
        }
        bindings.add(refresh)
        rs.onBegin = { activate(key); pushUndo() }
        rs.onChange = { dv -> setTrack(l, key, def, dv / mul); renderNow() }
        rs.onBubbleTap = { askNumber(name, rs.value) { v -> pushUndo(); setTrack(l, key, def, v.coerceIn(dmin, dmax) / mul); renderNow() } }
        box.setOnClickListener { activate(key) }
        return box
    }

    internal fun plainRow(name: String, v: Float, mn: Float, mx: Float, st: Float, span: Float, dec: Int, suffix: String, set: (Float) -> Unit): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(8), dp(14), dp(2)) }
        box.addView(label(this, name, 13f, Kf.ACCENT, true))
        val rs = RulerSlider(this).apply { min = mn; max = mx; step = st; this.span = span; tickEvery = niceTick(span); decimals = dec; this.suffix = suffix; value = v }
        rs.onBegin = { pushUndo() }
        rs.onChange = { nv -> set(nv); renderNow() }
        rs.onBubbleTap = { askNumber(name, rs.value) { x -> pushUndo(); val c = x.coerceIn(mn, mx); rs.value = c; set(c); renderNow() } }
        box.addView(rs, lp(-1, dp(60)))
        return box
    }

    internal fun swatchRow(name: String, color: Int, hasAlpha: Boolean, onSet: (Int) -> Unit): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(12), dp(14), dp(12)); pressable(0.98f) }
        row.addView(label(this, name, 14f, Kf.TEXT, true), lp(0, -2, 1f))
        val sw = View(this).apply { background = rounded(color, 10f, Color.WHITE, 1.5f) }
        row.addView(sw, lp(dp(54), dp(30)))
        row.setOnClickListener {
            pickColor(name, color, hasAlpha) { c -> sw.background = rounded(c, 10f, Color.WHITE, 1.5f); onSet(c) }
        }
        return row
    }

    internal fun pickColor(title: String, initial: Int, hasAlpha: Boolean, onChange: (Int) -> Unit) {
        val hsv = FloatArray(3); Color.colorToHSV(initial, hsv)
        var a = Color.alpha(initial)
        val card = dialogCard(this)
        card.addView(label(this, title, 20f, Kf.ACCENT, true))
        val prev = View(this).apply { background = rounded(initial, 14f, Color.WHITE, 1.5f) }
        card.addView(prev, matchWrap().apply { topMargin = dp(12) }.also { it.height = dp(40) })
        val sh = RulerSlider(this); val ss = RulerSlider(this); val sv = RulerSlider(this); val sa = RulerSlider(this)
        fun applyColor() {
            val c = Color.HSVToColor(a, hsv)
            prev.background = rounded(c, 14f, Color.WHITE, 1.5f)
            onChange(c)
        }
        fun cfg(s: RulerSlider, mx: Float, span: Float, v: Float, sfx: String, f: (Float) -> Unit) {
            s.min = 0f; s.max = mx; s.step = 1f; s.span = span; s.tickEvery = niceTick(span); s.suffix = sfx; s.value = v
            s.onChange = { nv -> f(nv); applyColor() }
        }
        cfg(sh, 360f, 120f, hsv[0], "°") { hsv[0] = it }
        cfg(ss, 100f, 60f, hsv[1] * 100f, "%") { hsv[1] = it / 100f }
        cfg(sv, 100f, 60f, hsv[2] * 100f, "%") { hsv[2] = it / 100f }
        cfg(sa, 100f, 60f, a / 2.55f, "%") { a = (it * 2.55f).roundToInt().coerceIn(0, 255) }
        card.addView(label(this, "Hue", 12f, Kf.MUTED), matchWrap().apply { topMargin = dp(8) }); card.addView(sh, lp(-1, dp(58)))
        card.addView(label(this, "Saturation", 12f, Kf.MUTED)); card.addView(ss, lp(-1, dp(58)))
        card.addView(label(this, "Brightness", 12f, Kf.MUTED)); card.addView(sv, lp(-1, dp(58)))
        if (hasAlpha) { card.addView(label(this, "Alpha", 12f, Kf.MUTED)); card.addView(sa, lp(-1, dp(58))) }
        val pr = LinearLayout(this)
        for (c in palette) {
            val s = View(this).apply { background = rounded(c, 14f, Kf.STROKE); pressable(0.85f) }
            s.setOnClickListener {
                Color.colorToHSV(c, hsv); sh.value = hsv[0]; ss.value = hsv[1] * 100f; sv.value = hsv[2] * 100f; applyColor()
            }
            pr.addView(s, lp(0, dp(30), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        card.addView(pr, matchWrap().apply { topMargin = dp(10) })
        var dlg: KfDialog? = null
        card.addView(kfButton(this, "Done").apply { setOnClickListener { pushUndoOnce(); dlg?.close() } }, matchWrap().apply { topMargin = dp(14) })
        pushUndo()
        dlg = KfDialog(this, card).also { it.show() }
    }

    internal fun pushUndoOnce() { /* undo snapshot is taken when the picker opens */ }

    // ---- tabs

    internal fun buildAttr(l: Layer, host: LinearLayout) {
        addRow(host, propRow(l, "x", 0f, "Position X", -4000f, 4000f, 1f, 200f, 0, ""))
        addRow(host, propRow(l, "y", 0f, "Position Y", -4000f, 4000f, 1f, 200f, 0, ""))
        if (l.scaleLinked) addRow(host, propRow(l, "scale", 100f, "Scale (%)", -2000f, 2000f, 0.5f, 80f, 1, ""))
        else {
            addRow(host, propRow(l, "scale", 100f, "Scale X (%)", -2000f, 2000f, 0.5f, 80f, 1, ""))
            addRow(host, propRow(l, "scaleY", 100f, "Scale Y (%)", -2000f, 2000f, 0.5f, 80f, 1, ""))
        }
        addRow(host, propRow(l, "rot", 0f, "Rotation", -720f, 720f, 0.5f, 90f, 1, "°"))
        addRow(host, propRow(l, "opacity", 100f, "Opacity (%)", 0f, 100f, 1f, 50f, 0, ""))
        val link = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(10), dp(14), dp(10)) }
        link.addView(label(this, "Link scale X/Y", 14f, Kf.TEXT, true), lp(0, -2, 1f))
        val sw = KfSwitch(this, l.scaleLinked)
        sw.onToggle = { on ->
            pushUndo()
            if (on) { l.scaleLinked = true; l.tracks.remove("scaleY") } else { l.scaleLinked = false; ensureScaleY(l) }
            rebuildContent(false); renderNow()
        }
        link.addView(sw)
        addRow(host, link)
        addRow(host, kfButton(this, "Reset to default", false).apply {
            setOnClickListener {
                pushUndo()
                for (k in listOf("x", "y", "scale", "scaleY", "rot", "opacity")) l.tracks.remove(k)
                l.scaleLinked = true; selKey = -1L; timeline.selKey = -1L
                rebuildContent(false); timeline.invalidate(); renderNow()
            }
        })
    }

    internal fun buildLayerTab(l: Layer, host: LinearLayout) {
        val nameRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(12), dp(14), dp(12)); pressable(0.98f) }
        nameRow.addView(label(this, "Name", 14f, Kf.MUTED, true), lp(0, -2, 1f))
        nameRow.addView(label(this, l.name, 15f, Kf.TEXT, true))
        nameRow.setOnClickListener {
            val card = dialogCard(this)
            card.addView(label(this, "Layer name", 18f, Kf.ACCENT, true))
            val et = EditText(this).apply { setText(l.name); setTextColor(Kf.TEXT); background = rounded(Kf.CARD2, 14f, Kf.ACCENT, 1.5f); setPadding(dp(14), dp(12), dp(14), dp(12)); setSingleLine(true); selectAll() }
            card.addView(et, matchWrap().apply { topMargin = dp(12) })
            var dlg: KfDialog? = null
            card.addView(kfButton(this, "OK").apply { setOnClickListener {
                val n = et.text.toString().trim()
                if (n.isNotEmpty()) { pushUndo(); l.name = n; refreshTop(); rebuildContent(false); timeline.invalidate(); scheduleSave() }
                dlg?.close() } }, matchWrap().apply { topMargin = dp(14) })
            dlg = KfDialog(this, card).also { it.show() }
        }
        addRow(host, nameRow)

        if (l.type == "solid") addRow(host, swatchRow("Color", l.color, true) { c -> l.color = c; renderNow() })
        if (l.type == "shape") {
            val sdef = l.shapeId?.let { ShapeLib.get(it) }
            if (sdef != null) {
                addRow(host, swatchRow("Fill color", l.color, true) { c -> l.color = c; renderNow() })
                for (pd in sdef.params) when (pd.kind) {
                    "spinner" -> {
                        val mx = if (pd.max > pd.min) pd.max else pd.min + 1f
                        val range = mx - pd.min
                        val span = (range / 10f).coerceIn(pd.step * 20f, max(pd.step * 20f, range))
                        val dec = when { pd.step >= 1f -> 0; pd.step >= 0.1f -> 1; else -> 2 }
                        addRow(host, plainRow(pd.label, l.shapeParams[pd.id] ?: pd.def, pd.min, mx, pd.step, span, dec, if (pd.unit == "angle") "°" else "") { v ->
                            l.shapeParams[pd.id] = v; refreshShape(l) })
                    }
                    "point" -> for (c in 0 until pd.comps) {
                        val k = "${pd.id}.${axName(c)}"
                        addRow(host, plainRow(pd.label + " " + axName(c).uppercase(), l.shapeParams[k] ?: pd.vdef[c], pd.vmin[c], pd.vmax[c],
                            max(0.5f, pd.step), 200f, 0, "") { v -> l.shapeParams[k] = v; refreshShape(l) })
                    }
                    "switch" -> {
                        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(10), dp(14), dp(10)) }
                        r.addView(label(this, pd.label, 14f, Kf.TEXT, true), lp(0, -2, 1f))
                        val sw = KfSwitch(this, (l.shapeParams[pd.id] ?: pd.def) >= 0.5f)
                        sw.onToggle = { on -> pushUndo(); l.shapeParams[pd.id] = if (on) 1f else 0f; refreshShape(l); renderNow() }
                        r.addView(sw); addRow(host, r)
                    }
                }
                addRow(host, plainRow("Stroke width", l.strokeWidth, 0f, 200f, 0.5f, 40f, 1, "") { v -> l.strokeWidth = v; refreshShape(l) })
                addRow(host, swatchRow("Stroke color", l.strokeColor, true) { c -> l.strokeColor = c; renderNow() })
            } else {
                addRow(host, swatchRow("Color", l.color, true) { c -> l.color = c; renderNow() })
                val shapes = LinearLayout(this).apply { background = rounded(Kf.CARD, 18f); setPadding(dp(10), dp(10), dp(10), dp(10)) }
                shapes.addView(ChipRow(this, listOf("Rectangle", "Ellipse"), l.shape) { pushUndo(); l.shape = it; renderNow() }, lp(-1, -2))
                addRow(host, shapes)
                addRow(host, plainRow("Width", l.w.toFloat(), 4f, 8000f, 1f, 300f, 0, "") { l.w = it.roundToInt() })
                addRow(host, plainRow("Height", l.h.toFloat(), 4f, 8000f, 1f, 300f, 0, "") { l.h = it.roundToInt() })
                addRow(host, plainRow("Corner radius", l.corner, 0f, 2000f, 1f, 200f, 0, "") { l.corner = it })
            }
        }
        if (l.type == "text") {
            val edit = kfButton(this, "Edit text", false).apply {
                setOnClickListener {
                    val card = dialogCard(this@EditorActivity)
                    card.addView(label(this@EditorActivity, "Text", 18f, Kf.ACCENT, true))
                    val et = EditText(this@EditorActivity).apply {
                        setText(l.text); setTextColor(Kf.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        background = rounded(Kf.CARD2, 14f, Kf.ACCENT, 1.5f); setPadding(dp(14), dp(12), dp(14), dp(12)); minLines = 2; selectAll()
                    }
                    card.addView(et, matchWrap().apply { topMargin = dp(12) })
                    var dlg: KfDialog? = null
                    card.addView(kfButton(this@EditorActivity, "OK").apply { setOnClickListener {
                        val t = et.text.toString().ifEmpty { " " }
                        pushUndo(); l.text = t
                        val d = ContentArt.measureText(l.text, l.textSize); l.w = d[0]; l.h = d[1]
                        renderNow(); dlg?.close() } }, matchWrap().apply { topMargin = dp(14) })
                    dlg = KfDialog(this@EditorActivity, card).also { it.show() }
                }
            }
            addRow(host, edit)
            addRow(host, plainRow("Font size", l.textSize, 8f, 1200f, 1f, 200f, 0, "") { v ->
                l.textSize = v; val d = ContentArt.measureText(l.text, v); l.w = d[0]; l.h = d[1] })
            addRow(host, swatchRow("Text color", l.textColor, true) { c -> l.textColor = c; renderNow() })
        }
        if (l.type == "media") {
            addRow(host, kfButton(this, "Replace image", false).apply {
                setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_MEDIA) }
            })
        }
        if (l.type == "video" || l.type == "audio") {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(14), dp(10), dp(14), dp(10)) }
            row.addView(label(this, "Mute", 14f, Kf.TEXT, true), lp(0, -2, 1f))
            val sw = KfSwitch(this, l.muted)
            sw.onToggle = { on -> pushUndo(); l.muted = on; scheduleSave() }
            row.addView(sw)
            addRow(host, row)
            if (l.type == "video") addRow(host, kfButton(this, "Extract audio to a new track", false).apply { setOnClickListener { extractAudio(l) } })
            addRow(host, label(this, "Dragging either edge trims normally and keeps the picture continuous at the cut. Stretching a clip past its own length freezes on its last frame instead of looping.", 13f, Kf.MUTED))
        }
        if (l.type == "adjust") addRow(host, label(this, "Effects on an adjustment layer are applied to everything below it.", 13f, Kf.MUTED))
        val order = LinearLayout(this)
        order.addView(kfButton(this, "Move up", false).apply { setOnClickListener { moveLayer(l, 1) } }, lp(0, -2, 1f).apply { rightMargin = dp(6) })
        order.addView(kfButton(this, "Move down", false).apply { setOnClickListener { moveLayer(l, -1) } }, lp(0, -2, 1f).apply { leftMargin = dp(6) })
        addRow(host, order)
    }

    internal fun moveLayer(l: Layer, d: Int) {
        val i = project.layers.indexOf(l); val j = i + d
        if (i < 0 || j < 0 || j >= project.layers.size) return
        pushUndo(); project.layers.removeAt(i); project.layers.add(j, l)
        timeline.invalidate(); renderNow()
    }

    internal fun buildFx(l: Layer, host: LinearLayout) {
        if (l.effects.isEmpty()) addRow(host, label(this, "No effects.\nTap + to add.", 13f, Kf.MUTED).apply { gravity = Gravity.CENTER })
        for (e in l.effects) addRow(host, effectCard(l, e))
        addRow(host, kfButton(this, "+  Add Effect").apply { setOnClickListener { showAddEffect(l) } })
    }

    internal fun effectCard(l: Layer, e: EffectInst): View {
        val def = EffectLib.get(e.defId)
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(EffectThumbView(this, e.defId, true, true), lp(dp(36), dp(36)))
        val nm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nm.addView(label(this, e.name ?: def?.name ?: e.defId, 15f, Kf.TEXT, true).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END })
        nm.addView(label(this, def?.category ?: "missing effect", 11f, Kf.MUTED), matchWrap().apply { topMargin = dp(2) })
        head.addView(nm, lp(0, -2, 1f).apply { leftMargin = dp(10) })
        val sw = KfSwitch(this, e.enabled)
        sw.onToggle = { on -> pushUndo(); e.enabled = on; renderNow() }
        head.addView(sw)
        val open = expandedFx.contains(e.uid)
        val chev = iconBtn(this, if (open) Ic.CHEV_UP else Ic.CHEV_DOWN, 38, 8, Kf.MUTED)
        chev.setOnClickListener { if (open) expandedFx.remove(e.uid) else { expandedFx.add(e.uid); setScope("fx.${e.uid}") }; rebuildContent(false) }
        head.addView(chev)
        val menu = iconBtn(this, Ic.DOTS, 44, 11, Kf.TEXT)
        menu.setOnClickListener { showEffectMenu(it, l, e) }
        head.addView(menu)
        card.addView(head)
        if (open && def != null) {
            if (def.desc.isNotEmpty()) card.addView(label(this, def.desc, 12f, Kf.MUTED), matchWrap().apply { topMargin = dp(8) })
            for (pd in def.params) {
                val key = "fx.${e.uid}.${pd.id}"
                val ctl = pd.controller
                val active = ctl == null || (l.tracks["fx.${e.uid}.$ctl"]?.base ?: def.params.firstOrNull { it.id == ctl }?.def ?: 0f) >= 0.5f
                val row: View = when (pd.kind) {
                    "section" -> label(this, pd.label.uppercase(), 11f, Kf.MUTED, true).apply { setPadding(dp(4), dp(10), 0, 0) }
                    "spinner" -> {
                        val mul = if (pd.unit == "percent") 100f else 1f
                        val dmin = pd.min * mul; val dmax = pd.max * mul; val dstep = pd.step * mul
                        val range = dmax - dmin
                        val span = when (pd.unit) { "angle" -> 90f; "hz" -> 4f; "percent" -> min(50f, range); else -> (range / 10f).coerceIn(dstep * 20f, max(dstep * 20f, range)) }
                        val dec = when { dstep >= 1f -> 0; dstep >= 0.1f -> 1; dstep >= 0.01f -> 2; else -> 3 }
                        val sfx = when (pd.unit) { "angle" -> "°"; "percent" -> "%"; "hz" -> " Hz"; else -> "" }
                        propRow(l, key, pd.def, pd.label, dmin, dmax, dstep, span, dec, sfx, mul)
                    }
                    "switch" -> {
                        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = rounded(Kf.CARD2, 16f); setPadding(dp(14), dp(10), dp(14), dp(10)) }
                        r.addView(label(this, pd.label, 14f, Kf.TEXT, true), lp(0, -2, 1f))
                        val s = KfSwitch(this, (l.tracks[key]?.base ?: pd.def) >= 0.5f)
                        s.onToggle = { on -> pushUndo(); l.track(key, pd.def).base = if (on) 1f else 0f; rebuildContent(false); renderNow() }
                        r.addView(s); r
                    }
                    "selector" -> {
                        val r = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD2, 16f); setPadding(dp(10), dp(10), dp(10), dp(10)) }
                        r.addView(label(this, pd.label, 13f, Kf.ACCENT, true), matchWrap().apply { bottomMargin = dp(8); leftMargin = dp(4) })
                        val cur = (l.tracks[key]?.base ?: pd.def).roundToInt()
                        val idx = pd.choices.indexOfFirst { it.second == cur }.coerceAtLeast(0)
                        r.addView(ChipRow(this, pd.choices.map { it.first }, idx) { i -> pushUndo(); l.track(key, pd.def).base = pd.choices[i].second.toFloat(); renderNow() })
                        r
                    }
                    "point", "xyz" -> {
                        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        box.addView(label(this, pd.label, 13f, Kf.ACCENT, true), matchWrap().apply { leftMargin = dp(4) })
                        val sfx = if (pd.unit == "rotate") "°" else ""
                        for (c in 0 until pd.comps) box.addView(
                            propRow(l, "fx.${e.uid}.${pd.id}.${axName(c)}", pd.vdef[c], axName(c).uppercase(), pd.vmin[c], pd.vmax[c],
                                max(0.1f, pd.step), 200f, 0, sfx),
                            matchWrap().apply { topMargin = dp(6) })
                        box
                    }
                    "color" -> swatchRow(pd.label, e.colors[pd.id] ?: pd.defColor, pd.hasAlpha) { c -> e.colors[pd.id] = c; renderNow() }
                    else -> View(this)
                }
                val gate = GateLayout(this).apply { orientation = LinearLayout.VERTICAL; blocked = !active; alpha = if (active) 1f else 0.38f }
                gate.addView(row)
                card.addView(gate, matchWrap().apply { topMargin = dp(8) })
            }
        }
        return card
    }

    /** Full-screen "Effects" page (not a popup): added directly to the window's content
     *  view so it gets the whole screen to browse in, with its own header + back arrow.
     *  Tracked in fxPage so onBackPressed (and the header's back button) can close it. */
    internal var fxPage: View? = null
    internal var fxPageCleanup: (() -> Unit)? = null

    internal fun closeFxPage(): Boolean {
        val v = fxPage ?: return false
        (v.parent as? ViewGroup)?.removeView(v)
        fxPage = null
        fxPageCleanup?.invoke(); fxPageCleanup = null
        EffectThumbs.setWanted(emptySet())
        return true
    }

    internal fun showAddEffect(l: Layer) {
        closeFxPage()
        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        val page = FrameLayout(this).apply { setBackgroundColor(Kf.BG); isClickable = true; isFocusable = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(col, FrameLayout.LayoutParams(-1, -1))

        val head = FrameLayout(this).apply { setBackgroundColor(Kf.BG2) }
        val back = iconBtn(this, Ic.BACK, 44, 11)
        back.setOnClickListener { closeFxPage() }
        head.addView(back, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(6) })
        head.addView(label(this, "Effects", 18f, Color.WHITE, true), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { leftMargin = dp(58) })
        col.addView(head, lp(-1, dp(56)))
        col.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(-1, dp(1)))

        val body2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(10)) }
        val search = EditText(this).apply {
            hint = "Search effects"; setHintTextColor(Kf.MUTED); setTextColor(Kf.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = rounded(0xFF0E1429.toInt(), 14f, Kf.STROKE); setPadding(dp(14), dp(10), dp(14), dp(10)); setSingleLine(true)
        }
        body2.addView(search)
        val cats = listOf("All") + EffectLib.categories()
        var cat = "All"
        val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chipRow = LinearLayout(this)
        val chipViews = ArrayList<TextView>()
        val countTv = label(this, "", 12f, Kf.MUTED)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(grid)
        var cells = ArrayList<Pair<String, EffectThumbView>>()

        val loadR = Runnable {
            val r = android.graphics.Rect()
            val ids = HashSet<String>()
            for ((id, v) in cells) if (v.getGlobalVisibleRect(r) && r.height() > dp(24)) ids.add(id)
            EffectThumbs.setWanted(ids)
            for ((id, v) in cells) if (ids.contains(id)) v.ensure()
        }
        fun scheduleLoad(delay: Long) { ui.removeCallbacks(loadR); ui.postDelayed(loadR, delay) }

        fun rebuild() {
            grid.removeAllViews(); cells = ArrayList()
            val q = search.text.toString().trim().lowercase()
            val list = EffectLib.all().filter { it.supported && (cat == "All" || it.category == cat) &&
                (q.isEmpty() || it.name.lowercase().contains(q) || it.category.contains(q)) }
            countTv.text = "${list.size} effects"
            var i = 0
            while (i < list.size) {
                val row = LinearLayout(this)
                for (j in 0 until 3) {
                    if (i + j >= list.size) { row.addView(View(this), lp(0, 1, 1f)); continue }
                    val d = list[i + j]
                    val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD2, 16f); setPadding(dp(5), dp(5), dp(5), dp(7)); pressable(0.94f) }
                    val tv = EffectThumbView(this, d.id, true, false)
                    cell.addView(tv, lp(-1, dp(92)))
                    cell.addView(label(this, d.name, 11f, Kf.TEXT, true).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER },
                        matchWrap().apply { topMargin = dp(6) })
                    cell.setOnClickListener {
                        pushUndo()
                        val e = EffectInst(newId().take(5), d.id)
                        l.effects.add(e); expandedFx.add(e.uid)
                        setScope("fx.${e.uid}")
                        closeFxPage(); tab = TAB_FX
                        refreshPanel(); renderNow(); timeline.invalidate()
                    }
                    cells.add(d.id to tv)
                    row.addView(cell, lp(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                }
                grid.addView(row, matchWrap())
                i += 3
            }
            sv.scrollTo(0, 0)
            scheduleLoad(60)
        }

        fun styleChips() { chipViews.forEachIndexed { i, t -> val on = cats[i] == cat
            t.setTextColor(if (on) Kf.ON_ACCENT else Kf.TEXT); t.background = rounded(if (on) Kf.ACCENT else Kf.CARD2, 14f) } }
        cats.forEach { c ->
            val t = label(this, Labels.prettify(c), 13f, Kf.TEXT, true).apply { setPadding(dp(14), dp(7), dp(14), dp(7)); pressable(0.94f) }
            t.setOnClickListener { cat = c; styleChips(); rebuild() }
            chipViews.add(t)
            chipRow.addView(t, lp(-2, -2).apply { rightMargin = dp(6) })
        }
        styleChips()
        chipScroll.addView(chipRow)
        body2.addView(chipScroll, matchWrap().apply { topMargin = dp(10) })
        body2.addView(countTv, matchWrap().apply { topMargin = dp(8); leftMargin = dp(4) })
        // Full remaining height — this is the "page" difference vs. the old capped-height dialog sheet.
        body2.addView(sv, lp(-1, 0, 1f).apply { topMargin = dp(6) })
        col.addView(body2, lp(-1, 0, 1f))

        var pendingSearch: Runnable? = null
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pendingSearch?.let { ui.removeCallbacks(it) }
                val r = Runnable { rebuild() }
                pendingSearch = r
                ui.postDelayed(r, 250)
            }
        })
        sv.setOnScrollChangeListener { _, _, _, _, _ -> scheduleLoad(120) }
        rebuild()

        fxPageCleanup = { ui.removeCallbacks(loadR); pendingSearch?.let { ui.removeCallbacks(it) } }
        fxPage = page
        page.alpha = 0f; page.translationX = dpf(40f)
        contentRoot.addView(page, FrameLayout.LayoutParams(-1, -1))
        page.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    internal fun buildEase(l: Layer, host: LinearLayout) {
        val k = scopeTracks(l).firstNotNullOfOrNull { it.keyAt(selKey, tol()) }
        if (k == null) { selKey = -1L; timeline.selKey = -1L; tab = TAB_ATTR; panelKey = "?"; ui.post { refreshPanel() }; return }
        host.setPadding(dp(10), dp(8), dp(10), dp(8))
        // size everything to the panel so the curve AND the preset curves are visible without scrolling
        val boxH = max(dp(104), toolPanelH() - dp(16 + 48))
        val editor = BezierEditorView(this).apply { ease = k.ease.copyOf() }
        easeEditor = editor
        editor.view = graphView
        val rel = scopeKeyTimes(l)
        val i0 = rel.indexOfFirst { abs(it - k.t) <= tol() }
        val main = scopeTracks(l).firstOrNull { it.keyAt(k.t, tol()) != null }
        if (main != null && i0 >= 0 && i0 < rel.size - 1) {
            editor.fromValue = main.at(rel[i0]); editor.toValue = main.at(rel[i0 + 1])
            editor.segmentSec = max(1L, rel[i0 + 1] - rel[i0]) / 1000f
        }
        addRow(host, ChipRow(this, listOf("Ease", "Value", "Speed"), graphView) { graphView = it; editor.view = it })
        editor.onBegin = { pushUndo() }
        editor.onChange = { e -> applyEase(l, e) }
        val row = LinearLayout(this)
        row.addView(editor, lp(0, boxH, 1f))
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val minis = ArrayList<MiniCurve>()
        for ((n, e) in Ease.PRESETS) {
            val mc = MiniCurve(this, e, n)
            mc.on = (0 until 4).all { abs(e[it] - k.ease[it]) < 0.005f }
            mc.setOnClickListener {
                pushUndo()
                val c = e.copyOf(); editor.ease = c; applyEase(l, c)
                minis.forEach { it.on = false }; mc.on = true
            }
            minis.add(mc)
            col.addView(mc, lp(dp(84), dp(58)).apply { bottomMargin = dp(6) })
        }
        sv.addView(col)
        row.addView(sv, lp(dp(92), boxH).apply { leftMargin = dp(8) })
        host.addView(row, matchWrap())
        updateEaseMarker(l)
    }

    /** the Ease tab always edits the segment the playhead is in: scrub into another segment and it follows */
    internal fun syncEaseSegment() {
        if (tab != TAB_EASE) return
        val l = sel() ?: return
        val kts = scopeKeyTimes(l)
        if (kts.size < 2) return
        val rel = timeMs - l.start
        var seg = kts[0]
        for (i in 0 until kts.size - 1) if (rel >= kts[i]) seg = kts[i]
        if (abs(seg - selKey) > tol()) {
            selKey = seg; timeline.selKey = seg
            rebuildContent(false)
        } else updateEaseMarker(l)
    }

    internal fun updateEaseMarker(l: Layer) {
        val ed = easeEditor ?: return
        val kts = scopeKeyTimes(l)
        val i = kts.indexOfFirst { abs(it - selKey) <= tol() }
        if (i < 0 || i >= kts.size - 1) { ed.playP = -1f; return }
        val span = max(1L, kts[i + 1] - kts[i]).toFloat()
        val rel = timeMs - l.start
        ed.playP = if (rel < kts[i] || rel > kts[i + 1]) -1f else ((rel - kts[i]) / span).coerceIn(0f, 1f)
    }

    internal fun applyEase(l: Layer, e: FloatArray) {
        for (t in scopeTracks(l)) t.keyAt(selKey, tol())?.ease = e.copyOf()
        renderNow()
    }

    // ---------------------------------------------------------------- project settings

    internal fun afterProjectChange() {
        frame.aspect = project.width().toFloat() / project.height()
        timeline.fps = project.fps
        timeline.invalidate()
        refreshFrame(true); scheduleSave()
    }

    internal fun rescale(f: Float) {
        for (l in project.layers) {
            l.bind?.let { it[4] = it[4] * f; it[5] = it[5] * f }
            if (l.w > 0) l.w = max(1, (l.w * f).roundToInt()); if (l.h > 0) l.h = max(1, (l.h * f).roundToInt())
            l.corner *= f; l.textSize *= f
            if (l.type == "text") { val d = ContentArt.measureText(l.text, l.textSize); l.w = d[0]; l.h = d[1] }
            for (k in listOf("x", "y")) l.tracks[k]?.let { t -> t.base *= f; for (kf in t.keys) kf.v *= f }
        }
    }

    internal fun showSettings() {
        val card = dialogCard(this)
        card.setPadding(dp(18), dp(18), dp(18), dp(14))
        card.addView(label(this, "Project Settings", 22f, Color.WHITE, true))
        card.addView(label(this, project.name, 14f, Kf.MUTED), matchWrap().apply { topMargin = dp(2) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sizeTv = label(this, "", 15f, Kf.TEXT, true)
        fun updSize() { sizeTv.text = "${project.width()} × ${project.height()}   ·   ${project.aspectLabel()}   ·   ${project.fps} fps" }
        updSize()
        body.addView(sizeTv, matchWrap().apply { topMargin = dp(14) })

        body.addView(label(this, "ASPECT RATIO", 12f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(16) })
        val aspects = listOf(16 to 9, 9 to 16, 1 to 1, 4 to 5, 4 to 3, 3 to 4, 3 to 2, 21 to 9)
        val chips = ArrayList<AspectChip>()
        for (r in 0 until 2) {
            val row = LinearLayout(this)
            for (c in 0 until 4) {
                val a = aspects[r * 4 + c]
                val chip = AspectChip(this, a.first, a.second, "${a.first}:${a.second}")
                chip.on = project.aspW == a.first && project.aspH == a.second
                chip.setOnClickListener {
                    pushUndo(); project.aspW = a.first; project.aspH = a.second
                    chips.forEach { it.on = false }; chip.on = true; updSize(); afterProjectChange()
                }
                chips.add(chip)
                row.addView(chip, lp(0, dp(74), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            body.addView(row, matchWrap().apply { topMargin = dp(6) })
        }
        body.addView(label(this, "RESOLUTION", 12f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(16) })
        val resVals = listOf(720, 1080, 2160)
        body.addView(ChipRow(this, listOf("720p", "1080p", "4K"), max(0, resVals.indexOf(project.res))) { i ->
            pushUndo(); val f = resVals[i].toFloat() / project.res; rescale(f); project.res = resVals[i]; updSize(); afterProjectChange()
        }, matchWrap().apply { topMargin = dp(8) })

        body.addView(label(this, "FRAME RATE", 12f, Kf.MUTED, true), matchWrap().apply { topMargin = dp(16) })
        val fr = RulerSlider(this).apply { min = 10f; max = 60f; step = 1f; span = 40f; tickEvery = 10f; suffix = " FPS"; value = project.fps.toFloat(); background = rounded(0xFF0E1429.toInt(), 14f) }
        val fpsRow = ChipRow(this, listOf("24 fps", "30 fps", "60 fps"), listOf(24, 30, 60).indexOf(project.fps).let { if (it < 0) 1 else it }) { i ->
            pushUndo(); project.fps = listOf(24, 30, 60)[i]; fr.value = project.fps.toFloat(); updSize(); afterProjectChange()
        }
        fr.onBegin = { pushUndo() }
        fr.onChange = { v -> project.fps = v.roundToInt(); updSize(); afterProjectChange() }
        body.addView(fr, lp(-1, dp(66)).apply { topMargin = dp(8) })
        body.addView(fpsRow, matchWrap().apply { topMargin = dp(10) })

        body.addView(swatchRow("Background", project.bg, false) { c -> project.bg = c or 0xFF000000.toInt(); refreshFrame(false); scheduleSave() },
            matchWrap().apply { topMargin = dp(16) })

        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(body) }
        card.addView(sv, lp(-1, min((resources.displayMetrics.heightPixels * 0.62f).toInt(), dp(600))))
        var dlg: KfDialog? = null
        card.addView(kfButton(this, "Close").apply { setOnClickListener { dlg?.close() } }, matchWrap().apply { topMargin = dp(12) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    // ---------------------------------------------------------------- media import

    // ---------------------------------------------------------------- add media page

    /** multiple files: true = each starts where the previous one ends, false = all start at the playhead */
    internal var addInSequence = true

    internal fun showAddMedia() {
        closeFxPage()
        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        val page = FrameLayout(this).apply { setBackgroundColor(Kf.BG); isClickable = true; isFocusable = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(14)) }
        page.addView(col, FrameLayout.LayoutParams(-1, -1))

        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val close = iconBtn(this, Ic.CLOSE, 44, 13, Kf.TEXT)
        close.setOnClickListener { closeFxPage() }
        head.addView(close)
        head.addView(label(this, "Add Media", 18f, Kf.TEXT, true), lp(0, -2, 1f).apply { leftMargin = dp(6) })
        col.addView(head, lp(-1, dp(52)))

        val tabs = LinearLayout(this)
        col.addView(tabs, matchWrap().apply { topMargin = dp(6) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body, lp(-1, 0, 1f))

        val names = listOf("Photos", "Videos", "Audio")
        val chips = ArrayList<TextView>()
        fun show(tabIndex: Int) {
            chips.forEachIndexed { i, chip ->
                chip.background = rounded(if (i == tabIndex) Kf.ACCENT else Kf.CARD2, 20f)
                chip.setTextColor(if (i == tabIndex) Color.WHITE else Kf.MUTED)
            }
            body.removeAllViews()
            when (tabIndex) { 0 -> photoTab(body); 1 -> videoTab(body); else -> audioTab(body) }
        }
        names.forEachIndexed { i, name ->
            val chip = label(this, name, 13f, Kf.MUTED, true).apply { gravity = Gravity.CENTER; setPadding(dp(18), dp(10), dp(18), dp(10)); pressable(0.94f) }
            chip.setOnClickListener { show(i) }
            chips.add(chip)
            tabs.addView(chip, lp(-2, -2).apply { rightMargin = dp(8) })
        }
        show(0)

        contentRoot.addView(page, FrameLayout.LayoutParams(-1, -1))
        fxPage = page
        page.alpha = 0f; page.translationY = dpf(40f)
        page.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    internal fun photoTab(body: LinearLayout) {
        body.addView(label(this, "When adding several files", 13f, Kf.MUTED), matchWrap().apply { topMargin = dp(16) })
        val row = LinearLayout(this)
        val hint = label(this, "", 12f, Kf.MUTED)
        val cards = ArrayList<Pair<LinearLayout, ModeArt>>()
        fun mark() {
            cards.forEachIndexed { i, (card, art) ->
                val on = (i == 0) == addInSequence
                card.background = rounded(Kf.CARD2, 12f, if (on) Kf.ACCENT else Kf.STROKE, if (on) 2f else 1f)
                art.on = on; art.invalidate()
            }
            hint.text = if (addInSequence) "Each file starts where the previous one ends." else "Every file starts at the playhead, stacked as layers."
        }
        listOf("One after another", "All at once").forEachIndexed { i, name ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; pressable(0.96f) }
            val art = ModeArt(this, i == 0)
            card.addView(art, lp(dp(48), dp(36)))
            card.addView(label(this, name, 12f, Kf.TEXT, true).apply { gravity = Gravity.CENTER }, matchWrap().apply { topMargin = dp(6) })
            card.setOnClickListener { addInSequence = i == 0; mark() }
            cards.add(card to art)
            row.addView(card, lp(0, dp(82), 1f).apply { leftMargin = if (i == 0) 0 else dp(4); rightMargin = if (i == 0) dp(4) else 0 })
        }
        body.addView(row, matchWrap().apply { topMargin = dp(8) })
        body.addView(hint, matchWrap().apply { topMargin = dp(8) })
        mark()

        val preview = if (android.os.Build.VERSION.SDK_INT >= 33) " Long-press an item there to preview it." else ""
        body.addView(label(this, "Photos are picked with Android's own picker, so FlowX never asks for access to your whole gallery.$preview Folder not listed under Albums? Browse all folders instead.", 14f, Kf.MUTED)
            .apply { gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0) }, lp(-1, 0, 1f))
        body.addView(kfButton(this, "Choose from device").apply { setOnClickListener { pickPhotos(false) } }, matchWrap())
        body.addView(kfButton(this, "Browse all folders", false).apply { setOnClickListener { pickPhotos(true) } },
            matchWrap().apply { topMargin = dp(10) })
    }

    internal fun videoTab(body: LinearLayout) {
        body.addView(label(this, "When adding several files", 13f, Kf.MUTED), matchWrap().apply { topMargin = dp(16) })
        val row = LinearLayout(this)
        val hint = label(this, "", 12f, Kf.MUTED)
        val cards = ArrayList<Pair<LinearLayout, ModeArt>>()
        fun mark() {
            cards.forEachIndexed { i, (card, art) ->
                val on = (i == 0) == addInSequence
                card.background = rounded(Kf.CARD2, 12f, if (on) Kf.ACCENT else Kf.STROKE, if (on) 2f else 1f)
                art.on = on; art.invalidate()
            }
            hint.text = if (addInSequence) "Each clip starts where the previous one ends." else "Every clip starts at the playhead, stacked as layers."
        }
        listOf("One after another", "All at once").forEachIndexed { i, name ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; pressable(0.96f) }
            val art = ModeArt(this, i == 0)
            card.addView(art, lp(dp(48), dp(36)))
            card.addView(label(this, name, 12f, Kf.TEXT, true).apply { gravity = Gravity.CENTER }, matchWrap().apply { topMargin = dp(6) })
            card.setOnClickListener { addInSequence = i == 0; mark() }
            cards.add(card to art)
            row.addView(card, lp(0, dp(82), 1f).apply { leftMargin = if (i == 0) 0 else dp(4); rightMargin = if (i == 0) dp(4) else 0 })
        }
        body.addView(row, matchWrap().apply { topMargin = dp(8) })
        body.addView(hint, matchWrap().apply { topMargin = dp(8) })
        mark()

        val preview = if (android.os.Build.VERSION.SDK_INT >= 33) " Long-press an item there to preview it." else ""
        body.addView(label(this, "Videos are picked with Android's own picker, so FlowX never asks for access to your whole gallery.$preview Each clip keeps its own length and its own sound; mute it from the layer panel if you don't want it.", 14f, Kf.MUTED)
            .apply { gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0) }, lp(-1, 0, 1f))
        body.addView(kfButton(this, "Choose from device").apply { setOnClickListener { pickVideos(false) } }, matchWrap())
        body.addView(kfButton(this, "Browse all folders", false).apply { setOnClickListener { pickVideos(true) } },
            matchWrap().apply { topMargin = dp(10) })
    }

    internal fun audioTab(body: LinearLayout) {
        body.addView(label(this, "When adding several files", 13f, Kf.MUTED), matchWrap().apply { topMargin = dp(16) })
        val row = LinearLayout(this)
        val hint = label(this, "", 12f, Kf.MUTED)
        val cards = ArrayList<Pair<LinearLayout, ModeArt>>()
        fun mark() {
            cards.forEachIndexed { i, (card, art) ->
                val on = (i == 0) == addInSequence
                card.background = rounded(Kf.CARD2, 12f, if (on) Kf.ACCENT else Kf.STROKE, if (on) 2f else 1f)
                art.on = on; art.invalidate()
            }
            hint.text = if (addInSequence) "Each track starts where the previous one ends." else "Every track starts at the playhead, stacked as layers."
        }
        listOf("One after another", "All at once").forEachIndexed { i, name ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; pressable(0.96f) }
            val art = ModeArt(this, i == 0)
            card.addView(art, lp(dp(48), dp(36)))
            card.addView(label(this, name, 12f, Kf.TEXT, true).apply { gravity = Gravity.CENTER }, matchWrap().apply { topMargin = dp(6) })
            card.setOnClickListener { addInSequence = i == 0; mark() }
            cards.add(card to art)
            row.addView(card, lp(0, dp(82), 1f).apply { leftMargin = if (i == 0) 0 else dp(4); rightMargin = if (i == 0) dp(4) else 0 })
        }
        body.addView(row, matchWrap().apply { topMargin = dp(8) })
        body.addView(hint, matchWrap().apply { topMargin = dp(8) })
        mark()

        body.addView(label(this, "There's no gallery-style picker for audio, so both options below open your file manager. An audio layer has no picture of its own; it just plays sound for the length you give it.", 14f, Kf.MUTED)
            .apply { gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0) }, lp(-1, 0, 1f))
        body.addView(kfButton(this, "Choose from device").apply { setOnClickListener { pickAudio(false) } }, matchWrap())
        body.addView(kfButton(this, "Browse all folders", false).apply { setOnClickListener { pickAudio(true) } },
            matchWrap().apply { topMargin = dp(10) })
    }

    /** which Add Media tab REQ_ADD's result belongs to: 0 photos, 1 video, 2 audio */
    internal var addMediaKind = 0

    /** True if the system's gallery-style picker (no storage permission needed) can actually be launched here —
     *  native on Android 13+, or backported to Android 11/12 through a Google Play system update. Resolving the
     *  intent, rather than gating on the OS version alone, is what the old code got wrong: a device can be below
     *  API 33 and still have this picker, and the old check sent it to the raw file browser instead. */
    internal fun photoPickerAvailable(): Boolean = try {
        packageManager.resolveActivity(Intent(android.provider.MediaStore.ACTION_PICK_IMAGES), 0) != null
    } catch (e: Exception) { false }

    /** MediaStore.getPickImagesMaxLimit() is a real API-33 method; calling it on an older OS that merely has the
     *  picker backported would throw NoSuchMethodError, so only call it when the live framework actually has it. */
    internal fun pickImagesMaxExtra(): Int =
        if (android.os.Build.VERSION.SDK_INT >= 33) android.provider.MediaStore.getPickImagesMaxLimit() else 100

    internal fun pickVisual(mime: String, allFolders: Boolean) {
        val i = if (!allFolders && photoPickerAvailable())
            Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType(mime)
                .putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, pickImagesMaxExtra())
        else Intent(if (allFolders) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_ADD) } catch (e: Exception) { toast(this, "No file picker found on this phone") }
    }

    internal fun pickPhotos(allFolders: Boolean) { addMediaKind = 0; pickVisual("image/*", allFolders) }
    internal fun pickVideos(allFolders: Boolean) { addMediaKind = 1; pickVisual("video/*", allFolders) }

    internal fun pickAudio(allFolders: Boolean) {
        addMediaKind = 2
        // there is no system "audio picker" equivalent to the Photo Picker, so both buttons use the file browser
        val i = Intent(if (allFolders) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_ADD) } catch (e: Exception) { toast(this, "No file picker found on this phone") }
    }

    internal class Imported(val file: String, val title: String, val w: Int, val h: Int)
    internal class ImportedVideo(val file: String, val title: String, val w: Int, val h: Int, val durationMs: Long)
    internal class ImportedAudio(val file: String, val title: String, val durationMs: Long)

    internal fun displayName(uri: android.net.Uri): String? = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) { null }

    /** copies the picked photos into the project off the UI thread, then adds them as layers in one undo step */
    internal fun importPhotos(uris: List<android.net.Uri>) {
        toast(this, "Importing ${uris.size} ${if (uris.size == 1) "file" else "files"}…")
        val projectId = project.id
        Thread {
            val done = ArrayList<Imported>()
            for (uri in uris) try {
                val name = newId() + ".img"
                val f = ProjectStore.mediaFile(this, projectId, name)
                contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.absolutePath, o)
                if (o.outWidth <= 0) f.delete() else done.add(Imported(name, displayName(uri) ?: "Media", o.outWidth, o.outHeight))
            } catch (e: Exception) { Log.e("FlowX", "import: ${e.message}") }
            ui.post {
                if (isDestroyed) return@post
                val failed = uris.size - done.size
                if (failed > 0) toast(this, "Could not read $failed of ${uris.size} files")
                addPhotoLayers(done)
            }
        }.start()
    }

    internal fun addPhotoLayers(items: List<Imported>) {
        if (items.isEmpty()) return
        pushUndo()
        // worked out once, before any of them is added: the project length follows the layers
        val first = Layer(newId(), "media", "")
        placeNew(first)
        var lastId = first.id
        items.forEachIndexed { n, item ->
            val l = if (n == 0) first else Layer(newId(), "media", "")
            l.name = item.title; l.media = item.file
            val fit = min(project.width().toFloat() / item.w, project.height().toFloat() / item.h)
            l.w = max(1, (item.w * fit).toInt()); l.h = max(1, (item.h * fit).toInt())
            if (items.size > 1 && addInSequence) { l.start = first.start + n * 5000L; l.end = l.start + 5000L }
            else if (n > 0) { l.start = first.start; l.end = first.end }
            project.layers.add(l)
            lastId = l.id
        }
        if (items.size == 1) { popAnim(lastId); select(lastId) }
        else { select(null); renderNow() }
        scheduleSave()
    }

    /** copies the picked videos into the project off the UI thread, probing each one for its real
     *  duration/size before it becomes a layer; a file that doesn't probe cleanly is dropped, never guessed at. */
    internal fun importVideos(uris: List<android.net.Uri>) {
        toast(this, "Importing ${uris.size} ${if (uris.size == 1) "file" else "files"}…")
        val projectId = project.id
        Thread {
            val done = ArrayList<ImportedVideo>()
            for (uri in uris) try {
                val name = newId() + ".vid"
                val f = ProjectStore.mediaFile(this, projectId, name)
                contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                val info = MediaProbe.video(f.absolutePath)
                if (info == null) f.delete() else done.add(ImportedVideo(name, displayName(uri) ?: "Video", info.w, info.h, info.durationMs))
            } catch (e: Exception) { Log.e("FlowX", "import video: ${e.message}") }
            ui.post {
                if (isDestroyed) return@post
                val failed = uris.size - done.size
                if (failed > 0) toast(this, "Could not read $failed of ${uris.size} files")
                addVideoLayers(done)
            }
        }.start()
    }

    internal fun addVideoLayers(items: List<ImportedVideo>) {
        if (items.isEmpty()) return
        pushUndo()
        val first = Layer(newId(), "video", "")
        placeNew(first)
        first.end = first.start + items[0].durationMs // a clip's own length, not the 5s placeholder a still image gets
        var cursorEnd = first.end
        var lastId = first.id
        items.forEachIndexed { n, item ->
            val l = if (n == 0) first else Layer(newId(), "video", "")
            l.name = item.title; l.media = item.file; l.srcDur = item.durationMs
            val fit = min(project.width().toFloat() / item.w, project.height().toFloat() / item.h)
            l.w = max(1, (item.w * fit).toInt()); l.h = max(1, (item.h * fit).toInt())
            if (n > 0) {
                if (items.size > 1 && addInSequence) { l.start = cursorEnd; l.end = l.start + item.durationMs; cursorEnd = l.end }
                else { l.start = first.start; l.end = first.start + item.durationMs }
            }
            project.layers.add(l)
            lastId = l.id
        }
        if (items.size == 1) { popAnim(lastId); select(lastId) }
        else { select(null); renderNow() }
        scheduleSave()
    }

    /** copies the picked audio files into the project off the UI thread; same shape as importVideos,
     *  minus the width/height a sound has none of. */
    internal fun importAudio(uris: List<android.net.Uri>) {
        toast(this, "Importing ${uris.size} ${if (uris.size == 1) "file" else "files"}…")
        val projectId = project.id
        Thread {
            val done = ArrayList<ImportedAudio>()
            for (uri in uris) try {
                val name = newId() + ".aud"
                val f = ProjectStore.mediaFile(this, projectId, name)
                contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                val dur = MediaProbe.audioDurationMs(f.absolutePath)
                if (dur == null) f.delete() else done.add(ImportedAudio(name, displayName(uri) ?: "Audio", dur))
            } catch (e: Exception) { Log.e("FlowX", "import audio: ${e.message}") }
            ui.post {
                if (isDestroyed) return@post
                val failed = uris.size - done.size
                if (failed > 0) toast(this, "Could not read $failed of ${uris.size} files")
                addAudioLayers(done)
            }
        }.start()
    }

    internal fun addAudioLayers(items: List<ImportedAudio>) {
        if (items.isEmpty()) return
        pushUndo()
        val first = Layer(newId(), "audio", "")
        placeNew(first)
        first.end = first.start + items[0].durationMs
        first.w = project.width(); first.h = project.height() // unused for drawing; an audio layer renders nothing
        var cursorEnd = first.end
        var lastId = first.id
        items.forEachIndexed { n, item ->
            val l = if (n == 0) first else Layer(newId(), "audio", "")
            l.name = item.title; l.media = item.file; l.srcDur = item.durationMs
            l.w = project.width(); l.h = project.height()
            if (n > 0) {
                if (items.size > 1 && addInSequence) { l.start = cursorEnd; l.end = l.start + item.durationMs; cursorEnd = l.end }
                else { l.start = first.start; l.end = first.start + item.durationMs }
            }
            project.layers.add(l)
            lastId = l.id
        }
        if (items.size == 1) { popAnim(lastId); select(lastId) }
        else { select(null); renderNow() }
        scheduleSave()
    }

    // ---------------------------------------------------------------- cut tools, layer menu, toolbar, shapes

    internal fun clampScale(v: Float): Float = (if (v < 0f) -1f else 1f) * abs(v).coerceIn(1f, 2000f)

    internal fun updateCutBar() {
        val show = sel() != null && !eyePick
        if (show && cutBar.visibility != View.VISIBLE) {
            cutBar.visibility = View.VISIBLE; cutBar.alpha = 0f; cutBar.translationY = dpf(30f)
            cutBar.animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(OvershootInterpolator(1.4f)).start()
        } else if (!show && cutBar.visibility == View.VISIBLE) {
            cutBar.animate().alpha(0f).translationY(dpf(30f)).setDuration(180).withEndAction { if (sel() == null || eyePick) cutBar.visibility = View.GONE }.start()
        }
    }

    internal fun buildCutBar(): LinearLayout {
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER; background = rounded(0xF71C2856.toInt(), 20f, 0xFF4356A0.toInt()); elevation = dpf(6f) }
        val specs = listOf(Triple(Ic.CUT_L, Kf.ACCENT, 0), Triple(Ic.CUT, Kf.ACCENT, 1), Triple(Ic.CUT_R, Kf.ACCENT, 2), Triple(Ic.TRASH, Kf.DANGER, 3))
        specs.forEachIndexed { i, (kind, tint, id) ->
            if (i > 0) bar.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(dp(1), dp(20)))
            val v = iconBtn(this, kind, 40, 8, if (id == 3) 0xFFFF6B6B.toInt() else Color.WHITE)
            v.layoutParams = lp(0, -1, 1f)
            v.setOnClickListener {
                when (id) { 0 -> trimStartToPlayhead(); 1 -> splitAtPlayhead(); 2 -> trimEndToPlayhead(); else -> deleteLayer() }
            }
            bar.addView(v)
        }
        return bar
    }

    internal fun cutRange(l: Layer): Boolean {
        val m = max(1L, 1000L / project.fps)
        if (timeMs <= l.start + m || timeMs >= l.end - m) { toast(this, "Move the playhead inside the layer first"); return false }
        return true
    }

    /** moves every keyframe by [delta] ms (negative = earlier). Keyframes that fall before 0 are dropped and replaced by one at 0. */
    internal fun shiftKeys(l: Layer, delta: Long) {
        for (tr in l.tracks.values) {
            if (tr.keys.isEmpty()) continue
            if (delta >= 0L) { for (k in tr.keys) k.t += delta; continue }
            val cut = -delta
            val v0 = tr.at(cut)
            val prev = tr.keys.lastOrNull { it.t <= cut }
            val kept = tr.keys.filter { it.t > cut }
            val nk = ArrayList<Keyframe>()
            if (kept.size < tr.keys.size) nk.add(Keyframe(0L, v0, prev?.ease?.copyOf() ?: Ease.IN_OUT.copyOf()))
            for (k in kept) nk.add(Keyframe(k.t + delta, k.v, k.ease))
            tr.keys.clear(); tr.keys.addAll(nk)
        }
    }

    internal fun trimStartToPlayhead() {
        if (eyePick) { multiCut(0); return }
        val l = sel() ?: return
        if (!cutRange(l)) return
        pushUndo()
        shiftKeys(l, -(timeMs - l.start))
        l.start = timeMs
        selKey = -1L; timeline.selKey = -1L
        timeline.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        timeline.invalidate(); renderNow()
    }

    internal fun trimEndToPlayhead() {
        if (eyePick) { multiCut(2); return }
        val l = sel() ?: return
        if (!cutRange(l)) return
        pushUndo()
        l.end = timeMs
        timeline.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        timeline.invalidate(); renderNow()
    }

    internal fun splitAtPlayhead() {
        if (eyePick) { multiCut(1); return }
        val l = sel() ?: return
        if (l.type == "group") { toast(this, "A group can't be split"); return }
        if (!cutRange(l)) return
        pushUndo()
        val t = timeMs
        val second = cloneLayer(l, "")
        shiftKeys(second, -(t - l.start))
        second.mediaInMs = l.mediaInMs + (t - l.start)
        second.start = t; second.end = l.end
        l.end = t
        project.layers.add(project.layers.indexOf(l) + 1, second)
        timeline.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        select(second.id)
        timeline.invalidate(); renderNow()
    }

    internal fun ensureScaleY(l: Layer) {
        if (l.tracks.containsKey("scaleY")) return
        val src = l.track("scale", 100f)
        val t = Track(src.base)
        for (k in src.keys) t.keys.add(Keyframe(k.t, k.v, k.ease.copyOf()))
        l.tracks["scaleY"] = t
    }

    internal fun negateTrack(t: Track) { t.base = -t.base; for (k in t.keys) k.v = -k.v }

    internal fun flipLayer(l: Layer, vertical: Boolean) {
        pushUndo()
        ensureScaleY(l); l.scaleLinked = false
        negateTrack(l.track(if (vertical) "scaleY" else "scale", 100f))
        if (tab >= 0) rebuildContent(false)
        renderNow()
    }

    internal fun fitFill(l: Layer, fill: Boolean) {
        pushUndo()
        val lw = if (l.w > 0) l.w else project.width(); val lh = if (l.h > 0) l.h else project.height()
        val sx = project.width().toFloat() / lw; val sy = project.height().toFloat() / lh
        val s = (if (fill) max(sx, sy) else min(sx, sy)) * 100f
        setTrack(l, "x", 0f, 0f); setTrack(l, "y", 0f, 0f); setTrack(l, "rot", 0f, 0f); setTrack(l, "scale", 100f, s)
        l.scaleLinked = true; l.tracks.remove("scaleY")
        if (tab >= 0) rebuildContent(false)
        renderNow()
    }

    internal fun pickLabelColor(l: Layer) {
        val cols = intArrayOf(0, 0xFFE5484D.toInt(), 0xFFF76B15.toInt(), 0xFFD9A400.toInt(), 0xFF30A46C.toInt(),
            0xFF12A594.toInt(), 0xFF3B82F6.toInt(), 0xFF8E4EC6.toInt(), 0xFFE93D82.toInt())
        val card = dialogCard(this)
        card.addView(label(this, "Label color", 20f, Kf.ACCENT, true))
        var dlg: KfDialog? = null
        val row = LinearLayout(this)
        for (c in cols) {
            val v: View = if (c == 0) label(this, "A", 14f, Kf.TEXT, true).apply { gravity = Gravity.CENTER; background = rounded(Kf.CARD2, 18f, Kf.MUTED) }
            else View(this).apply { background = rounded(c, 18f) }
            v.setOnClickListener { pushUndo(); l.labelColor = c; timeline.invalidate(); scheduleSave(); dlg?.close() }
            v.pressable(0.86f)
            row.addView(v, lp(0, dp(36), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        card.addView(row, matchWrap().apply { topMargin = dp(16) })
        dlg = KfDialog(this, card).also { it.show() }
    }

    internal fun showLayerMenu(anchor: View) {
        val l = sel() ?: return
        val m = android.widget.PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Label color"); m.menu.add(0, 2, 1, "Fill Canvas"); m.menu.add(0, 3, 2, "Fit to Canvas")
        m.menu.add(0, 4, 3, "Flip Horizontal"); m.menu.add(0, 5, 4, "Flip Vertical"); m.menu.add(0, 6, 5, "Duplicate"); m.menu.add(0, 7, 6, "Delete")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> pickLabelColor(l); 2 -> fitFill(l, true); 3 -> fitFill(l, false)
                4 -> flipLayer(l, false); 5 -> flipLayer(l, true); 6 -> duplicateLayer(); 7 -> deleteLayer()
            }
            true
        }
        m.show()
    }

    internal fun openTool(t: Int) {
        val l = sel()
        if (l != null) when (t) {
            TAB_FX -> setScope(fxScopeFor(l))
            TAB_ATTR, TAB_LAYER -> setScope(if (keyScope in layerScopes) keyScope else "pos")
            TAB_BLEND -> setScope("opacity")
        }
        tab = t; refreshPanel()
    }

    internal fun buildToolbar(l: Layer): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Kf.BG) }
        val back = iconBtn(this, Ic.BACK, 40, 9, Kf.ACCENT)
        back.setOnClickListener { select(null) }
        chip(back)
        row.addView(back, lp(dp(38), dp(40)).apply { leftMargin = dp(6) })
        val items = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(5), dp(6), dp(5)) }
        var n = 0
        fun add(name: String, icon: Int, weight: Float = 1f, size: Float = 11f, act: () -> Unit) {
            val color = when (icon) { Ic.EDIT -> 0xFF6EA8FF; Ic.MOVE -> 0xFF2DD4BF; Ic.FX -> 0xFFFFC857
                Ic.BLEND -> 0xFFB794FF; Ic.FOLDER -> 0xFFF5C542; Ic.LAYERS -> 0xFFFF7AB8; else -> 0xFF4ADE80 }.toInt()
            val cell = toolCell(name, icon, color, size)
            cell.setOnClickListener { act() }
            items.addView(cell, lp(0, -2, weight))
            cell.alpha = 0f; cell.translationX = dpf(24f)
            cell.animate().alpha(1f).translationX(0f).setStartDelay(n * 40L).setDuration(320).setInterpolator(OvershootInterpolator(1.5f)).start()
            n++
        }
        add("Edit", Ic.EDIT) { openTool(TAB_LAYER) }
        add("Move", Ic.MOVE) { openTool(TAB_ATTR) }
        if (l.type != "null" && l.type != "group") {
            add("Effects", Ic.FX) { openTool(TAB_FX) }
            add("Blend", Ic.BLEND) { openTool(TAB_BLEND) }
        }
        if (l.type == "group") {
            add("Opacity", Ic.BLEND) { openTool(TAB_BLEND) }
            add(if (l.collapsed) "Expand" else "Collapse", Ic.FOLDER) { toggleGroup(l) }
            add("Ungroup", Ic.LAYERS) { ungroup(l) }
        }
        if (l.type == "video") add("Extract Audio", Ic.AUDIO, 1.5f, 9.5f) { extractAudio(l) }
        row.addView(items, lp(0, -1, 1f))
        return row
    }

    internal fun buildBlend(l: Layer, host: LinearLayout) {
        addRow(host, propRow(l, "opacity", 100f, "Opacity (%)", 0f, 100f, 1f, 50f, 0, ""))
        if (l.type != "adjust" && l.type != "group") {
            val bl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD, 18f); setPadding(dp(10), dp(10), dp(10), dp(10)) }
            bl.addView(label(this, "Blend mode", 13f, Kf.ACCENT, true), matchWrap().apply { bottomMargin = dp(8); leftMargin = dp(4) })
            bl.addView(ChipRow(this, listOf("Normal", "Add", "Multiply", "Screen"), l.blend) { pushUndo(); l.blend = it; renderNow() })
            addRow(host, bl)
        }
    }

    internal fun refreshShape(l: Layer) {
        val def = ShapeLib.get(l.shapeId ?: return) ?: return
        val geo = ShapeLib.geometry(def, l.shapeParams) ?: return
        val e = ShapeLib.extent(geo, l.strokeWidth)
        l.w = e[0]; l.h = e[1]
    }

    internal fun addShapeLayer(def: ShapeDef) {
        pushUndo()
        // Count only layers using this SAME shape, not every shape layer — otherwise
        // a Line added after a Triangle was wrongly named "Line 2" instead of "Line 1".
        val n = project.layers.count { it.type == "shape" && it.shapeId == def.id } + 1
        val l = Layer(newId(), "shape", "${def.name} $n")
        l.shapeId = def.id
        l.shapeParams.putAll(ShapeLib.defaults(def))
        val minDim = min(project.width(), project.height())
        l.color = palette[project.layers.size % palette.size]
        if (def.id == "line" || def.id == "arc") { l.strokeColor = l.color; l.color = 0; l.strokeWidth = max(6f, minDim * 0.012f) }
        refreshShape(l)
        l.track("scale", 100f).base = (minDim * 0.35f / max(1, max(l.w, l.h)) * 100f).coerceIn(5f, 2000f)
        placeNew(l)
        project.layers.add(l)
        popAnim(l.id)
        select(l.id)
        scheduleSave()
    }

    /** tap on the time bubble: drop a beat mark on this frame (tap again on the same frame removes it) */
    internal fun toggleBeat() {
        val t = snapFrame(timeMs)
        val existing = project.beats.firstOrNull { abs(it - t) <= tol() }
        pushUndo()
        if (existing == null) { project.beats.add(t); project.beats.sort(); toast(this, "Beat mark added") }
        else { project.beats.remove(existing); toast(this, "Beat mark removed") }
        timeline.invalidate(); scheduleSave()
    }

    /** long-press on the time bubble: use this frame as the project thumbnail (again on the same frame resets it) */
    internal fun toggleThumb() {
        val t = snapFrame(timeMs)
        pushUndo()
        if (project.thumbMs >= 0L && abs(project.thumbMs - t) <= tol()) { project.thumbMs = -1L; toast(this, "Thumbnail frame reset") }
        else { project.thumbMs = t; toast(this, "Thumbnail frame set") }
        timeline.invalidate(); scheduleSave()
    }

    internal fun showShapePicker() {
        val card = dialogCard(this)
        card.addView(label(this, "Shapes", 22f, Kf.ACCENT, true))
        val defs = ShapeLib.all()
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(body)
        var dlg: KfDialog? = null
        var i = 0
        while (i < defs.size) {
            val row = LinearLayout(this)
            for (j in 0 until 4) {
                if (i + j >= defs.size) { row.addView(View(this), lp(0, 1, 1f)); continue }
                val d = defs[i + j]
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD2, 16f); setPadding(dp(4), dp(6), dp(4), dp(6)); pressable(0.92f) }
                cell.addView(BitmapView(this, ShapeLib.preview(d, dp(72))), lp(-1, dp(62)))
                cell.addView(label(this, d.name, 11f, Kf.TEXT, true).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER },
                    matchWrap().apply { topMargin = dp(4) })
                cell.setOnClickListener { dlg?.close(); addShapeLayer(d) }
                row.addView(cell, lp(0, -2, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            body.addView(row, matchWrap())
            i += 4
        }
        card.addView(sv, lp(-1, min((resources.displayMetrics.heightPixels * 0.5f).toInt(), dp(460))).apply { topMargin = dp(10) })
        card.addView(kfButton(this, "Close", false).apply { setOnClickListener { dlg?.close() } }, matchWrap().apply { topMargin = dp(12) })
        dlg = KfDialog(this, card, true).also { it.show() }
    }


    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ADD && resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data.data)
            if (uris.isNotEmpty()) {
                closeFxPage()
                when (addMediaKind) { 1 -> importVideos(uris); 2 -> importAudio(uris); else -> importPhotos(uris) }
            }
            return
        }
        if (requestCode != REQ_MEDIA || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val name = newId() + ".img"
            val f = ProjectStore.mediaFile(this, project.id, name)
            contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, o)
            if (o.outWidth <= 0) { f.delete(); toast(this, "Could not read that image"); return }
            pushUndo()
            val existing = sel()
            val fit = min(project.width().toFloat() / o.outWidth, project.height().toFloat() / o.outHeight)
            if (existing != null && existing.type == "media") {
                existing.media = name; existing.w = (o.outWidth * fit).toInt(); existing.h = (o.outHeight * fit).toInt()
                renderNow(); return
            }
            val l = Layer(newId(), "media", "Media ${project.layers.count { it.type == "media" } + 1}")
            l.media = name; l.w = max(1, (o.outWidth * fit).toInt()); l.h = max(1, (o.outHeight * fit).toInt())
            placeNew(l)
            project.layers.add(l)
            popAnim(l.id); select(l.id); scheduleSave()
        } catch (e: Exception) { toast(this, "Import failed: ${e.message}") }
    }
}

/** small timeline drawing on the two "several files" cards of the Add Media page */
class ModeArt(ctx: Context, private val sequence: Boolean) : View(ctx) {
    var on = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.color = Color.WHITE
        c.drawRect(w * 0.14f, 0f, w * 0.14f + dpf(1.5f), h, p)
        p.color = if (on) Kf.ACCENT else Kf.MUTED
        val lefts = if (sequence) floatArrayOf(0.18f, 0.46f, 0.66f) else floatArrayOf(0.18f, 0.18f, 0.18f)
        val widths = if (sequence) floatArrayOf(0.28f, 0.20f, 0.30f) else floatArrayOf(0.55f, 0.40f, 0.68f)
        for (i in 0 until 3) {
            val top = h * (0.08f + 0.32f * i)
            c.drawRoundRect(w * lefts[i], top, w * (lefts[i] + widths[i]), top + h * 0.2f, dpf(2f), dpf(2f), p)
        }
    }
}

class BitmapView(ctx: Context, private val bmp: Bitmap) : View(ctx) {
    private val dst = RectF()
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val sz = min(width, height).toFloat()
        val l = (width - sz) / 2f; val t = (height - sz) / 2f
        dst.set(l, t, l + sz, t + sz)
        c.drawBitmap(bmp, null, dst, p)
    }
}
