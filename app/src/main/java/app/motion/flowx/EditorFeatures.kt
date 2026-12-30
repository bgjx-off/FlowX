package app.motion.flowx

import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/** In-memory clipboard, shared between projects while the app is running. */
object Clipboard {
    var layers: String? = null
    var projectId = ""
    var title = ""
    var effects: List<FxCopy> = emptyList()
    var ease: FloatArray? = null
}

class FxCopy(val defId: String, val enabled: Boolean, val name: String?, val colors: Map<String, Int>, val tracks: Map<String, Track>)

private fun copyTrack(t: Track) = Track(t.base).also { n -> for (k in t.keys) n.keys.add(Keyframe(k.t, k.v, k.ease.copyOf())) }

// ---------------------------------------------------------------- popup menus

private class MenuItem(val text: String, val icon: Int, val enabled: Boolean = true, val accent: Boolean = false, val act: () -> Unit)

private fun EditorActivity.popup(anchor: View, header: String?, quick: List<MenuItem>, items: List<MenuItem>) {
    val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(Kf.CARD, 14f, Kf.STROKE); setPadding(dp(8), dp(8), dp(8), dp(8)) }
    var win: PopupWindow? = null
    fun tint(i: MenuItem) = if (!i.enabled) Kf.STROKE else if (i.accent) Kf.ACCENT else Kf.TEXT
    fun bind(v: View, i: MenuItem) { if (i.enabled) v.setOnClickListener { win?.dismiss(); i.act() } }
    if (header != null) card.addView(label(this, header, 11f, Kf.MUTED).apply { setSingleLine(true); setPadding(dp(6), dp(2), dp(6), dp(8)) })
    if (quick.isNotEmpty()) {
        val row = LinearLayout(this)
        for (i in quick) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(6), 0, dp(8)) }
            cell.addView(IconView(this, i.icon, tint(i)), lp(dp(22), dp(22)))
            cell.addView(label(this, i.text, 10f, tint(i)).apply { setSingleLine(true) }, lp(-2, -2).apply { topMargin = dp(4) })
            bind(cell, i)
            row.addView(cell, lp(0, -2, 1f))
        }
        card.addView(row)
    }
    for (i in items) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(11), dp(8), dp(11)) }
        row.addView(IconView(this, i.icon, tint(i)), lp(dp(20), dp(20)))
        row.addView(label(this, i.text, 14f, tint(i), true).apply { setSingleLine(true) }, lp(0, -2, 1f).apply { leftMargin = dp(12) })
        bind(row, i)
        card.addView(row)
    }
    val scroll = ScrollView(this).apply { addView(card) }
    val width = dp(if (quick.isEmpty()) 230 else 300)
    win = PopupWindow(scroll, width, -2, true).apply {
        setBackgroundDrawable(ColorDrawable(0))
        isOutsideTouchable = true
        elevation = dpf(8f)
    }
    // open below the button when there is room, otherwise above it: never off the screen
    val screen = android.graphics.Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
    val at = IntArray(2).also { anchor.getLocationOnScreen(it) }
    scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    val height = minOf(scroll.measuredHeight, screen.height() - dp(16))
    val below = screen.bottom - (at[1] + anchor.height) - dp(8)
    val y = if (height <= below) at[1] + anchor.height else max(screen.top + dp(8), at[1] - height)
    val x = (at[0] + anchor.width - width).coerceIn(screen.left + dp(8), max(screen.left + dp(8), screen.right - width - dp(8)))
    win.height = height
    win.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
}

