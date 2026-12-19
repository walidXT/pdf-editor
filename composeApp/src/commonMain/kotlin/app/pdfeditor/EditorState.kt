package app.pdfeditor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Tool { SELECT, TEXT, PEN, HIGHLIGHT, ERASE, RECT, ELLIPSE, LINE, ARROW }
val DRAW_TOOLS = setOf(Tool.PEN, Tool.HIGHLIGHT, Tool.ERASE, Tool.RECT, Tool.ELLIPSE, Tool.LINE, Tool.ARROW)

class ToolCfg(val stroke: Rgb = Rgb(0.88f, 0.11f, 0.28f), val fill: Rgb = Rgb(1f, 0.9f, 0.3f), val fillOn: Boolean = false, val hl: Rgb = Rgb(1f, 0.9f, 0.2f), val sw: Float = 2f) {
    fun copy(stroke: Rgb = this.stroke, fill: Rgb = this.fill, fillOn: Boolean = this.fillOn, hl: Rgb = this.hl, sw: Float = this.sw) = ToolCfg(stroke, fill, fillOn, hl, sw)
}

class TextDialogReq(val page: Int, val run: TextRun?, val obj: TextObj?, val atX: Float, val atY: Float, val init: TextDialogInit)

class EditorState(private val scope: CoroutineScope) {
    private val engine: PdfEngine by lazy { createEngine() }

    var doc: PdfDocument? by mutableStateOf(null); private set
    var docVersion by mutableIntStateOf(0); private set
    var fileName by mutableStateOf("document.pdf"); private set
    var pages by mutableStateOf<List<PageInfo>>(emptyList()); private set
    var objs by mutableStateOf<Map<String, Obj>>(emptyMap()); private set
    var tool by mutableStateOf(Tool.SELECT); private set
    var sel by mutableStateOf<String?>(null); private set
    var zoom by mutableStateOf(1f)
    var cfg by mutableStateOf(ToolCfg())
    var flatten by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var dialog by mutableStateOf<TextDialogReq?>(null)
    var passwordAsk by mutableStateOf<((String?) -> Unit)?>(null)
    var menuOpen by mutableStateOf(false)
    var currentPage by mutableIntStateOf(0)

    val bitmaps = mutableStateMapOf<Int, ImageBitmap>()
    val runs = mutableStateMapOf<Int, List<TextRun>>()
    val fields = mutableStateMapOf<Int, List<FormField>>()
    /** Values typed into form fields, by field name. */
    val formValues = mutableStateMapOf<String, String>()
    var fieldAsk by mutableStateOf<FormField?>(null)
    val images = HashMap<String, ImageData>()
    val previews = mutableStateMapOf<String, ImageBitmap>()
    /** set by the UI so gestures can scroll the page list (two-finger pan while drawing) */
    var panBy: (Float, Float) -> Unit = { _, _ -> }

    private var undoStack = ArrayList<Map<String, Obj>>()
    private var nextId = 0
    private var lastUndoMs = 0L
    private var rawBytes: ByteArray? = null
    private var password: String? = null
    fun newId() = "o${++nextId}"

    fun toast(msg: String) { message = msg }

    // ---------------- open ----------------
    fun openFile(bytes: ByteArray, name: String) = scope.launch {
        busy = true
        try {
            var pw: String? = null
            while (true) {
                try { load(engine.open(bytes, pw), bytes); break }
                catch (e: PasswordRequired) {
                    pw = askPassword(e.wrong) ?: return@launch
                }
            }
            password = pw
            fileName = name; formValues.clear(); objs = emptyMap(); undoStack.clear(); sel = null; zoom = 1f; images.clear(); previews.clear(); chooseTool(Tool.SELECT)
        } catch (e: Throwable) { toast("Could not open PDF: ${e.message ?: e}") } finally { busy = false }
    }

    private suspend fun askPassword(wrong: Boolean): String? {
        val msg = if (wrong) "Wrong password. Try again:" else "This PDF is password protected. Enter the password:"
        if (usesNativeTextDialog) return nativePrompt(msg)
        val d = kotlinx.coroutines.CompletableDeferred<String?>()
        passwordAsk = { d.complete(it) }
        return d.await().also { passwordAsk = null }
    }

