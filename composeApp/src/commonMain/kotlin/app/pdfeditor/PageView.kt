package app.pdfeditor

import androidx.compose.ui.text.drawText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

fun Rgb.c() = Color(r, g, b)
private const val MAX_PIXELS = 3_200_000f

private sealed interface Mode {
    data object None : Mode
    data object Draw : Mode
    data object Move : Mode
    class Resize(val handle: String) : Mode
}

/** One page: bitmap + vector overlay + gestures. Only composed while on screen, so memory stays flat. */
@Composable
fun PageView(st: EditorState, index: Int, info: PageInfo, widthDp: Dp) {
    val density = LocalDensity.current
    val widthPx = with(density) { widthDp.toPx() }
    val scale = widthPx / info.width                       // px per point
    val heightDp = widthDp * (info.height / info.width)
    val renderW = min(widthPx, sqrt(MAX_PIXELS * info.width / info.height)).roundToInt().coerceAtLeast(50)
    val measurer = rememberTextMeasurer()
    val slop = LocalViewConfiguration.current.touchSlop
    val tolPx = with(density) { 22.dp.toPx() }

    LaunchedEffect(index, renderW, st.docVersion) {
        val d = st.doc ?: return@LaunchedEffect
        val bmp = d.render(index, renderW)
        st.bitmaps[index] = bmp
        if (index !in st.fields) st.fields[index] = try { d.formFields(index).map { toDisplay(st.pages[index], it, index) } } catch (e: Throwable) { emptyList() }
        if (index !in st.runs) st.runs[index] = try { d.textRuns(index) } catch (e: Throwable) { emptyList() }
    }
    DisposableEffect(index, st.docVersion) { onDispose { st.bitmaps.remove(index) } }

    var draftObj by remember { mutableStateOf<Obj?>(null) }
    var draftPen by remember { mutableStateOf<List<Float>>(emptyList()) }
    val bmp = st.bitmaps[index]

    Box(
        Modifier.size(widthDp, heightDp).pointerInput(index, scale, st.docVersion) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                st.currentPage = index
                val tool = st.tool
                val tol = tolPx / scale
                fun pt(o: Offset) = Offset(o.x / scale, o.y / scale)
                val start = pt(down.position)
                var mode: Mode = Mode.None
                var penPts = ArrayList<Float>()
                var base: Obj? = null
                if (tool in DRAW_TOOLS) { mode = Mode.Draw; down.consume(); penPts.add(start.x); penPts.add(start.y) }
                else {
                    val so = st.selected()
                    if (so != null && so.page == index) {
                        val hd = handlesOf(so).firstOrNull { val (hx, hy) = handlePos(so, it); hypot(hx - start.x, hy - start.y) <= tol * 1.1f }
                        if (hd != null) { mode = Mode.Resize(hd); base = so }
                        else if (hit(so, start.x, start.y, tol)) { mode = Mode.Move; base = so }
                    }
                    if (mode != Mode.None) { down.consume(); st.beginChange() }
                }
                var moved = false; var cancelled = false; var lastCentroid: Offset? = null
                var lastPt = start
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Main)
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.size > 1) {                                      // two fingers: scroll, never draw
                        if (!cancelled) { cancelled = true; draftObj = null; draftPen = emptyList(); if (mode != Mode.None && mode != Mode.Draw) st.cancelChange() }
                        val cx = pressed.map { it.position.x }.average().toFloat(); val cy = pressed.map { it.position.y }.average().toFloat()
                        lastCentroid?.let { st.panBy(cx - it.x, cy - it.y) }
                        lastCentroid = Offset(cx, cy); ev.changes.forEach { it.consume() }; continue
                    }
                    if (cancelled) { if (pressed.isEmpty()) break else { lastCentroid = null; continue } }
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    val p = pt(ch.position)
                    if (!ch.pressed) {
                        // finger up
                        if (mode == Mode.Draw) {
                            if (moved || tool == Tool.PEN) finishDraw(st, tool, index, start, p, penPts, scale)
                            draftObj = null; draftPen = emptyList()
                        } else if (!moved) {
                            if (mode != Mode.None) st.cancelChange()
                            st.onTap(index, p.x, p.y, tol)
                        } else if (mode != Mode.None) { /* drag finished */ }
                        break
                    }
                    if (!moved && (ch.position - down.position).getDistance() > slop) moved = true
                    if (!moved) continue
                    when (mode) {
                        Mode.Draw -> {
                            ch.consume()
                            if (tool == Tool.PEN) { if (hypot(p.x - penPts[penPts.size - 2], p.y - penPts[penPts.size - 1]) > 1.2f / scale * 1.5f) { penPts.add(p.x); penPts.add(p.y); draftPen = penPts.toList() } }
                            else draftObj = previewShape(st, tool, index, start, p)
                        }
                        Mode.Move -> { ch.consume(); val dx = p.x - lastPt.x; val dy = p.y - lastPt.y; st.selected()?.let { st.replaceLive(moved(it, dx, dy)) } }
                        is Mode.Resize -> { ch.consume(); base?.let { st.replaceLive(resized(st.selected() ?: it, mode.handle, p.x, p.y)) } }
                        Mode.None -> {}
                    }
                    lastPt = p
                }
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.White)
            bmp?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium) }
            st.fields[index]?.forEach { f -> drawField(f, st.valueOf(f), scale, measurer) }
            for (o in st.objs.values) if (o.page == index) drawObj(o, scale, measurer, st)
            draftObj?.let { drawObj(it, scale, measurer, st) }
            if (draftPen.size >= 2) drawPen(draftPen, st.cfg.stroke.c(), st.cfg.sw * scale)
            val s = st.selected()
            if (s != null && s.page == index) drawSelection(s, scale)
        }
    }
}