/** menu of the layers button beside undo/redo */
fun EditorActivity.showLayersMenu(anchor: View) {
    val chosen = chosenLayers()
    val has = chosen.isNotEmpty()
    val canPaste = Clipboard.layers != null
    val quick = listOf(
        MenuItem("Copy", Ic.COPY, has) { copyLayers(chosen); toast(this, "${chosen.size} layer(s) copied") },
        MenuItem("Paste", Ic.PASTE, canPaste) { pasteLayers(keepTime = false) },
        MenuItem("Properties", Ic.ADJUST, has && canPaste) { showPasteProperties() },
        MenuItem("Duplicate", Ic.PLUS, has) {
            val saved = Clipboard.layers; val id = Clipboard.projectId; val title = Clipboard.title
            copyLayers(chosen); pasteLayers(keepTime = true)
            Clipboard.layers = saved; Clipboard.projectId = id; Clipboard.title = title
        })
    val group = if (chosen.size == 1 && chosen[0].type == "group") MenuItem("Ungroup", Ic.FOLDER) { ungroup(chosen[0]) }
        else MenuItem("Group Layers", Ic.FOLDER, has) { groupLayers(chosen) }
    popup(anchor, "Clipboard · ${Clipboard.title}", quick, listOf(
        MenuItem("Select All Layers", Ic.GRID_VIEW, project.layers.isNotEmpty()) { selectAllLayers() },
        MenuItem(if (eyePick) "Done Selecting" else "Select Multiple Layers", Ic.CHECK, project.layers.isNotEmpty(), eyePick) {
            if (eyePick) select(null) else {
                val first = sel() ?: project.layers.last()
                togglePick(first)
            }
        },
        group,
        MenuItem("Show All Keyframes", Ic.DIAMOND, true, timeline.showAllKeys) { timeline.showAllKeys = !timeline.showAllKeys }))
}

private fun EditorActivity.chosenLayers(): List<Layer> = if (eyePick) picks() else listOfNotNull(sel())

private fun EditorActivity.selectAllLayers() {
    if (project.layers.isEmpty()) return
    if (!eyePick) togglePick(project.layers.last())
    multi.addAll(project.layers.map { it.id })
    showPicks()
}

// ---------------------------------------------------------------- clipboard

/** [chosen] plus the members of any chosen group, in stacking order */
private fun EditorActivity.withMembers(chosen: List<Layer>): List<Layer> =
    project.layers.filter { l -> chosen.any { it === l || Links.dependsOnGroup(project, l, it.id) } }

fun EditorActivity.copyLayers(chosen: List<Layer>) {
    if (chosen.isEmpty()) return
    val t = Project(project.id, "clipboard")
    t.layers.addAll(withMembers(chosen))
    Clipboard.layers = t.toJson().toString()
    Clipboard.projectId = project.id
    Clipboard.title = if (chosen.size == 1) chosen[0].name else "${chosen.size} layers"
}

private fun clipboardLayers(): List<Layer> =
    Clipboard.layers?.let { projectFromJson(JSONObject(it)).layers } ?: emptyList()

/** [keepTime] true keeps the original timing (duplicate); false starts the earliest layer at the playhead */
fun EditorActivity.pasteLayers(keepTime: Boolean) {
    val json = Clipboard.layers ?: return
    val o = JSONObject(json)
    val arr = o.getJSONArray("layers")
    val ids = HashMap<String, String>()
    for (i in 0 until arr.length()) ids[arr.getJSONObject(i).getString("id")] = newId()
    val here = project.layers.map { it.id }.toSet()
    for (i in 0 until arr.length()) {
        val lo = arr.getJSONObject(i)
        lo.put("id", ids.getValue(lo.getString("id")))
        for (key in listOf("parent", "group")) if (lo.has(key)) {
            val old = lo.getString(key)
            val mapped = ids[old] ?: old.takeIf { it in here }
            if (mapped == null) { lo.remove(key); if (key == "parent") lo.remove("bind") } else lo.put(key, mapped)
        }
    }
    val added = projectFromJson(o).layers
    if (added.isEmpty()) return
    if (Clipboard.projectId != project.id) for (l in added) {
        val name = l.media ?: continue
        val src = ProjectStore.mediaFile(this, Clipboard.projectId, name)
        val dst = ProjectStore.mediaFile(this, project.id, name)
        if (dst.exists()) continue
        if (!src.exists()) { toast(this, "Media of ${l.name} is no longer available"); return }
        src.copyTo(dst)
    }
    pushUndo()
    if (!keepTime) {
        val shift = snapFrame(timeMs) - added.minOf { it.start }
        for (l in added) { l.start += shift; l.end += shift }
    }
    project.layers.addAll(added)
    select(added.last().id)
    timeline.invalidate()
    renderNow()
}

