package app.pdfeditor

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class Bounds(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
    fun contains(x: Float, y: Float, tol: Float = 0f) = x >= l - tol && x <= r + tol && y >= t - tol && y <= b + tol
    fun union(o: Bounds) = Bounds(min(l, o.l), min(t, o.t), max(r, o.r), max(b, o.b))
}

const val ASCENT = 0.85f
const val DESCENT = 0.22f
const val LINE = 1.15f

fun textBounds(o: TextObj): Bounds {
    val lines = o.text.count { it == '\n' } + 1
    val own = Bounds(o.x, o.y - ASCENT * o.size, o.x + max(o.w, 6f), o.y + DESCENT * o.size + (lines - 1) * LINE * o.size)
    return o.cover?.let { own.union(Bounds(it.x, it.y - ASCENT * it.size, it.x + it.w, it.y + DESCENT * it.size)) } ?: own
}
fun runBounds(r: TextRun) = Bounds(r.x, r.y - ASCENT * r.size, r.x + r.w, r.y + DESCENT * r.size)

fun bounds(o: Obj): Bounds = when (o) {
    is TextObj -> textBounds(o)
    is ShapeObj -> Bounds(min(o.x1, o.x2), min(o.y1, o.y2), max(o.x1, o.x2), max(o.y1, o.y2))
    is LineObj -> Bounds(min(o.x1, o.x2), min(o.y1, o.y2), max(o.x1, o.x2), max(o.y1, o.y2))
    is InkObj -> { var l = Float.MAX_VALUE; var t = l; var r = -l; var b = -l; var i = 0
        while (i + 1 < o.pts.size) { l = min(l, o.pts[i]); r = max(r, o.pts[i]); t = min(t, o.pts[i + 1]); b = max(b, o.pts[i + 1]); i += 2 }
        Bounds(l, t, r, b) }
    is ImgObj -> Bounds(o.x, o.y, o.x + o.w, o.y + o.h)
}

private fun distToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x2 - x1; val dy = y2 - y1; val len2 = dx * dx + dy * dy
    val t = if (len2 == 0f) 0f else (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
    val cx = x1 + t * dx; val cy = y1 + t * dy
    return kotlin.math.hypot(px - cx, py - cy)
}

/** Is the point (page coordinates) on the object? [tol] widens thin things so fingers can hit them. */
fun hit(o: Obj, x: Float, y: Float, tol: Float): Boolean = when (o) {
    is TextObj, is ImgObj -> bounds(o).contains(x, y, tol / 3)
    is ShapeObj -> {
        val b = bounds(o)
        if (o.fill != null) b.contains(x, y, tol / 3)
        else b.contains(x, y, tol) && !Bounds(b.l + tol, b.t + tol, b.r - tol, b.b - tol).let { it.r > it.l && it.b > it.t && it.contains(x, y) }
    }
    is LineObj -> distToSegment(x, y, o.x1, o.y1, o.x2, o.y2) <= max(tol, o.sw)
    is InkObj -> { var hitIt = false; var i = 0
        if (o.pts.size == 2) hitIt = abs(o.pts[0] - x) < tol && abs(o.pts[1] - y) < tol
        while (!hitIt && i + 3 < o.pts.size) { hitIt = distToSegment(x, y, o.pts[i], o.pts[i + 1], o.pts[i + 2], o.pts[i + 3]) <= max(tol, o.sw); i += 2 }
        hitIt }
}

fun moved(o: Obj, dx: Float, dy: Float): Obj = when (o) {
    is TextObj -> o.copy(x = o.x + dx, y = o.y + dy)
    is ShapeObj -> o.copy(x1 = o.x1 + dx, x2 = o.x2 + dx, y1 = o.y1 + dy, y2 = o.y2 + dy)
    is LineObj -> o.copy(x1 = o.x1 + dx, x2 = o.x2 + dx, y1 = o.y1 + dy, y2 = o.y2 + dy)
    is InkObj -> o.copy(pts = o.pts.mapIndexed { i, v -> v + if (i % 2 == 0) dx else dy })
    is ImgObj -> o.copy(x = o.x + dx, y = o.y + dy)
}