    private suspend fun load(d: PdfDocument, bytes: ByteArray?) {
        val infos = (0 until d.pageCount).map { d.pageInfo(it) }
        doc?.close()
        bitmaps.clear(); runs.clear(); fields.clear()
        doc = d; pages = infos; rawBytes = bytes; docVersion++
    }

    // ---------------- undo ----------------
    private fun pushUndo() { undoStack.add(objs); if (undoStack.size > 80) undoStack.removeAt(0); lastUndoMs = now() }
    private fun pushUndoSoon() { if (now() - lastUndoMs > 800) pushUndo(); lastUndoMs = now() }
    private fun now() = currentTimeMillis()
    fun undo() { val s = undoStack.removeLastOrNull() ?: return toast("Nothing to undo"); objs = s; if (sel != null && sel !in objs) sel = null }
    val canUndo get() = undoStack.isNotEmpty()

    // ---------------- objects ----------------
    private fun put(o: Obj) { objs = LinkedHashMap(objs).also { it[o.id] = o } }
    fun add(o: Obj, select: Boolean = true) { pushUndo(); put(o); if (select) sel = o.id }
    fun remove(id: String) { pushUndo(); objs = LinkedHashMap(objs).also { it.remove(id) }; if (sel == id) sel = null }
    fun selected(): Obj? = sel?.let { objs[it] }

    /** Call once when a drag starts, then [replaceLive] while dragging. */
    fun beginChange() = pushUndo()
    fun cancelChange() { undoStack.removeLastOrNull() }
    fun replaceLive(o: Obj) = put(o)
    fun updateSelected(f: (Obj) -> Obj) { val o = selected() ?: return; pushUndoSoon(); put(f(o)) }

    fun select(id: String?) { sel = id }
    fun chooseTool(t: Tool) { tool = t; if (t != Tool.SELECT) sel = null }

    // ---------------- props ----------------
    fun setStroke(c: Rgb) { val o = selected(); if (o == null) cfg = cfg.copy(stroke = c) else updateSelected { when (it) {
        is TextObj -> it.copy(color = c); is LineObj -> it.copy(color = c); is InkObj -> it.copy(color = c)
        is ShapeObj -> if (it.stroke != null) it.copy(stroke = c) else it; else -> it } } }
    fun setFill(c: Rgb) { val o = selected()
        if (o == null) { cfg = if (tool == Tool.HIGHLIGHT) cfg.copy(hl = c) else cfg.copy(fill = c, fillOn = true) }
        else updateSelected { if (it is ShapeObj) it.copy(fill = c) else it } }
    fun setFillOn(on: Boolean) { val o = selected()
        if (o == null) cfg = cfg.copy(fillOn = on)
        else updateSelected { if (it is ShapeObj) it.copy(fill = if (on) (it.fill ?: cfg.fill) else null, stroke = it.stroke ?: if (!on) cfg.stroke else null) else it } }
    fun setWidth(w: Float) { val o = selected(); if (o == null) cfg = cfg.copy(sw = w) else updateSelected { when (it) {
        is ShapeObj -> it.copy(sw = w); is LineObj -> it.copy(sw = w); is InkObj -> it.copy(sw = w); else -> it } } }

    // ---------------- taps / text editing ----------------
    fun onTap(page: Int, x: Float, y: Float, tol: Float) {
        val top = objs.values.lastOrNull { it.page == page && hit(it, x, y, tol) }
        if (top != null) { if (top is TextObj) editText(top, null) else select(top.id); return }
        val field = fields[page]?.firstOrNull { it.contains(x, y, tol / 4) }
        if (field != null) { editField(field); return }
        val run = runs[page]?.firstOrNull { it.id !in objs && runBounds(it).contains(x, y, tol / 3) }
        if (run != null) { editText(null, run); return }
        if (tool == Tool.TEXT) newText(page, x, y) else select(null)
    }

    fun valueOf(f: FormField) = formValues[f.name] ?: f.value

