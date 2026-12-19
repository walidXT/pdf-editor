package app.pdfeditor

/** All coordinates are in "display space": PDF points, origin top-left, y down, page shown upright. */
data class Rgb(val r: Float, val g: Float, val b: Float) {
    companion object {
        val BLACK = Rgb(0f, 0f, 0f)
        val WHITE = Rgb(1f, 1f, 1f)
    }
}

enum class Family { SANS, SERIF, MONO }
enum class ShapeKind { RECT, ELLIPSE }

data class Cover(val x: Float, val y: Float, val w: Float, val size: Float)

sealed interface Obj { val id: String; val page: Int }

/** Edited original text (orig=true, hides the old run with [cover]) or newly added text. x,y = baseline-left. */
data class TextObj(
    override val id: String, override val page: Int, val text: String, val x: Float, val y: Float, val size: Float,
    val color: Rgb, val family: Family, val bold: Boolean, val w: Float,
    val cover: Cover? = null, val bg: Rgb? = null, val orig: Boolean = false, val italic: Boolean = false,
) : Obj

/** Rectangle / ellipse. alpha<1 makes it a highlighter; cover=true is the "erase" tool. */
data class ShapeObj(
    override val id: String, override val page: Int, val kind: ShapeKind, val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val fill: Rgb?, val stroke: Rgb?, val sw: Float, val alpha: Float = 1f, val cover: Boolean = false,
) : Obj

data class LineObj(
    override val id: String, override val page: Int, val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val color: Rgb, val sw: Float, val arrow: Boolean,
) : Obj

data class InkObj(override val id: String, override val page: Int, val pts: List<Float>, val color: Rgb, val sw: Float) : Obj

data class ImgObj(override val id: String, override val page: Int, val x: Float, val y: Float, val w: Float, val h: Float, val imgId: String) : Obj

class ImageData(val jpeg: ByteArray, val width: Int, val height: Int)

/** A piece of existing text found in the PDF. x,y = baseline-left in display space. */
data class TextRun(val id: String, val text: String, val x: Float, val y: Float, val w: Float, val size: Float, val family: Family, val bold: Boolean, val italic: Boolean = false)

/**
 * Geometry of one page. [width]/[height] are the displayed size (rotation applied). [rotation] is the PDF /Rotate value,
 * [boxX],[boxY],[rawW],[rawH] the un-rotated crop box in PDF user space.
 */
data class PageInfo(val width: Float, val height: Float, val rotation: Int = 0, val boxX: Float = 0f, val boxY: Float = 0f, val rawW: Float = width, val rawH: Float = height)

enum class PageOp { ROTATE, DELETE, BLANK_AFTER }

class PasswordRequired(val wrong: Boolean) : Exception(if (wrong) "Wrong password" else "Password required")

/**
 * Matrix [a b c d e f] mapping overlay coordinates (displayed page, origin bottom-left, y up)
 * to PDF user space of the original page, honouring /Rotate and the crop box origin.
 */
fun placementMatrix(p: PageInfo): DoubleArray {
    val bx = p.boxX.toDouble(); val by = p.boxY.toDouble(); val rw = p.rawW.toDouble(); val rh = p.rawH.toDouble()
    return when (((p.rotation % 360) + 360) % 360) {
        90 -> doubleArrayOf(0.0, 1.0, -1.0, 0.0, bx + rw, by)
        180 -> doubleArrayOf(-1.0, 0.0, 0.0, -1.0, bx + rw, by + rh)
        270 -> doubleArrayOf(0.0, -1.0, 1.0, 0.0, bx, by + rh)
        else -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, bx, by)
    }
}

/** A fillable form field as reported by the engine; the rectangle is in PDF user space. */
class RawField(val name: String, val kind: Int, val value: String, val options: List<String>, val multiline: Boolean, val llx: Float, val lly: Float, val urx: Float, val ury: Float)
const val FIELD_TEXT = 0; const val FIELD_CHECK = 1; const val FIELD_CHOICE = 2

/** A form field in display space (points, origin top-left). */
class FormField(val name: String, val page: Int, val x: Float, val y: Float, val w: Float, val h: Float, val kind: Int, val value: String, val options: List<String>, val multiline: Boolean) {
    fun contains(px: Float, py: Float, tol: Float) = px >= x - tol && px <= x + w + tol && py >= y - tol && py <= y + h + tol
}

/** Inverse of [placementMatrix]: PDF user-space rectangle to display-space box. */
fun toDisplay(info: PageInfo, f: RawField, page: Int): FormField {
    val m = placementMatrix(info)
    fun u(X: Float, Y: Float) = (m[0] * (X - m[4]) + m[1] * (Y - m[5])).toFloat()
    fun v(X: Float, Y: Float) = (m[2] * (X - m[4]) + m[3] * (Y - m[5])).toFloat()
    val us = listOf(u(f.llx, f.lly), u(f.urx, f.ury), u(f.llx, f.ury), u(f.urx, f.lly))
    val vs = listOf(v(f.llx, f.lly), v(f.urx, f.ury), v(f.llx, f.ury), v(f.urx, f.lly))
    val x0 = us.min(); val x1 = us.max(); val top = info.height - vs.max(); val bot = info.height - vs.min()
    return FormField(f.name, page, x0, top, x1 - x0, bot - top, f.kind, f.value, f.options, f.multiline)
}