private fun previewShape(st: EditorState, tool: Tool, page: Int, a: Offset, b: Offset): Obj? {
    val c = st.cfg
    return when (tool) {
        Tool.HIGHLIGHT -> ShapeObj("d", page, ShapeKind.RECT, a.x, a.y, b.x, b.y, c.hl, null, 0f, alpha = 0.4f)
        Tool.ERASE -> ShapeObj("d", page, ShapeKind.RECT, a.x, a.y, b.x, b.y, Rgb.WHITE, Rgb(0.15f, 0.39f, 0.92f), 1f, alpha = 0.6f)
        Tool.RECT -> ShapeObj("d", page, ShapeKind.RECT, a.x, a.y, b.x, b.y, if (c.fillOn) c.fill else null, c.stroke, c.sw)
        Tool.ELLIPSE -> ShapeObj("d", page, ShapeKind.ELLIPSE, a.x, a.y, b.x, b.y, if (c.fillOn) c.fill else null, c.stroke, c.sw)
        Tool.LINE, Tool.ARROW -> LineObj("d", page, a.x, a.y, b.x, b.y, c.stroke, c.sw, tool == Tool.ARROW)
        else -> null
    }
}

private fun finishDraw(st: EditorState, tool: Tool, page: Int, a: Offset, b: Offset, pen: List<Float>, scale: Float) {
    val c = st.cfg
    val w = kotlin.math.abs(b.x - a.x); val h = kotlin.math.abs(b.y - a.y)
    val o: Obj = when (tool) {
        Tool.PEN -> InkObj(st.newId(), page, pen.toList(), c.stroke, c.sw)
        Tool.LINE, Tool.ARROW -> { if (hypot(w, h) * scale < 8f) return; LineObj(st.newId(), page, a.x, a.y, b.x, b.y, c.stroke, c.sw, tool == Tool.ARROW) }
        else -> {
            if (w * scale < 8f || h * scale < 8f) return
            val x1 = min(a.x, b.x); val y1 = min(a.y, b.y); val x2 = max(a.x, b.x); val y2 = max(a.y, b.y)
            when (tool) {
                Tool.HIGHLIGHT -> ShapeObj(st.newId(), page, ShapeKind.RECT, x1, y1, x2, y2, c.hl, null, 0f, alpha = 0.4f)
                Tool.ERASE -> {
                    val bmp = st.bitmaps[page]
                    val bg = if (bmp != null) { val k = bmp.width / st.pages[page].width; sampleColors(bmp, (x1 * k).toInt(), (y1 * k).toInt(), (x2 * k).roundToInt(), (y2 * k).roundToInt()).first } else Rgb.WHITE
                    ShapeObj(st.newId(), page, ShapeKind.RECT, x1, y1, x2, y2, bg, null, 0f, cover = true)
                }
                Tool.RECT -> ShapeObj(st.newId(), page, ShapeKind.RECT, x1, y1, x2, y2, if (c.fillOn) c.fill else null, c.stroke, c.sw)
                else -> ShapeObj(st.newId(), page, ShapeKind.ELLIPSE, x1, y1, x2, y2, if (c.fillOn) c.fill else null, c.stroke, c.sw)
            }
        }
    }
    val keepTool = tool == Tool.PEN || tool == Tool.HIGHLIGHT
    st.add(o, select = !keepTool)
    if (!keepTool) st.chooseTool(Tool.SELECT).also { st.select(o.id) }
}