private fun EditorActivity.showPasteProperties() {
    val source = clipboardLayers().firstOrNull() ?: return
    val targets = chosenLayers()
    if (targets.isEmpty()) return
    val names = listOf("Position", "Scale", "Rotation", "Opacity", "Effects", "Blending", "Text Style")
    val on = BooleanArray(names.size) { it < 5 }
    var replace = false
    var animated = true
    val card = dialogCard(this)
    card.addView(label(this, "Paste properties from ${source.name}", 16f, Kf.ACCENT, true).apply { setSingleLine(true) })
    var row: LinearLayout? = null
    names.forEachIndexed { i, name ->
        if (i % 4 == 0) row = LinearLayout(this).also { card.addView(it, matchWrap().apply { topMargin = dp(8) }) }
        val chip = label(this, name, 12f, Kf.TEXT, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(16)) }
        fun paint() { chip.background = rounded(Kf.CARD2, 12f, if (on[i]) Kf.ACCENT else Kf.STROKE, 1.6f); chip.setTextColor(if (on[i]) Kf.ACCENT else Kf.MUTED) }
        paint()
        chip.setOnClickListener { on[i] = !on[i]; paint() }
        row!!.addView(chip, lp(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
    }
    for (i in names.size until 8) row!!.addView(View(this), lp(0, 1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
    card.addView(ChipRow(this, listOf("Add effects", "Replace effects"), 0) { replace = it == 1 }, matchWrap().apply { topMargin = dp(12) })
    card.addView(ChipRow(this, listOf("Animated", "Static"), 0) { animated = it == 0 }, matchWrap().apply { topMargin = dp(8) })
    var dlg: KfDialog? = null
    card.addView(kfButton(this, "Paste").apply {
        setOnClickListener {
            pushUndo()
            for (l in targets) {
                fun take(key: String) {
                    val s = source.tracks[key]
                    if (s == null) l.tracks.remove(key) else l.tracks[key] = if (animated) copyTrack(s) else Track(s.at(0L))
                }
                if (on[0]) { take("x"); take("y") }
                if (on[1]) { take("scale"); take("scaleY"); l.scaleLinked = source.scaleLinked }
                if (on[2]) take("rot")
                if (on[3]) take("opacity")
                if (on[4] && l.type != "null" && l.type != "group") {
                    if (replace) { l.effects.clear(); l.tracks.keys.removeAll { it.startsWith("fx.") } }
                    pasteEffects(l, source.effects.map { effectCopy(source, it) }, animated)
                }
                if (on[5]) l.blend = source.blend
                if (on[6] && l.type == "text" && source.type == "text") {
                    l.textSize = source.textSize; l.textColor = source.textColor
                    val d = ContentArt.measureText(l.text, l.textSize); l.w = d[0]; l.h = d[1]
                }
            }
            dlg?.close()
            if (tab >= 0) rebuildContent(false)
            timeline.invalidate(); renderNow()
        }
    }, matchWrap().apply { topMargin = dp(14) })
    dlg = KfDialog(this, card, true).also { it.show() }
}

// ---------------------------------------------------------------- effects

private fun effectCopy(l: Layer, e: EffectInst): FxCopy {
    val prefix = "fx.${e.uid}."
    return FxCopy(e.defId, e.enabled, e.name, HashMap(e.colors),
        l.tracks.filterKeys { it.startsWith(prefix) }.entries.associate { it.key.removePrefix(prefix) to copyTrack(it.value) })
}

private fun pasteEffects(l: Layer, copies: List<FxCopy>, animated: Boolean = true, at: Int = l.effects.size) {
    var index = at
    for (c in copies) {
        val e = EffectInst(newId().take(5), c.defId)
        e.enabled = c.enabled; e.name = c.name; e.colors.putAll(c.colors)
        for ((k, t) in c.tracks) l.tracks["fx.${e.uid}.$k"] = if (animated) copyTrack(t) else Track(t.at(0L))
        l.effects.add(index++, e)
    }
}

private fun EditorActivity.afterEffectChange() {
    rebuildContent(false); timeline.invalidate(); renderNow()
}

fun EditorActivity.showEffectMenu(anchor: View, l: Layer, e: EffectInst) {
    val i = l.effects.indexOf(e)
    fun move(d: Int) { pushUndo(); l.effects.removeAt(i); l.effects.add(i + d, e); afterEffectChange() }
    popup(anchor, null, emptyList(), listOf(
        MenuItem("Duplicate Effect", Ic.PLUS) { pushUndo(); pasteEffects(l, listOf(effectCopy(l, e)), at = i + 1); afterEffectChange() },
        MenuItem("Copy Effect", Ic.COPY) { Clipboard.effects = listOf(effectCopy(l, e)); toast(this, "Effect copied") },
        MenuItem("Rename Effect", Ic.EDIT) { renameEffect(e) },
        MenuItem("Move Up", Ic.CHEV_UP, i > 0) { move(-1) },
        MenuItem("Move Down", Ic.CHEV_DOWN, i < l.effects.size - 1) { move(1) },
        MenuItem("Delete Effect", Ic.TRASH) { deleteEffect(l, e) }))
}

private fun EditorActivity.deleteEffect(l: Layer, e: EffectInst) {
    pushUndo(); l.effects.remove(e)
    val prefix = "fx.${e.uid}."; l.tracks.keys.removeAll { it.startsWith(prefix) }
    expandedFx.remove(e.uid)
    if (keyScope == "fx.${e.uid}") setScope(fxScopeFor(l))
    rebuildContent(false); timeline.invalidate(); renderNow()
}

private fun EditorActivity.renameEffect(e: EffectInst) {
    val card = dialogCard(this)
    card.addView(label(this, "Rename Effect", 18f, Kf.ACCENT, true))
    val et = EditText(this).apply {
        setText(e.name ?: EffectLib.get(e.defId)?.name ?: e.defId); setTextColor(Kf.TEXT); setSingleLine(true); selectAll()
        background = rounded(Kf.CARD2, 14f, Kf.ACCENT, 1.5f); setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    card.addView(et, matchWrap().apply { topMargin = dp(12) })
    var dlg: KfDialog? = null
    card.addView(kfButton(this, "Save").apply {
        setOnClickListener {
            pushUndo(); e.name = et.text.toString().trim().ifEmpty { null }
            dlg?.close(); afterEffectChange()
        }
    }, matchWrap().apply { topMargin = dp(14) })
    dlg = KfDialog(this, card).also { it.show() }
}

// ---------------------------------------------------------------- linking and groups

/** converts a drag on the canvas into the layer's own coordinate space */
fun EditorActivity.toLocalDelta(l: Layer, dx: Float, dy: Float): Pair<Float, Float> {
    val m = Links.inherited(project, l, timeMs)
    val det = m.a * m.d - m.b * m.c
    if (abs(det) < 1e-9) return dx to dy
    return ((m.d * dx - m.c * dy) / det).toFloat() to ((m.a * dy - m.b * dx) / det).toFloat()
}

internal fun typeIcon(t: String) = when (t) {
    "null" -> Ic.NULL; "group" -> Ic.FOLDER; "text" -> Ic.TEXT; "media", "video" -> Ic.MEDIA
    "shape" -> Ic.SHAPE; "adjust" -> Ic.ADJUST; else -> Ic.SOLID
}

fun EditorActivity.showLinkMenu(anchor: View) {
    val l = sel() ?: return
    fun done() { refreshTop(); timeline.invalidate(); renderNow() }
    val items = ArrayList<MenuItem>()
    items.add(MenuItem("None", Ic.CLOSE, true, l.parentId == null) {
        if (l.parentId != null) { pushUndo(); Links.unlink(project, l, timeMs); done() }
    })
    for (o in project.layers.asReversed()) {
        if (o === l || o.type == "audio") continue
        items.add(MenuItem(o.name, typeIcon(o.type), !Links.dependsOn(project, o, l.id), l.parentId == o.id) {
            pushUndo(); Links.link(project, l, o, timeMs); done()
        })
    }
    if (l.type == "null") items.add(1, MenuItem("Connect All Unlinked Layers", Ic.LINK) {
        pushUndo()
        var n = 0
        for (o in project.layers) {
            if (o === l || o.type == "audio" || o.parentId != null) continue
            if (Links.link(project, o, l, timeMs)) n++
        }
        toast(this, "Linked $n layer(s) to ${l.name}")
        done()
    })
    popup(anchor, "Link ${l.name} to", emptyList(), items)
}

/** removes [chosen] (and group members); layers linked to a removed parent stay where they are */
fun EditorActivity.removeLayers(chosen: List<Layer>) {
    val gone = withMembers(chosen)
    val ids = gone.map { it.id }.toSet()
    for (l in project.layers) if (l.id !in ids && l.parentId in ids) Links.unlink(project, l, timeMs)
    project.layers.removeAll(gone)
}

fun EditorActivity.groupLayers(chosen: List<Layer>) {
    // members of a chosen group travel with it
    val top = chosen.filter { l -> chosen.none { it !== l && Links.dependsOnGroup(project, l, it.id) } }
    if (top.isEmpty()) { toast(this, "Select a layer to group first"); return }
    pushUndo()
    val block = withMembers(top)
    val g = Layer(newId(), "group", "Group ${project.layers.count { it.type == "group" } + 1}")
    g.start = top.minOf { it.start }; g.end = top.maxOf { it.end }
    g.groupId = top.map { it.groupId }.distinct().singleOrNull()
    g.collapsed = true
    centreGroup(g, top)
    for (l in top) l.groupId = g.id
    val at = project.layers.indexOf(block.last()) + 1 - block.size
    project.layers.removeAll(block)
    project.layers.addAll(at.coerceIn(0, project.layers.size), block + g)
    select(g.id)
    timeline.invalidate(); renderNow()
    toast(this, "Group created for ${top.size} layer${if (top.size == 1) "" else "s"}")
}

/** puts the group's pivot in the middle of its members, so scaling and rotating it turns about the content.
 *  Skipped when a member follows a layer outside the group, where shifting would move it. */
private fun EditorActivity.centreGroup(g: Layer, top: List<Layer>) {
    val ids = top.map { it.id }.toSet()
    if (top.any { it.parentId != null && it.parentId !in ids }) return
    val members = withMembers(top).map { it.id }.toSet()
    val sc = scene(timeMs)
    val pw = project.width().toFloat(); val ph = project.height().toFloat()
    val inh = Links.inherited(project, g, timeMs)
    if (abs(inh.a * inh.d - inh.b * inh.c) < 1e-9) return
    val inv = inh.inverse()
    val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
    for (s in sc.layers + sc.guides) {
        if (s.key !in members || s.type == "group") continue
        val q = Geo.corners(Geo.layerPx(s, pw, ph, 1f), 1f)
        for (i in 0 until 4) {
            val x = q[i * 2] - pw / 2.0; val y = q[i * 2 + 1] - ph / 2.0
            xs.add(inv.mapX(x, y)); ys.add(inv.mapY(x, y))
        }
    }
    if (xs.isEmpty()) return
    val cx = (xs.minOf { it } + xs.maxOf { it }) / 2.0
    val cy = (ys.minOf { it } + ys.maxOf { it }) / 2.0
    val back = Aff.translate(-cx, -cy)
    for (l in top) {
        Links.bake(l, back)
        val b = l.bind
        if (l.parentId != null && b != null) { b[4] -= cx; b[5] -= cy }
    }
    g.track("x", 0f).base = cx.toFloat()
    g.track("y", 0f).base = cy.toFloat()
}

fun EditorActivity.ungroup(g: Layer) {
    pushUndo()
    val animated = g.tracks.values.any { it.keys.isNotEmpty() }
    val own = Links.local(g, timeMs)
    val members = project.layers.filter { it.groupId == g.id }
    // a member that follows a layer outside the group is unlinked, moved, then linked again
    val outside = members.mapNotNull { l ->
        val p = Links.find(project, l.parentId)
        if (p == null || p.groupId == g.id || p === g) null else l to p
    }
    for ((l, _) in outside) Links.unlink(project, l, timeMs)
    for (l in members) {
        l.groupId = g.groupId
        if (l.parentId == null) Links.bake(l, own)
    }
    for ((l, p) in outside) Links.link(project, l, p, timeMs)
    for (l in project.layers) if (l.parentId == g.id) Links.unlink(project, l, timeMs)
    project.layers.remove(g)
    select(null)
    updateCutBar(); timeline.invalidate(); renderNow()
    if (animated) toast(this, "Group animation was applied as the current frame only")
}

fun EditorActivity.toggleGroup(g: Layer) {
    g.collapsed = !g.collapsed
    panelKey = "?"
    refreshPanel(); timeline.invalidate(); scheduleSave()
}

// ---------------------------------------------------------------- tool panel rail

fun EditorActivity.activate(key: String) {
    activeKey = key
    sel()?.let { setScope(it.scopeOf(key)) }
    for (b in bindings) b()
}

/** adds or removes keyframes at the playhead for the highlighted property (position and scale move as pairs) */
private fun EditorActivity.toggleActiveKey(l: Layer) {
    if (builtRows.isEmpty()) { toast(this, "Open an effect or a property first"); return }
    val keys = when {
        activeKey == "x" || activeKey == "y" -> listOf("x" to 0f, "y" to 0f)
        (activeKey == "scale" || activeKey == "scaleY") && !l.scaleLinked -> listOf("scale" to 100f, "scaleY" to 100f)
        else -> listOf(activeKey to (builtRows[activeKey] ?: return))
    }
    pushUndo()
    setScope(l.scopeOf(activeKey))
    val t = lt(l)
    val remove = keys.any { l.tracks[it.first]?.keyAt(t, tol()) != null }
    for ((key, def) in keys) {
        val tr = l.track(key, def)
        val k = tr.keyAt(t, tol())
        if (remove) { if (k != null) { if (tr.keys.size == 1) tr.base = k.v; tr.keys.remove(k) } }
        else if (k == null) { val v = tr.at(t); if (tr.keys.isEmpty()) tr.base = v; tr.keys.add(Keyframe(t, v)); tr.keys.sortBy { it.t } }
    }
    if (selKey >= 0 && scopeTracks(l).none { it.keyAt(selKey, tol()) != null }) { selKey = -1L; timeline.selKey = -1L }
    for (b in bindings) b()
    timeline.invalidate(); renderNow()
}

private fun EditorActivity.openGraph(l: Layer) {
    if (builtRows.isNotEmpty()) setScope(l.scopeOf(activeKey))
    val times = scopeKeyTimes(l)
    if (times.size < 2) { toast(this, "Add two keyframes first"); return }
    var seg = times[0]
    for (i in 0 until times.size - 1) if (lt(l) >= times[i]) seg = times[i]
    selKey = seg; tab = EditorActivity.TAB_EASE
    refreshPanel()
}

private fun EditorActivity.setSegmentEase(l: Layer, e: FloatArray) {
    pushUndo(); applyEase(l, e); rebuildContent(false)
}

/** tool panel: a fixed rail on the left (close, keyframe, graph, more) beside the scrolling content */
fun EditorActivity.buildProps(l: Layer): View {
    val row = LinearLayout(this)
    val rail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setBackgroundColor(Kf.BG) }
    fun button(icon: Int, tint: Int = Kf.TEXT, act: (View) -> Unit): IconView {
        val ease = tab == EditorActivity.TAB_EASE
        val b = iconBtn(this, icon, 44, if (ease) 7 else 11, tint)
        b.setOnClickListener { act(it) }
        // the graph editor has six buttons: share the panel height so none is pushed off screen
        b.background = rounded(0xFF1A2347.toInt(), 12f, 0xFF2C3868.toInt())
        rail.addView(b, (if (ease) lp(dp(38), 0, 1f) else lp(dp(38), dp(38))).apply { topMargin = dp(if (ease) 2 else 5); bottomMargin = if (ease) 0 else dp(1) })
        return b
    }
    button(Ic.CLOSE, Kf.MUTED) { tab = -1; selKey = -1L; timeline.selKey = -1L; refreshPanel() }
    if (tab == EditorActivity.TAB_EASE) {
        button(Ic.SWAP) {
            val e = easeEditor?.ease ?: return@button
            setSegmentEase(l, floatArrayOf(1f - e[2], 1f - e[3], 1f - e[0], 1f - e[1]))
        }
        button(Ic.COPY) { Clipboard.ease = easeEditor?.ease?.copyOf(); toast(this, "Curve copied") }
        button(Ic.PASTE) { Clipboard.ease?.let { setSegmentEase(l, it.copyOf()) } ?: toast(this, "No curve copied yet") }
        button(Ic.RESET) { setSegmentEase(l, Ease.LINEAR.copyOf()) }
        button(Ic.TRASH, Kf.DANGER) {
            pushUndo()
            for (t in scopeTracks(l)) { val k = t.keyAt(selKey, tol()); if (k != null) { if (t.keys.size == 1) t.base = k.v; t.keys.remove(k) } }
            selKey = -1L; timeline.selKey = -1L; tab = EditorActivity.TAB_ATTR
            refreshPanel(); timeline.invalidate(); renderNow()
        }
    } else {
        val keyed = tab == EditorActivity.TAB_ATTR || tab == EditorActivity.TAB_FX || tab == EditorActivity.TAB_BLEND
        if (keyed) {
            button(Ic.DIAMOND, Kf.ACCENT) { toggleActiveKey(l) }
            button(Ic.GRAPH, Kf.ACCENT) { openGraph(l) }
        }
        rail.addView(View(this), lp(1, 0, 1f))
        button(Ic.DOTS, Kf.MUTED) { v ->
            if (tab == EditorActivity.TAB_FX) popup(v, null, emptyList(), listOf(
                MenuItem("Copy All Effects", Ic.COPY, l.effects.isNotEmpty()) {
                    Clipboard.effects = l.effects.map { effectCopy(l, it) }; toast(this, "${l.effects.size} effect(s) copied")
                },
                MenuItem("Paste Effect", Ic.PASTE, Clipboard.effects.isNotEmpty()) {
                    pushUndo(); pasteEffects(l, Clipboard.effects); afterEffectChange()
                }))
            else showLayerMenu(v)
        }
    }
    row.addView(rail, lp(dp(46), -1))
    row.addView(View(this).apply { setBackgroundColor(Kf.STROKE) }, lp(dp(1), -1))
    val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
    val host = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(24)) }
    sv.addView(host)
    contentScroll = sv; contentHost = host
    row.addView(sv, lp(0, -1, 1f))
    return row
}
