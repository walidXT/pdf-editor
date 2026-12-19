package app.pdfeditor

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class OverlayTest {
    @Test fun buildsOverlay() {
        val red = Rgb(0.88f, 0.11f, 0.28f)
        val objs = listOf(
            TextObj("t1", 0, text = "Date: 25/12/2026 \u20AC (test) \\ end", x = 50f, y = 95f, size = 14f, color = Rgb.BLACK, family = Family.SANS, bold = false, w = 150f,
                cover = Cover(50f, 95f, 120f, 14f), bg = Rgb(0.9f, 0.95f, 1f), orig = true),
            TextObj("t2", 0, text = "Line one\nLine two", x = 50f, y = 300f, size = 16f, color = Rgb(0f, 0f, 0.7f), family = Family.SERIF, bold = true, w = 100f),
            ShapeObj("s1", 0, ShapeKind.RECT, 50f, 120f, 250f, 170f, null, red, 2f),
            ShapeObj("s2", 0, ShapeKind.ELLIPSE, 300f, 120f, 450f, 200f, Rgb(0.8f, 0.9f, 1f), red, 3f),
            ShapeObj("s3", 0, ShapeKind.RECT, 50f, 92f, 250f, 112f, Rgb(1f, 0.9f, 0.1f), null, 0f, alpha = 0.4f),
            LineObj("l1", 0, 60f, 400f, 300f, 480f, red, 3f, arrow = true),
            InkObj("i1", 0, listOf(60f, 520f, 100f, 540f, 140f, 510f, 200f, 560f), Rgb(0.1f, 0.5f, 0.2f), 4f),
        )
        val pdf = OverlayPdf.build(listOf(OverlayPdf.Page(PageInfo(595f, 842f), objs)), emptyMap())
        val out = File(System.getenv("OVERLAY_OUT") ?: "build/overlay.pdf"); out.parentFile?.mkdirs(); out.writeBytes(pdf)
        assertTrue(pdf.size > 500)
    }

    @Test fun matrices() {
        val m = placementMatrix(PageInfo(842f, 595f, rotation = 90, boxX = 0f, boxY = 0f, rawW = 595f, rawH = 842f))
        // overlay origin (0,0) = display bottom-left -> unrotated (595,0) i.e. bottom-right for a 90deg page
        assertTrue(m[4] == 595.0 && m[5] == 0.0)
    }
}
