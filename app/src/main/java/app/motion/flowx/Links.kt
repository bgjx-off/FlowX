package app.motion.flowx

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** Parenting (null objects) and grouping math. Coordinates are project pixels, origin at canvas centre, y down. */
object Links {
    private val IDENTITY = Aff.translate(0.0, 0.0)

    fun find(p: Project, id: String?): Layer? = if (id == null) null else p.layers.firstOrNull { it.id == id }

    private fun safeInverse(a: Aff): Aff = if (abs(a.a * a.d - a.b * a.c) < 1e-9) IDENTITY else a.inverse()

    fun local(l: Layer, tMs: Long): Aff {
        val lt = (tMs - l.start).coerceAtLeast(0L)
        val sx = l.valueAt("scale", 100f, lt) / 100.0
        val sy = l.tracks["scaleY"]?.at(lt)?.div(100.0) ?: sx
        return Aff.translate(l.valueAt("x", 0f, lt).toDouble(), l.valueAt("y", 0f, lt).toDouble()) *
            Aff.rotate(l.valueAt("rot", 0f, lt).toDouble()) * Aff.scale(sx, sy)
    }

    fun world(p: Project, l: Layer, tMs: Long, depth: Int = 0): Aff = inherited(p, l, tMs, depth) * local(l, tMs)

    /** transform a layer receives from its parent and group; identity when it has neither */
    fun inherited(p: Project, l: Layer, tMs: Long, depth: Int = 0): Aff {
        if (depth > 32) return IDENTITY
        var d = IDENTITY
        val parent = find(p, l.parentId)
        if (parent != null) {
            val b = l.bind
            d = world(p, parent, tMs, depth + 1)
            if (b != null) d *= safeInverse(Aff(b[0], b[1], b[2], b[3], b[4], b[5]))
        }
        val group = find(p, l.groupId)
        // a parent inside the same group already carries the group's transform
        if (group != null && (parent == null || parent.groupId != l.groupId)) d = world(p, group, tMs, depth + 1) * d
        return d
    }

    /** true when [l] is [ancestorId] or hangs below it */
    fun dependsOn(p: Project, l: Layer, ancestorId: String, depth: Int = 0): Boolean {
        if (l.id == ancestorId) return true
        if (depth > 32) return true
        return listOfNotNull(find(p, l.parentId), find(p, l.groupId)).any { dependsOn(p, it, ancestorId, depth + 1) }
    }

    fun dependsOnGroup(p: Project, l: Layer, groupId: String): Boolean {
        var g = find(p, l.groupId); var n = 0
        while (g != null && n++ < 32) { if (g.id == groupId) return true; g = find(p, g.groupId) }
        return false
    }

    /** every group above [l] is visible and covers [tMs] */
    fun groupsShow(p: Project, l: Layer, tMs: Long): Boolean {
        var g = find(p, l.groupId); var n = 0
        while (g != null && n++ < 32) {
            if (!g.visible || tMs < g.start || tMs >= g.end) return false
            g = find(p, g.groupId)
        }
        return true
    }

    fun groupOpacity(p: Project, l: Layer, tMs: Long): Float {
        var g = find(p, l.groupId); var o = 1f; var n = 0
        while (g != null && n++ < 32) {
            o *= (g.valueAt("opacity", 100f, (tMs - g.start).coerceAtLeast(0L)) / 100f).coerceIn(0f, 1f)
            g = find(p, g.groupId)
        }
        return o
    }

    /** links without moving the child on the current frame; false if it would create a loop */
    fun link(p: Project, child: Layer, parent: Layer, tMs: Long): Boolean {
        if (dependsOn(p, parent, child.id)) return false
        if (child.parentId != null) unlink(p, child, tMs)
        var w = world(p, parent, tMs)
        val g = find(p, child.groupId)
        if (g != null && parent.groupId == child.groupId) w = safeInverse(world(p, g, tMs)) * w
        child.parentId = parent.id
        child.bind = doubleArrayOf(w.a, w.b, w.c, w.d, w.tx, w.ty)
        return true
    }

    /** removes the parent and bakes its current offset into the child, so the child stays where it is */
    fun unlink(p: Project, child: Layer, tMs: Long) {
        if (child.parentId == null) return
        val before = inherited(p, child, tMs)
        child.parentId = null; child.bind = null
        bake(child, safeInverse(inherited(p, child, tMs)) * before)
    }

    /** folds [m] into the layer's own position, rotation and scale (every keyframe) */
    fun bake(l: Layer, m: Aff) {
        val rot = Math.toDegrees(atan2(m.b, m.a)).toFloat()
        val kx = hypot(m.a, m.b).toFloat()
        var ky = hypot(m.c, m.d).toFloat()
        if (m.a * m.d - m.b * m.c < 0) ky = -ky
        val x = l.track("x", 0f); val y = l.track("y", 0f)
        val times = (x.keys + y.keys).map { it.t }.distinct().sorted()
        fun ease(t: Long) = (x.keys.firstOrNull { it.t == t } ?: y.keys.firstOrNull { it.t == t })!!.ease.copyOf()
        val nx = times.map { Keyframe(it, m.mapX(x.at(it).toDouble(), y.at(it).toDouble()).toFloat(), ease(it)) }
        val ny = times.map { Keyframe(it, m.mapY(x.at(it).toDouble(), y.at(it).toDouble()).toFloat(), ease(it)) }
        val bx = m.mapX(x.base.toDouble(), y.base.toDouble()).toFloat()
        val by = m.mapY(x.base.toDouble(), y.base.toDouble()).toFloat()
        x.base = bx; y.base = by
        x.keys.clear(); x.keys.addAll(nx); y.keys.clear(); y.keys.addAll(ny)
        fun map(t: Track, f: (Float) -> Float) { t.base = f(t.base); for (k in t.keys) k.v = f(k.v) }
        map(l.track("rot", 0f)) { it + rot }
        map(l.track("scale", 100f)) { it * kx }
        val sy = l.tracks["scaleY"]
        if (sy != null) map(sy) { it * ky }
        else if (abs(ky - kx) > 1e-4f) {
            val s = l.track("scale", 100f)
            val t = Track(s.base * ky / kx)
            for (k in s.keys) t.keys.add(Keyframe(k.t, k.v * ky / kx, k.ease.copyOf()))
            l.tracks["scaleY"] = t; l.scaleLinked = false
        }
    }
}
