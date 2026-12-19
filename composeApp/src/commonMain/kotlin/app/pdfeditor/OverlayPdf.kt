package app.pdfeditor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Growable byte buffer (common code has no ByteArrayOutputStream). */
class ByteBuf(cap: Int = 1 shl 16) {
    private var a = ByteArray(cap)
    var size = 0; private set
    private fun ensure(n: Int) { if (size + n > a.size) a = a.copyOf(max(a.size * 2, size + n)) }
    fun put(b: Int) { ensure(1); a[size++] = b.toByte() }
    fun put(bytes: ByteArray) { ensure(bytes.size); bytes.copyInto(a, size); size += bytes.size }
    fun put(s: String) { ensure(s.length); for (c in s) a[size++] = c.code.toByte() }   // ASCII only
    fun toByteArray(): ByteArray = a.copyOf(size)
}

/** Text -> WinAnsi bytes. Unsupported characters become '?' and are counted. */
object WinAnsi {
    private val special = mapOf(
        0x20AC to 0x80, 0x201A to 0x82, 0x0192 to 0x83, 0x201E to 0x84, 0x2026 to 0x85, 0x2020 to 0x86, 0x2021 to 0x87, 0x02C6 to 0x88,
        0x2030 to 0x89, 0x0160 to 0x8A, 0x2039 to 0x8B, 0x0152 to 0x8C, 0x017D to 0x8E, 0x2018 to 0x91, 0x2019 to 0x92, 0x201C to 0x93,
        0x201D to 0x94, 0x2022 to 0x95, 0x2013 to 0x96, 0x2014 to 0x97, 0x02DC to 0x98, 0x2122 to 0x99, 0x0161 to 0x9A, 0x203A to 0x9B,
        0x0153 to 0x9C, 0x017E to 0x9E, 0x0178 to 0x9F,
    )
    fun code(c: Int): Int = when {
        c in 0x20..0x7E || c in 0xA0..0xFF -> c
        else -> special[c] ?: -1
    }
    fun supported(text: String) = text.all { it == '\n' || code(it.code) >= 0 }
    fun unsupportedCount(text: String) = text.count { it != '\n' && code(it.code) < 0 }
    fun encode(text: String): ByteArray {
        val out = ByteArray(text.length)
        for (i in text.indices) { val k = code(text[i].code); out[i] = (if (k < 0) '?'.code else k).toByte() }
        return out
    }
}

/**
 * Builds a small standalone PDF that contains only your edits (one page per edited page, same displayed size).
 * The platform engine then stamps each page onto the matching page of the original document.
 */
object OverlayPdf {
    class Page(val info: PageInfo, val objs: List<Obj>)

    fun num(v: Float): String = num(v.toDouble())
    fun num(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        val neg = v < 0; val i = ((if (neg) -v else v) * 1000 + 0.5).toLong()
        if (i == 0L) return "0"
        val whole = i / 1000; val frac = (i % 1000).toString().padStart(3, '0').trimEnd('0')
        return (if (neg) "-" else "") + whole + (if (frac.isEmpty()) "" else ".$frac")
    }

    private fun fontIndex(f: Family, bold: Boolean, italic: Boolean) = f.ordinal * 4 + (if (bold) 1 else 0) + (if (italic) 2 else 0)
    private val fontNames = listOf("Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique", "Times-Roman", "Times-Bold", "Times-Italic", "Times-BoldItalic", "Courier", "Courier-Bold", "Courier-Oblique", "Courier-BoldOblique")
    private fun col(c: Rgb, stroke: Boolean) = "${num(c.r)} ${num(c.g)} ${num(c.b)} ${if (stroke) "RG" else "rg"}\n"

    private fun pdfString(b: ByteArray): String {
        val sb = StringBuilder("(")
        for (x in b) {
            val v = x.toInt() and 0xFF
            when {
                v == '('.code || v == ')'.code || v == '\\'.code -> { sb.append('\\'); sb.append(v.toChar()) }
                v < 32 || v > 126 -> { sb.append('\\'); sb.append(v.toString(8).padStart(3, '0')) }
                else -> sb.append(v.toChar())
            }
        }
        return sb.append(')').toString()
    }