    fun editField(f: FormField) {
        when (f.kind) {
            FIELD_CHECK -> setField(f, if (valueOf(f) == "true") "false" else "true")
            FIELD_TEXT -> if (usesNativeTextDialog) scope.launch { nativePrompt("Fill in: ${f.name}", valueOf(f))?.let { setField(f, it) } } else fieldAsk = f
            else -> fieldAsk = f
        }
    }
    fun setField(f: FormField, v: String) { fieldAsk = null; formValues[f.name] = v }

    private fun medianSize(page: Int): Float { val s = runs[page]?.map { it.size }?.sorted(); return if (s.isNullOrEmpty()) 12f else s[s.size / 2] }

    private fun editText(obj: TextObj?, run: TextRun?) {
        val page = obj?.let { it.page } ?: run!!.id.substringBefore(':').toInt()
        val color = obj?.color ?: sampleRun(page, run!!).second
        dialog = TextDialogReq(page, run, obj, 0f, 0f, TextDialogInit("Edit text", obj?.text ?: run!!.text, obj?.size ?: run!!.size, color,
            obj?.family ?: run!!.family, obj?.bold ?: run!!.bold, canErase = true, eraseLabel = if (obj?.orig == false) "Delete" else "Erase", canMove = true))
    }
    private fun newText(page: Int, x: Float, y: Float) {
        val size = medianSize(page)
        dialog = TextDialogReq(page, null, null, x, y + size * 0.35f, TextDialogInit("Add text", "", size, Rgb.BLACK, Family.SANS, false, canErase = false, eraseLabel = "", canMove = false))
    }

    private fun sampleRun(page: Int, r: TextRun): Pair<Rgb, Rgb> {
        val bmp = bitmaps[page] ?: return Rgb.WHITE to Rgb.BLACK
        val k = bmp.width / pages[page].width
        val b = runBounds(r)
        return sampleColors(bmp, (b.l * k).toInt(), (b.t * k).toInt(), (b.r * k).roundToInt() + 1, (b.b * k).roundToInt() + 1)
    }

    fun dialogResult(req: TextDialogReq, res: TextDialogResult?) {
        dialog = null
        if (res == null) return
        val text = if (res.action == DialogAction.ERASE) "" else res.text
        val size = max(1f, res.size)
        val w = if (text.isEmpty()) 0f else TextMetrics.width(text, size, res.family, res.bold)
        val old = req.obj
        var id: String? = null
        if (req.run != null) {
            val r = req.run
            val unchanged = old == null && text == r.text && kotlin.math.abs(size - r.size) < 0.05f && res.action != DialogAction.MOVE
            if (unchanged) return
            val bg = old?.bg ?: sampleRun(req.page, r).first
            val o = TextObj(r.id, req.page, text, r.x, r.y, size, res.color, res.family, res.bold, max(w, 0f), Cover(r.x, r.y, r.w, r.size), bg, true, r.italic)
            pushUndo(); put(o); id = o.id
        } else if (old != null) {
            pushUndo()
            if (text.isEmpty() && !old.orig) { objs = LinkedHashMap(objs).also { it.remove(old.id) } }
            else { put(old.copy(text = text, size = size, color = res.color, family = res.family, bold = res.bold, w = if (text.isEmpty()) old.w else w)); id = old.id }
        } else if (text.isNotEmpty()) {
            val o = TextObj(newId(), req.page, text, req.atX, req.atY, size, res.color, res.family, res.bold, w)
            pushUndo(); put(o); id = o.id
        }
        if (res.action == DialogAction.MOVE && id != null) { chooseTool(Tool.SELECT); sel = id; toast("Drag the box to move it") }
    }