/** Handles available for resizing: corners (TL,TR,BL,BR) or line ends (P1,P2). */
fun handlesOf(o: Obj): List<String> = when (o) {
    is ShapeObj, is ImgObj -> listOf("TL", "TR", "BL", "BR")
    is LineObj -> listOf("P1", "P2")
    else -> emptyList()
}
fun handlePos(o: Obj, h: String): Pair<Float, Float> {
    if (o is LineObj) return if (h == "P1") o.x1 to o.y1 else o.x2 to o.y2
    val b = bounds(o)
    return (if (h.endsWith("L")) b.l else b.r) to (if (h.startsWith("T")) b.t else b.b)
}

/** Drag a handle to (x,y). Images keep their aspect ratio. */
fun resized(o: Obj, h: String, x: Float, y: Float): Obj {
    if (o is LineObj) return if (h == "P1") o.copy(x1 = x, y1 = y) else o.copy(x2 = x, y2 = y)
    val b = bounds(o)
    val fx = if (h.endsWith("L")) b.r else b.l; val fy = if (h.startsWith("T")) b.b else b.t
    var qx = x; var qy = y
    if (o is ImgObj && o.h > 0f) {
        val ratio = o.w / o.h; val w = max(10f, abs(x - fx)); val hh = w / ratio
        qx = fx + if (x < fx) -w else w; qy = fy + if (y < fy) -hh else hh
    }
    val l = min(fx, qx); val r = max(fx, qx); val t = min(fy, qy); val bt = max(fy, qy)
    return when (o) {
        is ShapeObj -> o.copy(x1 = l, y1 = t, x2 = r, y2 = bt)
        is ImgObj -> o.copy(x = l, y = t, w = r - l, h = bt - t)
        else -> o
    }
}

/** Most common colour in a region = background; most common strongly-different colour = text colour. */
fun sampleColors(bmp: ImageBitmap, l: Int, t: Int, r: Int, b: Int): Pair<Rgb, Rgb> {
    var x0 = l.coerceIn(0, bmp.width - 1); var y0 = t.coerceIn(0, bmp.height - 1)
    var w = min(r, bmp.width) - x0; var h = min(b, bmp.height) - y0
    if (w < 1 || h < 1) return Rgb.WHITE to Rgb.BLACK
    if (w * h > 60000) { val nw = min(w, 240); val nh = min(h, 240); x0 += (w - nw) / 2; y0 += (h - nh) / 2; w = nw; h = nh }
    val px = IntArray(w * h)
    bmp.readPixels(px, x0, y0, w, h)
    val count = HashMap<Int, IntArray>()
    for (p in px) {
        val rr = (p shr 16) and 255; val gg = (p shr 8) and 255; val bb = p and 255
        val key = ((rr shr 4) shl 8) or ((gg shr 4) shl 4) or (bb shr 4)
        val e = count.getOrPut(key) { IntArray(4) }; e[0]++; e[1] += rr; e[2] += gg; e[3] += bb
    }
    val best = count.values.maxByOrNull { it[0] } ?: return Rgb.WHITE to Rgb.BLACK
    val br = best[1].toFloat() / best[0]; val bg = best[2].toFloat() / best[0]; val bbb = best[3].toFloat() / best[0]
    // Text colour: average of the pixels farthest from the background (anti-aliased edges are ignored).
    var maxD = 0
    for (p in px) { val d = abs(((p shr 16) and 255) - br) + abs(((p shr 8) and 255) - bg) + abs((p and 255) - bbb); if (d > maxD) maxD = d.toInt() }
    var sr = 0L; var sg = 0L; var sb = 0L; var n = 0
    if (maxD > 120) for (p in px) {
        val rr = (p shr 16) and 255; val gg = (p shr 8) and 255; val bb = p and 255
        if (abs(rr - br) + abs(gg - bg) + abs(bb - bbb) >= maxD * 0.85f) { sr += rr; sg += gg; sb += bb; n++ }
    }
    val text = if (n == 0) Rgb.BLACK else Rgb(sr.toFloat() / n / 255f, sg.toFloat() / n / 255f, sb.toFloat() / n / 255f)
    return Rgb(br / 255f, bg / 255f, bbb / 255f) to text
}
