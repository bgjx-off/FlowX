package app.motion.flowx

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** An image the AM project uses that could not be read automatically; the layer is a gray placeholder until the user picks the file. */
class AmPendingMedia(val layerId: String, val filename: String, val w: Int, val h: Int)

class AmImportResult(val project: Project, val report: List<String>, val pending: List<AmPendingMedia>)

/**
 * Imports an Alight Motion scene (the `<scene ...>` XML, or a zip that contains it) as a new FlowX project.
 *
 * Mapping, all derived from Am_Example.xml and the AM app's own preset XMLs:
 *  - scene width/height/fps/bgcolor -> project aspect, resolution (= shorter side), fps, background
 *  - <shape s=".rect"> -> shape layer (shape id = part after the last '.'), <shape fillType="media"> -> media layer,
 *    <text> -> text layer; startTime/endTime are milliseconds
 *  - <transform>: <location> (absolute scene pixels, top-left origin) -> x/y offsets from the canvas centre,
 *    <scale> (1.0 = 100 %) -> scale/scaleY in percent, <rotation> (degrees) -> rot
 *  - <kf t="seconds since layer start" v="..." e="cubicBezier x1 y1 x2 y2"> -> Keyframe in ms. AM stores the easing on the
 *    key a segment ENDS at (missing e = linear); FlowX stores it on the key a segment STARTS at, so it is shifted by one key.
 *  - <effect id="com.alightcreative.effects.X"> -> EffectInst when FlowX has that (supported) effect; <property> -> fx tracks
 * Everything else is skipped and listed in the report instead of being guessed.
 */
object AlightImport {

    private class Rep {
        private val counts = LinkedHashMap<String, Int>()
        fun note(msg: String) { counts[msg] = (counts[msg] ?: 0) + 1 }
        fun lines(): List<String> = counts.map { (m, n) -> if (n > 1) "$m (x$n)" else m }
    }

    private class AmKey(val t: Double, val v: String, val e: String?)
    private class AmAnim(val value: String?, val keys: List<AmKey>)
    private class AmMediaRef(val uri: String, val filename: String)

    // ---- input ---------------------------------------------------------------------------------

    private fun isZip(b: ByteArray) = b.size > 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte()

    /** true when [bytes] is an AM scene XML or a zip (a FlowX project file is JSON, never either) */
    fun isAlight(bytes: ByteArray): Boolean =
        isZip(bytes) || String(bytes, 0, min(bytes.size, 4096), Charsets.UTF_8).contains("<scene")