private fun DrawScope.drawPen(pts: List<Float>, color: Color, width: Float, scale: Float = 1f) {
    if (pts.size == 2) { drawCircle(color, width / 2, Offset(pts[0] * scale, pts[1] * scale)); return }
    val path = Path(); path.moveTo(pts[0] * scale, pts[1] * scale)
    var i = 2; while (i + 1 < pts.size) { path.lineTo(pts[i] * scale, pts[i + 1] * scale); i += 2 }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawObj(o: Obj, s: Float, tm: TextMeasurer, st: EditorState) {
    when (o) {
        is TextObj -> {
            if (o.cover != null && o.bg != null) drawRect(o.bg.c(), Offset((o.cover.x - 0.6f) * s, (o.cover.y - ASCENT * o.cover.size) * s), Size((o.cover.w + 1.2f) * s, 1.09f * o.cover.size * s))
            if (o.text.isNotEmpty()) {
                val style = TextStyle(color = o.color.c(), fontSize = (o.size * s).toSp(), fontWeight = if (o.bold) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = when (o.family) { Family.SANS -> FontFamily.SansSerif; Family.SERIF -> FontFamily.Serif; Family.MONO -> FontFamily.Monospace },
                    lineHeight = (o.size * s * LINE).toSp())
                val lay = tm.measure(o.text, style)
                drawText(lay, topLeft = Offset(o.x * s, o.y * s - lay.firstBaseline))
            }
        }
        is ShapeObj -> {
            val tl = Offset(min(o.x1, o.x2) * s, min(o.y1, o.y2) * s); val sz = Size(kotlin.math.abs(o.x2 - o.x1) * s, kotlin.math.abs(o.y2 - o.y1) * s)
            if (o.fill != null) { if (o.kind == ShapeKind.RECT) drawRect(o.fill.c(), tl, sz, alpha = o.alpha, style = Fill) else drawOval(o.fill.c(), tl, sz, alpha = o.alpha, style = Fill) }
            if (o.stroke != null) { val stroke = Stroke(max(o.sw * s, 1f)); if (o.kind == ShapeKind.RECT) drawRect(o.stroke.c(), tl, sz, alpha = if (o.cover) o.alpha else 1f, style = stroke) else drawOval(o.stroke.c(), tl, sz, style = stroke) }
        }
        is LineObj -> {
            val w = max(o.sw * s, 1f)
            drawLine(o.color.c(), Offset(o.x1 * s, o.y1 * s), Offset(o.x2 * s, o.y2 * s), w, StrokeCap.Round)
            if (o.arrow) {
                val a = atan2(o.y2 - o.y1, o.x2 - o.x1); val len = max(o.sw * 4f, 10f)
                for (d in listOf(0.45f, -0.45f)) drawLine(o.color.c(), Offset(o.x2 * s, o.y2 * s), Offset((o.x2 - len * cos(a - d)) * s, (o.y2 - len * sin(a - d)) * s), w, StrokeCap.Round)
            }
        }
        is InkObj -> drawPen(o.pts, o.color.c(), max(o.sw * s, 1f), s)
        is ImgObj -> st.previews[o.imgId]?.let { drawImage(it, dstOffset = androidx.compose.ui.unit.IntOffset((o.x * s).roundToInt(), (o.y * s).roundToInt()), dstSize = IntSize((o.w * s).roundToInt(), (o.h * s).roundToInt()), filterQuality = FilterQuality.Medium) }
    }
}

private fun DrawScope.drawSelection(o: Obj, s: Float) {
    val b = bounds(o); val pad = 4f
    val blue = Color(0xFF2563EB)
    drawRect(blue, Offset((b.l - pad) * s, (b.t - pad) * s), Size((b.w + 2 * pad) * s, (b.h + 2 * pad) * s), style = Stroke(2.5f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(14f, 9f))))
    for (h in handlesOf(o)) { val (x, y) = handlePos(o, h); drawCircle(Color.White, 12f, Offset(x * s, y * s)); drawCircle(blue, 12f, Offset(x * s, y * s), style = Stroke(5f)) }
}

private fun DrawScope.drawField(f: FormField, value: String, s: Float, tm: TextMeasurer) {
    val tl = Offset(f.x * s, f.y * s); val sz = Size(f.w * s, f.h * s)
    val edited = value != f.value
    if (edited) drawRect(Color.White, tl, sz)
    drawRect(Color(0x332563EB), tl, sz)
    drawRect(Color(0xAA2563EB), tl, sz, style = Stroke(1.2f))
    val fs = (f.h * 0.62f).coerceIn(6f, 14f) * s
    if (f.kind == FIELD_CHECK) {
        if (value == "true") {
            val p = Path(); p.moveTo(tl.x + sz.width * 0.2f, tl.y + sz.height * 0.55f); p.lineTo(tl.x + sz.width * 0.42f, tl.y + sz.height * 0.78f); p.lineTo(tl.x + sz.width * 0.82f, tl.y + sz.height * 0.22f)
            drawPath(p, Color.Black, style = Stroke(fs * 0.18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    } else if (edited && value.isNotEmpty()) {
        val lay = tm.measure(value, TextStyle(color = Color.Black, fontSize = fs.toSp()), maxLines = if (f.multiline) 20 else 1, constraints = androidx.compose.ui.unit.Constraints(maxWidth = sz.width.toInt().coerceAtLeast(1)))
        drawText(lay, topLeft = Offset(tl.x + 2f * s, tl.y + (if (f.multiline) 2f * s else (sz.height - lay.size.height) / 2f)))
    }
}