    fun build(pages: List<Page>, images: Map<String, ImageData>): ByteArray {
        val objs = ArrayList<ByteArray?>()          // index = object number - 1
        fun reserve(): Int { objs.add(null); return objs.size }
        fun set(n: Int, body: ByteArray) { objs[n - 1] = body }
        fun add(body: String): Int { objs.add(body.encodeToByteArray()); return objs.size }

        val catalog = reserve(); val pagesRoot = reserve()
        val fontRefs = fontNames.map { add("<< /Type /Font /Subtype /Type1 /BaseFont /$it /Encoding /WinAnsiEncoding >>") }
        val gsCache = HashMap<String, Int>()
        val imgCache = HashMap<String, Int>()
        val pageRefs = ArrayList<Int>()

        for (pg in pages) {
            val h = pg.info.height
            val gsNames = LinkedHashMap<String, Int>(); val imNames = LinkedHashMap<String, Int>()
            val c = StringBuilder()
            fun Y(y: Float) = num(h - y)
            fun gs(alpha: Float): String {
                val key = num(alpha)
                val ref = gsCache.getOrPut(key) { add("<< /Type /ExtGState /ca $key /CA $key >>") }
                val name = "G${gsNames.size}".let { n -> gsNames.entries.firstOrNull { it.value == ref }?.key ?: n }
                gsNames[name] = ref; return name
            }
            fun ellipse(x1: Float, y1: Float, x2: Float, y2: Float) {
                val cx = (x1 + x2) / 2; val cy = h - (y1 + y2) / 2; val rx = abs(x2 - x1) / 2; val ry = abs(y2 - y1) / 2; val k = 0.5523f
                c.append("${num(cx + rx)} ${num(cy)} m\n")
                c.append("${num(cx + rx)} ${num(cy + k * ry)} ${num(cx + k * rx)} ${num(cy + ry)} ${num(cx)} ${num(cy + ry)} c\n")
                c.append("${num(cx - k * rx)} ${num(cy + ry)} ${num(cx - rx)} ${num(cy + k * ry)} ${num(cx - rx)} ${num(cy)} c\n")
                c.append("${num(cx - rx)} ${num(cy - k * ry)} ${num(cx - k * rx)} ${num(cy - ry)} ${num(cx)} ${num(cy - ry)} c\n")
                c.append("${num(cx + k * rx)} ${num(cy - ry)} ${num(cx + rx)} ${num(cy - k * ry)} ${num(cx + rx)} ${num(cy)} c\nh\n")
            }
            for (o in pg.objs) when (o) {
                is TextObj -> {
                    if (o.cover != null && o.bg != null) {
                        val cv = o.cover
                        c.append(col(o.bg, false))
                        c.append("${num(cv.x - 0.6f)} ${Y(cv.y + 0.24f * cv.size)} ${num(cv.w + 1.2f)} ${num(cv.size * 1.09f)} re f\n")
                    }
                    if (o.text.isNotEmpty()) {
                        c.append("BT\n/F${fontIndex(o.family, o.bold, o.italic)} ${num(o.size)} Tf\n").append(col(o.color, false))
                        c.append("${num(o.size * 1.15f)} TL\n1 0 0 1 ${num(o.x)} ${Y(o.y)} Tm\n")
                        o.text.split('\n').forEachIndexed { i, line ->
                            if (i > 0) c.append("T*\n")
                            c.append(pdfString(WinAnsi.encode(line))).append(" Tj\n")
                        }
                        c.append("ET\n")
                    }
                }
                is ShapeObj -> {
                    c.append("q\n")
                    if (o.alpha < 0.999f) c.append("/${gs(o.alpha)} gs\n")
                    if (o.fill != null) c.append(col(o.fill, false))
                    if (o.stroke != null) { c.append(col(o.stroke, true)); c.append("${num(o.sw)} w\n") }
                    val op = when { o.fill != null && o.stroke != null -> "B"; o.fill != null -> "f"; o.stroke != null -> "S"; else -> "n" }
                    val x1 = minOf(o.x1, o.x2); val x2 = maxOf(o.x1, o.x2); val y1 = minOf(o.y1, o.y2); val y2 = maxOf(o.y1, o.y2)
                    if (o.kind == ShapeKind.RECT) c.append("${num(x1)} ${Y(y2)} ${num(x2 - x1)} ${num(y2 - y1)} re\n") else ellipse(x1, y1, x2, y2)
                    c.append("$op\nQ\n")
                }
                is LineObj -> {
                    c.append("q\n1 J 1 j\n").append(col(o.color, true)).append("${num(o.sw)} w\n")
                    c.append("${num(o.x1)} ${Y(o.y1)} m ${num(o.x2)} ${Y(o.y2)} l S\n")
                    if (o.arrow) {
                        val a = atan2((o.y2 - o.y1).toDouble(), (o.x2 - o.x1).toDouble()); val len = max(o.sw * 4f, 10f)
                        for (d in listOf(0.45, -0.45)) {
                            val ex = o.x2 - len * cos(a - d).toFloat(); val ey = o.y2 - len * sin(a - d).toFloat()
                            c.append("${num(o.x2)} ${Y(o.y2)} m ${num(ex)} ${Y(ey)} l S\n")
                        }
                    }
                    c.append("Q\n")
                }
                is InkObj -> {
                    c.append("q\n1 J 1 j\n").append(col(o.color, true)).append("${num(o.sw)} w\n")
                    val p = o.pts
                    if (p.size <= 2) { c.append("${num(p[0])} ${Y(p[1])} m ${num(p[0] + 0.01f)} ${Y(p[1])} l S\n") }
                    else { c.append("${num(p[0])} ${Y(p[1])} m\n"); var i = 2; while (i + 1 < p.size) { c.append("${num(p[i])} ${Y(p[i + 1])} l\n"); i += 2 }; c.append("S\n") }
                    c.append("Q\n")
                }
                is ImgObj -> {
                    val d = images[o.imgId] ?: continue
                    val ref = imgCache.getOrPut(o.imgId) {
                        val n = reserve()
                        val head = "<< /Type /XObject /Subtype /Image /Width ${d.width} /Height ${d.height} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${d.jpeg.size} >>\nstream\n"
                        val b = ByteBuf(d.jpeg.size + 200); b.put(head); b.put(d.jpeg); b.put("\nendstream"); set(n, b.toByteArray()); n
                    }
                    val name = imNames.entries.firstOrNull { it.value == ref }?.key ?: "I${imNames.size}".also { imNames[it] = ref }
                    c.append("q ${num(o.w)} 0 0 ${num(o.h)} ${num(o.x)} ${Y(o.y + o.h)} cm /$name Do Q\n")
                }
            }
            val content = c.toString().encodeToByteArray()
            val cn = reserve(); val cb = ByteBuf(content.size + 100); cb.put("<< /Length ${content.size} >>\nstream\n"); cb.put(content); cb.put("\nendstream"); set(cn, cb.toByteArray())
            val res = StringBuilder("<< /Font << ")
            fontRefs.forEachIndexed { i, r -> res.append("/F$i $r 0 R ") }
            res.append(">> ")
            if (gsNames.isNotEmpty()) { res.append("/ExtGState << "); gsNames.forEach { (k, v) -> res.append("/$k $v 0 R ") }; res.append(">> ") }
            if (imNames.isNotEmpty()) { res.append("/XObject << "); imNames.forEach { (k, v) -> res.append("/$k $v 0 R ") }; res.append(">> ") }
            res.append(">>")
            pageRefs.add(add("<< /Type /Page /Parent $pagesRoot 0 R /MediaBox [0 0 ${num(pg.info.width)} ${num(h)}] /Resources $res /Contents $cn 0 R >>"))
        }
        set(catalog, "<< /Type /Catalog /Pages $pagesRoot 0 R >>".encodeToByteArray())
        set(pagesRoot, "<< /Type /Pages /Kids [${pageRefs.joinToString(" ") { "$it 0 R" }}] /Count ${pageRefs.size} >>".encodeToByteArray())

        val out = ByteBuf(1 shl 16)
        out.put("%PDF-1.4\n%"); out.put(0xE2); out.put(0xE3); out.put(0xCF); out.put(0xD3); out.put("\n")
        val offsets = IntArray(objs.size)
        objs.forEachIndexed { i, body -> offsets[i] = out.size; out.put("${i + 1} 0 obj\n"); out.put(body!!); out.put("\nendobj\n") }
        val xref = out.size
        out.put("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) out.put(o.toString().padStart(10, '0') + " 00000 n \n")
        out.put("trailer\n<< /Size ${objs.size + 1} /Root $catalog 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }
}