    private fun readXml(bytes: ByteArray): String {
        if (!isZip(bytes)) return String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || !e.name.endsWith(".xml", ignoreCase = true)) continue
                val t = z.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF")
                if (t.contains("<scene")) return t
            }
        }
        throw IllegalArgumentException("no scene XML inside the archive")
    }

    private fun parseXml(xml: String): Element {
        val f = DocumentBuilderFactory.newInstance()
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) { }
        return f.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }

    // ---- small parsers --------------------------------------------------------------------------

    private fun nums(s: String): List<Float> = s.split(',').mapNotNull { it.trim().toFloatOrNull() }

    private fun color(s: String): Int? = try { Color.parseColor(s.trim()) } catch (_: Exception) { null }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    private fun anim(el: Element): AmAnim {
        val ks = ArrayList<AmKey>()
        for (k in kids(el)) {
            if (k.tagName != "kf") continue
            val t = k.getAttribute("t").toDoubleOrNull() ?: continue
            ks.add(AmKey(t, k.getAttribute("v"), k.getAttribute("e").ifEmpty { null }))
        }
        return AmAnim(if (el.hasAttribute("value")) el.getAttribute("value") else null, ks)
    }

    private fun firstValue(a: AmAnim): String? = a.value ?: a.keys.firstOrNull()?.v

    private fun ease(e: String?, rep: Rep): FloatArray {
        if (e == null) return Ease.LINEAR.copyOf()
        val p = e.trim().split(Regex("\\s+"))
        if (p[0] == "cubicBezier" && p.size == 5) {
            val v = p.drop(1).map { it.toFloatOrNull() }
            if (v.none { it == null }) return floatArrayOf(v[0]!!, v[1]!!, v[2]!!, v[3]!!)
        }
        rep.note("easing '${p[0]}' is not supported; linear used")
        return Ease.LINEAR.copyOf()
    }

    /** one component [comp] of an AM animatable value as a FlowX Track; null when the value has no such component */
    private fun buildTrack(a: AmAnim, comp: Int, map: (Float) -> Float, rep: Rep): Track? {
        if (a.keys.isEmpty()) {
            val v = a.value?.let { nums(it).getOrNull(comp) } ?: return null
            return Track(map(v))
        }
        val pts = ArrayList<Triple<Long, Float, String?>>()
        for (k in a.keys) {
            val c = nums(k.v).getOrNull(comp) ?: continue
            pts.add(Triple(max(0L, (k.t * 1000.0).roundToLong()), map(c), k.e))
        }
        pts.sortBy { it.first }
        val u = ArrayList<Triple<Long, Float, String?>>()
        for (q in pts) { if (u.isNotEmpty() && u.last().first == q.first) u[u.size - 1] = q else u.add(q) }
        if (u.isEmpty()) return null
        val tr = Track(u[0].second)
        for (i in u.indices) {
            // AM keeps the easing on the key a segment ends at; FlowX keeps it on the key a segment starts at
            val e = if (i + 1 < u.size) ease(u[i + 1].third, rep) else Ease.LINEAR.copyOf()
            tr.keys.add(Keyframe(u[i].first, u[i].second, e))
        }
        return tr
    }

    private fun sameTrack(a: Track, b: Track): Boolean {
        if (a.keys.size != b.keys.size) return false
        if (a.keys.isEmpty()) return abs(a.base - b.base) < 1e-3f
        for (i in a.keys.indices) if (a.keys[i].t != b.keys[i].t || abs(a.keys[i].v - b.keys[i].v) > 1e-3f) return false
        return true
    }

    // ---- layers -----------------------------------------------------------------------------------

    private fun baseLayer(el: Element, type: String, defName: String): Layer {
        val l = Layer(newId(), type, el.getAttribute("label").ifBlank { defName })
        l.start = max(0L, el.getAttribute("startTime").toLongOrNull() ?: 0L)
        l.end = max(l.start + 1L, el.getAttribute("endTime").toLongOrNull() ?: (l.start + 5000L))
        return l
    }

    private fun applyTransform(l: Layer, tf: Element?, amW: Int, amH: Int, rep: Rep) {
        if (tf == null) return
        val cx = amW / 2f
        val cy = amH / 2f
        for (c in kids(tf)) when (c.tagName) {
            "location" -> {
                val a = anim(c)
                buildTrack(a, 0, { it - cx }, rep)?.let { l.tracks["x"] = it }
                buildTrack(a, 1, { it - cy }, rep)?.let { l.tracks["y"] = it }
            }
            "scale" -> {
                val a = anim(c)
                val tx = buildTrack(a, 0, { it * 100f }, rep)
                val ty = buildTrack(a, 1, { it * 100f }, rep)
                if (tx != null) l.tracks["scale"] = tx
                if (ty != null && (tx == null || !sameTrack(tx, ty))) { l.tracks["scaleY"] = ty; l.scaleLinked = false }
            }
            "rotation" -> buildTrack(anim(c), 0, { it }, rep)?.let { l.tracks["rot"] = it }
            else -> rep.note("transform property <${c.tagName}> is not imported")
        }
    }

    private fun addEffects(l: Layer, el: Element, rep: Rep) {
        for (ee in kids(el)) {
            if (ee.tagName != "effect") continue
            val id = ee.getAttribute("id")
            val def = EffectLib.get(id)
            if (def == null || !def.supported) {
                rep.note("effect '${id.substringAfterLast('.')}' is not available in FlowX and was skipped")
                continue
            }
            val inst = EffectInst(newId(), def.id)
            for (pe in kids(ee)) {
                if (pe.tagName != "property") continue
                val name = pe.getAttribute("name")
                val pd = def.params.firstOrNull { it.id == name }
                if (pd == null) { rep.note("effect '${def.name}': unknown parameter '$name' dropped"); continue }
                val a = anim(pe)
                when (pd.kind) {
                    "spinner", "switch", "selector" ->
                        buildTrack(a, 0, { it }, rep)?.let { l.tracks["fx.${inst.uid}.${pd.id}"] = it }
                    "point", "xyz" -> for (c in 0 until pd.comps)
                        buildTrack(a, c, { it }, rep)?.let { l.tracks["fx.${inst.uid}.${pd.id}.${axName(c)}"] = it }
                    "color" -> {
                        firstValue(a)?.let { color(it) }?.let { inst.colors[pd.id] = it }
                        if (a.keys.size > 1) rep.note("animated effect colors are not supported; first color used")
                    }
                }
            }
            l.effects.add(inst)
        }
    }

    private fun fillColorOf(el: Element): Int? {
        val fc = kids(el).firstOrNull { it.tagName == "fillColor" } ?: return null
        return firstValue(anim(fc))?.let { color(it) }
    }

    private fun refreshShape(l: Layer) {
        val def = ShapeLib.get(l.shapeId ?: return) ?: return
        val geo = ShapeLib.geometry(def, l.shapeParams) ?: return
        val e = ShapeLib.extent(geo, l.strokeWidth)
        l.w = e[0]; l.h = e[1]
    }

    /** rectangle whose extent is [w] x [h]; calibrates once in case the shape script treats "size" as half-size */
    private fun makeRect(l: Layer, w: Float, h: Float) {
        val def = ShapeLib.get("rect") ?: run { l.w = max(1, w.toInt()); l.h = max(1, h.toInt()); return }
        l.shapeId = def.id
        l.shapeParams.putAll(ShapeLib.defaults(def))
        l.shapeParams["size.x"] = w; l.shapeParams["size.y"] = h
        refreshShape(l)
        if (abs(l.w - w) > 1.5f && abs(l.w - 2f * w) <= 1.5f) {
            l.shapeParams["size.x"] = w / 2f; l.shapeParams["size.y"] = h / 2f
            refreshShape(l)
        }
    }

    private fun shapeLayer(
        ctx: Context, el: Element, p: Project, amW: Int, amH: Int,
        media: Map<String, AmMediaRef>, src: ByteArray, pending: MutableList<AmPendingMedia>, rep: Rep
    ): Layer {
        val props = HashMap<String, Element>()
        for (c in kids(el)) if (c.tagName == "property") props[c.getAttribute("name")] = c
        val sizeV = props["size"]?.let { firstValue(anim(it)) }?.let { nums(it) }
        val tf = kids(el).firstOrNull { it.tagName == "transform" }
        if (kids(el).any { it.tagName == "gradient" }) rep.note("gradient fills are not supported; flat fill color used")

        val isImage = el.getAttribute("fillType") == "media" && el.getAttribute("fillImage").isNotEmpty()
        val l: Layer
        if (el.getAttribute("fillType") == "media" && !isImage) {
            // fillVideo or an unknown media fill
            l = baseLayer(el, "shape", "Video")
            makeRect(l, sizeV?.getOrNull(0) ?: amW.toFloat(), sizeV?.getOrNull(1) ?: amH.toFloat())
            l.color = 0xFF555555.toInt()
            rep.note("video fills are not imported; a gray placeholder layer was created")
        } else if (isImage) {
            val uri = el.getAttribute("fillImage")
            val fn = media[uri]?.filename?.ifBlank { null } ?: uri.substringAfterLast('/')
            val w = sizeV?.getOrNull(0) ?: amW.toFloat()
            val h = sizeV?.getOrNull(1) ?: amH.toFloat()
            val saved = copyMedia(ctx, p.id, uri, fn, src)
            if (saved != null) {
                l = baseLayer(el, "media", fn)
                l.media = saved
                l.w = max(1, w.toInt()); l.h = max(1, h.toInt())
            } else {
                l = baseLayer(el, "shape", fn)
                makeRect(l, w, h)
                l.color = 0xFF555555.toInt()
                l.name = "[missing] $fn"
                pending.add(AmPendingMedia(l.id, fn, max(1, w.toInt()), max(1, h.toInt())))
            }
        } else {
            l = baseLayer(el, "shape", "Shape")
            val sid = el.getAttribute("s").substringAfterLast('.')
            val def = ShapeLib.get(sid)
            if (def != null) {
                l.shapeId = def.id
                l.shapeParams.putAll(ShapeLib.defaults(def))
                for ((name, pe) in props) {
                    val pd = def.params.firstOrNull { it.id == name } ?: continue
                    val a = anim(pe)
                    if (a.keys.size > 1) rep.note("animated shape parameters are not supported; first value used")
                    val v = nums(firstValue(a) ?: continue)
                    when (pd.kind) {
                        "point", "xyz" -> for (c in 0 until min(pd.comps, v.size)) l.shapeParams["$name.${axName(c)}"] = v[c]
                        else -> v.firstOrNull()?.let { l.shapeParams[name] = it }
                    }
                }
                refreshShape(l)
            } else {
                val pe = kids(el).firstOrNull { it.tagName == "path" }
                val box = pe?.let { pathBounds(it.getAttribute("d")) }
                makeRect(l, box?.get(0) ?: sizeV?.getOrNull(0) ?: 100f, box?.get(1) ?: sizeV?.getOrNull(1) ?: 100f)
                rep.note(if (pe != null) "custom path shapes are not supported; imported as a rectangle of the same bounds"
                         else "shape '${el.getAttribute("s")}' is not available in FlowX; imported as a rectangle")
            }
            fillColorOf(el)?.let { l.color = it }
        }
        applyTransform(l, tf, amW, amH, rep)
        addEffects(l, el, rep)
        return l
    }

    /** width and height of the points in an SVG-like path "M x y L x y ..."; null when it has no numbers */
    private fun pathBounds(d: String): FloatArray? {
        val n = Regex("-?\\d+(?:\\.\\d+)?").findAll(d).map { it.value.toFloat() }.toList()
        if (n.size < 4) return null
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < n.size) { minX = min(minX, n[i]); maxX = max(maxX, n[i]); minY = min(minY, n[i + 1]); maxY = max(maxY, n[i + 1]); i += 2 }
        return floatArrayOf(max(1f, maxX - minX), max(1f, maxY - minY))
    }

    private fun textLayer(el: Element, amW: Int, amH: Int, rep: Rep): Layer {
        val content = kids(el).firstOrNull { it.tagName == "content" }?.textContent ?: ""
        val l = baseLayer(el, "text", content.ifBlank { "Text" }.take(24))
        if (content.isEmpty()) rep.note("a text layer has no content; \"Text\" was used")
        l.text = content.ifEmpty { "Text" }
        l.textSize = el.getAttribute("size").toFloatOrNull() ?: 48f
        fillColorOf(el)?.let { l.textColor = it }
        val d = ContentArt.measureText(l.text, l.textSize)
        l.w = d[0]; l.h = d[1]
        rep.note("text: fonts, wrap width and alignment are not imported")
        applyTransform(l, kids(el).firstOrNull { it.tagName == "transform" }, amW, amH, rep)
        addEffects(l, el, rep)
        return l
    }

    // ---- media files ------------------------------------------------------------------------------

    private fun isImageFile(f: File): Boolean {
        val o = BitmapFactory.Options(); o.inJustDecodeBounds = true
        BitmapFactory.decodeFile(f.absolutePath, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    private const val MAX_COPY = 256L * 1024 * 1024

    private fun copyLimited(i: InputStream, dst: File) {
        dst.outputStream().use { o ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_COPY) throw IllegalStateException("file too large")
                o.write(buf, 0, n)
            }
        }
    }

    private fun copyFromZip(zip: ByteArray, filename: String, dst: File): Boolean {
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                if (e.name.substringAfterLast('/').equals(filename, ignoreCase = true)) { copyLimited(z, dst); return true }
            }
        }
        return false
    }

    /** returns the stored media file name inside the project, or null when the image could not be obtained */
    private fun copyMedia(ctx: Context, projectId: String, uri: String, filename: String, src: ByteArray): String? {
        val name = newId() + ".img"
        val dst = ProjectStore.mediaFile(ctx, projectId, name)
        var ok = false
        try {
            if (isZip(src)) ok = copyFromZip(src, filename, dst)
            if (!ok && uri.startsWith("content://")) {
                // works only if this app may read that MediaStore item; otherwise it throws and the layer becomes a placeholder
                ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { copyLimited(it, dst); ok = true }
            }
        } catch (_: Exception) { ok = false }
        if (ok && !isImageFile(dst)) ok = false
        if (!ok) dst.delete()
        return if (ok) name else null
    }

    /** fills placeholders from files the user picked (matched by file name); returns how many layers became real media layers */
    fun attach(ctx: Context, projectId: String, pending: List<AmPendingMedia>, picked: List<Pair<String, Uri>>): Int {
        val p = ProjectStore.load(ctx, projectId) ?: return 0
        var n = 0
        for (pm in pending) {
            val hit = picked.firstOrNull { it.first.equals(pm.filename, ignoreCase = true) } ?: continue
            val l = p.layers.firstOrNull { it.id == pm.layerId } ?: continue
            val name = newId() + ".img"
            val dst = ProjectStore.mediaFile(ctx, projectId, name)
            try { ctx.contentResolver.openInputStream(hit.second)?.use { copyLimited(it, dst) } } catch (_: Exception) { }
            if (!dst.exists() || !isImageFile(dst)) { dst.delete(); continue }
            l.type = "media"; l.media = name; l.shapeId = null; l.shapeParams.clear()
            l.name = pm.filename; l.w = pm.w; l.h = pm.h
            n++
        }
        if (n > 0) ProjectStore.save(ctx, p)
        return n
    }

    // ---- entry point ------------------------------------------------------------------------------

    /** Blocking (reads files, waits for the effect/shape libraries): call from a background thread. Saves the new project. */
    fun importProject(ctx: Context, bytes: ByteArray): AmImportResult {
        val root = parseXml(readXml(bytes))
        require(root.tagName == "scene") { "not an Alight Motion scene" }
        val amW = root.getAttribute("width").toIntOrNull() ?: throw IllegalArgumentException("scene has no width")
        val amH = root.getAttribute("height").toIntOrNull() ?: throw IllegalArgumentException("scene has no height")
        require(amW in 16..8192 && amH in 16..8192) { "unsupported scene size ${amW}x$amH" }

        val rep = Rep()
        val p = Project(newId(), root.getAttribute("title").ifBlank { "Alight Motion project" } + " (AM)")
        val g = gcd(amW, amH)
        p.aspW = amW / g; p.aspH = amH / g
        p.res = min(amW, amH)
        p.fps = (root.getAttribute("fps").toIntOrNull() ?: 30).coerceIn(1, 120)
        color(root.getAttribute("bgcolor"))?.let { p.bg = it }
        if (p.width() != amW || p.height() != amH)
            rep.note("canvas is ${p.width()}x${p.height()} in FlowX (AM: ${amW}x$amH); positions may be off by a pixel")

        val media = HashMap<String, AmMediaRef>()
        for (el in kids(root)) if (el.tagName == "media") {
            val uri = el.getAttribute("uri")
            media[uri] = AmMediaRef(uri, el.getAttribute("filename").ifBlank { el.getAttribute("title") })
        }

        val pending = ArrayList<AmPendingMedia>()
        for (el in kids(root)) when (el.tagName) {
            "media" -> { }
            "bookmark" -> el.getAttribute("t").toDoubleOrNull()?.let { p.beats.add(max(0L, it.roundToLong())) }
            "shape" -> p.layers.add(shapeLayer(ctx, el, p, amW, amH, media, bytes, pending, rep))
            "text" -> p.layers.add(textLayer(el, amW, amH, rep))
            else -> rep.note("<${el.tagName}> layers are not supported and were skipped")
        }
        val beats = p.beats.distinct().sorted()
        p.beats.clear(); p.beats.addAll(beats)

        if (p.layers.isEmpty()) throw IllegalArgumentException("the scene has no importable layers")
        val total = root.getAttribute("totalTime").toLongOrNull()
        if (total != null && total > p.durationMs) rep.note("AM scene length is $total ms, FlowX length follows the last layer (${p.durationMs} ms)")
        ProjectStore.save(ctx, p)
        return AmImportResult(p, rep.lines(), pending)
    }
}