    // ---------------- images ----------------
    fun addImage(bytes: ByteArray) = scope.launch {
        try {
            val src = decodeImage(bytes)
            val scale = min(1f, 1600f / max(src.width, src.height))
            val w = max(1, (src.width * scale).roundToInt()); val h = max(1, (src.height * scale).roundToInt())
            val out = ImageBitmap(w, h)
            val c = Canvas(out); val white = Paint().apply { color = androidx.compose.ui.graphics.Color.White }
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), white)
            c.drawImageRect(src, IntOffset.Zero, IntSize(src.width, src.height), IntOffset.Zero, IntSize(w, h), Paint().apply { isAntiAlias = true })
            val id = newId()
            images[id] = ImageData(encodeJpeg(out, 88), w, h); previews[id] = out
            val p = pages.getOrNull(currentPage) ?: return@launch
            val bw = p.width * 0.4f; val bh = bw * h / w
            add(ImgObj(newId(), currentPage, (p.width - bw) / 2, (p.height - bh) / 2, bw, bh, id))
            chooseTool(Tool.SELECT); toast("Drag to move, use the corners to resize")
        } catch (e: Throwable) { toast("Could not add image: ${e.message ?: e}") }
    }

    // ---------------- pages ----------------
    fun pageOp(op: PageOp) = scope.launch {
        val d = doc ?: return@launch; val i = currentPage
        busy = true
        try {
            val nb = d.pageOp(op, i)
            val next = LinkedHashMap<String, Obj>()
            for (o in objs.values) {
                var p = o.page
                if (op == PageOp.DELETE) { if (p == i) continue; if (p > i) p-- }
                if (op == PageOp.BLANK_AFTER && p > i) p++
                val moved = relocate(o, p)
                next[moved.id] = moved
            }
            val nd = engine.open(nb, if (d.keepsPassword) password else null)
            objs = next; undoStack.clear(); sel = null
            load(nd, nb)
            toast(when (op) { PageOp.ROTATE -> "Page rotated"; PageOp.DELETE -> "Page deleted"; PageOp.BLANK_AFTER -> "Blank page added" })
        } catch (e: Throwable) { toast("Failed: ${e.message ?: e}") } finally { busy = false }
    }
    private fun relocate(o: Obj, page: Int): Obj {
        fun rekey(id: String) = if (id.contains(':')) "$page:${id.substringAfter(':')}" else id
        return when (o) {
            is TextObj -> o.copy(page = page, id = if (o.orig) rekey(o.id) else o.id)
            is ShapeObj -> o.copy(page = page); is LineObj -> o.copy(page = page); is InkObj -> o.copy(page = page); is ImgObj -> o.copy(page = page)
        }
    }

    // ---------------- save ----------------
    fun save() = scope.launch {
        val d = doc ?: return@launch
        busy = true
        try {
            val byPage = objs.values.groupBy { it.page }.let { m -> m.keys.sorted().associateWith { m.getValue(it) } }
            val out = if (byPage.isEmpty() && formValues.isEmpty()) d.bytes() else {
                val overlay = if (byPage.isEmpty()) ByteArray(0) else OverlayPdf.build(byPage.map { (i, l) -> OverlayPdf.Page(pages[i], l) }, images)
                d.applyOverlay(overlay, byPage.keys.toList(), if (flatten) byPage.keys.toSet() else emptySet(), HashMap(formValues))
            }
            val bad = objs.values.filterIsInstance<TextObj>().sumOf { WinAnsi.unsupportedCount(it.text) }
            if (bad > 0) toast("$bad character(s) can't be written with the PDF fonts and became '?'")
            d.saveNote?.let { toast(it) }
            shareFile(fileName.removeSuffix(".pdf").removeSuffix(".PDF") + "-edited.pdf", out)
        } catch (e: Throwable) { toast("Save failed: ${e.message ?: e}") } finally { busy = false }
    }
}

/** Approximate text widths (Helvetica-like) used for hit boxes; the PDF itself uses the real font metrics. */
object TextMetrics {
    private fun charW(c: Char): Float = when {
        c == ' ' -> 0.278f
        c in "il.,;:'|!jI" -> 0.26f
        c in "frt()[]{}-\"/\\" -> 0.33f
        c in "mwMW@%" -> 0.83f
        c.isDigit() -> 0.556f
        c.isUpperCase() -> 0.68f
        else -> 0.52f
    }
    fun width(text: String, size: Float, family: Family, bold: Boolean): Float {
        val k = when (family) { Family.MONO -> 0f; Family.SERIF -> 0.93f; Family.SANS -> 1f } * (if (bold) 1.06f else 1f)
        return text.split('\n').maxOf { l -> if (family == Family.MONO) l.length * 0.6f else l.sumOf { charW(it).toDouble() }.toFloat() * k } * size
    }
}
