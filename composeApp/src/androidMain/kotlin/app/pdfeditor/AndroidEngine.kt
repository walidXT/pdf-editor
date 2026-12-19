package app.pdfeditor

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private fun ld(b: ByteArray, pw: String = ""): PDDocument = PDDocument.load(java.io.ByteArrayInputStream(b), pw, MemoryUsageSetting.setupTempFileOnly())

/**
 * Android engine: the system PdfRenderer draws pages (fast, native); PDFBox-Android reads text and writes the edited file.
 * All work happens off the main thread and is serialised, because PdfRenderer allows one open page at a time.
 */
class AndroidEngine : PdfEngine {
    override suspend fun open(bytes: ByteArray, password: String?): PdfDocument = withContext(Dispatchers.IO) {
        val doc = try {
            ld(bytes, password ?: "")
        } catch (e: InvalidPasswordException) { throw PasswordRequired(!password.isNullOrEmpty()) }
        var plain = bytes
        if (doc.isEncrypted) { // decrypted copy so PdfRenderer (no password support before API 35) can read it
            doc.setAllSecurityToBeRemoved(true)
            plain = ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        AndroidDoc(doc, plain, if (doc.isEncrypted && !password.isNullOrEmpty()) password else null)
    }
}

private class AndroidDoc(private val pd: PDDocument, private val data: ByteArray, private val password: String?) : PdfDocument {
    private val lock = Mutex()
    private val file = File(AppCtx.app.cacheDir, "doc-${System.nanoTime()}.pdf").also { it.writeBytes(data) }
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(pfd)
    override val pageCount: Int = renderer.pageCount

    override suspend fun pageInfo(index: Int): PageInfo = lock.withLock {
        val p = pd.getPage(index); val box = p.cropBox
        val rot = ((p.rotation % 360) + 360) % 360
        val w = box.width; val h = box.height
        if (rot == 90 || rot == 270) PageInfo(h, w, rot, box.lowerLeftX, box.lowerLeftY, w, h) else PageInfo(w, h, rot, box.lowerLeftX, box.lowerLeftY, w, h)
    }

    override suspend fun render(index: Int, pixelWidth: Int): ImageBitmap = withContext(Dispatchers.Default) {
        lock.withLock {
            renderer.openPage(index).use { page ->
                val w = pixelWidth.coerceIn(64, 4096)
                val h = (w.toLong() * page.height / page.width).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp.asImageBitmap()
            }
        }
    }

    override suspend fun textRuns(index: Int): List<TextRun> = withContext(Dispatchers.Default) {
        lock.withLock {
            val out = ArrayList<TextRun>()
            val s = object : PDFTextStripper() {
                override fun writeString(text: String, pos: MutableList<TextPosition>) {
                    if (text.isBlank() || pos.isEmpty()) return
                    val first = pos.first(); val last = pos.last()
                    val x = first.xDirAdj; val w = (last.xDirAdj + last.widthDirAdj) - x
                    if (w <= 0f) return
                    val name = (first.font?.name ?: "").lowercase()
                    val family = when {
                        "courier" in name || "mono" in name || "consolas" in name -> Family.MONO
                        "times" in name || "serif" in name && "sans" !in name || "georgia" in name || "garamond" in name || "minion" in name -> Family.SERIF
                        else -> Family.SANS
                    }
                    val bold = "bold" in name || "black" in name || "heavy" in name
                    val italic = "italic" in name || "oblique" in name || (first.font?.fontDescriptor?.italicAngle ?: 0f) != 0f
                    out += TextRun("$index:${out.size}", text.trim('\n', '\r'), x, first.yDirAdj, w, first.fontSizeInPt.takeIf { it > 0f } ?: first.heightDir, family, bold, italic)
                }
            }
            s.sortByPosition = true; s.startPage = index + 1; s.endPage = index + 1
            runCatching { s.getText(pd) }
            out
        }
    }

    override suspend fun bytes(): ByteArray = data

    private fun reload(): PDDocument = ld(data)
    private fun save(d: PDDocument): ByteArray = ByteArrayOutputStream().also { d.save(it); d.close() }.toByteArray()

    /** Files that were opened with a password are written back protected with the same password (AES-128). */
    private fun protectIfNeeded(plain: ByteArray): ByteArray {
        val pw = password ?: return plain
        val d = ld(plain)
        d.protect(StandardProtectionPolicy(pw, pw, AccessPermission()).apply { encryptionKeyLength = 128; isPreferAES = true })
        return save(d)
    }

    override suspend fun formFields(index: Int): List<RawField> = withContext(Dispatchers.Default) {
        lock.withLock {
            val af = pd.documentCatalog.acroForm ?: return@withLock emptyList()
            val annots = pd.getPage(index).annotations
            val out = ArrayList<RawField>()
            for (f in af.fieldTree) {
                if (f !is PDTerminalField || f.isReadOnly) continue
                val kind = when { f is PDCheckBox -> FIELD_CHECK; f is PDChoice -> FIELD_CHOICE; f is PDTextField && !f.isPassword && !f.isFileSelect -> FIELD_TEXT; else -> continue }
                for (w in f.widgets) {
                    if (annots.none { it.cosObject === w.cosObject }) continue
                    val r = w.rectangle ?: continue
                    val value = when (f) { is PDCheckBox -> if (f.isChecked) "true" else "false"; is PDChoice -> f.value.firstOrNull() ?: ""; else -> f.valueAsString ?: "" }
                    val opts = (f as? PDChoice)?.optionsDisplayValues ?: emptyList()
                    out += RawField(f.fullyQualifiedName, kind, value, opts, (f as? PDTextField)?.isMultiline == true, r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
                }
            }
            out
        }
    }

    private fun fillForm(doc: PDDocument, form: Map<String, String>) {
        val af = doc.documentCatalog.acroForm ?: return
        for ((name, v) in form) runCatching {
            when (val f = af.getField(name)) {
                is PDCheckBox -> if (v == "true") f.check() else f.unCheck()
                is PDChoice -> { val i = f.optionsDisplayValues.indexOf(v); f.setValue(if (i >= 0) f.optionsExportValues.getOrNull(i) ?: v else v) }
                is PDTextField -> f.setValue(v)
                else -> {}
            }
        }
        af.needAppearances = true
    }

    override suspend fun applyOverlay(overlay: ByteArray, pageIndices: List<Int>, flatten: Set<Int>, form: Map<String, String>): ByteArray = withContext(Dispatchers.IO) {
        val infos = pageIndices.map { pageInfo(it) }
        val doc = reload(); val ov = if (pageIndices.isEmpty()) null else ld(overlay)
        var stamped: ByteArray
        try {
            fillForm(doc, form)
            val util = LayerUtility(doc)
            pageIndices.forEachIndexed { k, pi ->
                val xo = util.importPageAsForm(ov!!, k)
                val m = placementMatrix(infos[k])
                PDPageContentStream(doc, doc.getPage(pi), PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.transform(Matrix(m[0].toFloat(), m[1].toFloat(), m[2].toFloat(), m[3].toFloat(), m[4].toFloat(), m[5].toFloat()))
                    cs.drawForm(xo)
                }
            }
            stamped = save(doc)
        } finally { ov?.close() }
        protectIfNeeded(if (flatten.isEmpty()) stamped else flattenPages(stamped, flatten))
    }

    /** Replaces the given pages by a JPEG picture of how they look (removes the hidden original text under edits). */
    private fun flattenPages(src: ByteArray, pages: Set<Int>): ByteArray {
        val tmp = File(AppCtx.app.cacheDir, "flat-${System.nanoTime()}.pdf").also { it.writeBytes(src) }
        try {
            val doc = ld(src)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    for (i in pages) {
                        val pg = r.openPage(i)
                        val scale = 2.2f
                        val pw = pg.width; val ph = pg.height
                        val bw = (pw * scale).toInt().coerceAtMost(3000); val bh = (bw.toLong() * ph / pw).toInt()
                        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888); bmp.eraseColor(android.graphics.Color.WHITE)
                        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT); pg.close()
                        val old = doc.getPage(i); val box = old.cropBox
                        val rot = ((old.rotation % 360) + 360) % 360
                        val dw = if (rot == 90 || rot == 270) box.height else box.width
                        val dh = if (rot == 90 || rot == 270) box.width else box.height
                        val np = PDPage(PDRectangle(dw, dh))
                        val img = JPEGFactory.createFromImage(doc, bmp, 0.85f); bmp.recycle()
                        PDPageContentStream(doc, np).use { it.drawImage(img, 0f, 0f, dw, dh) }
                        doc.pages.insertBefore(np, old); doc.removePage(old)
                    }
                }
            }
            tmp.delete()
            return save(doc)
        } finally { tmp.delete() }
    }

    override suspend fun pageOp(op: PageOp, index: Int): ByteArray = withContext(Dispatchers.IO) {
        val d = reload()
        val page = d.getPage(index)
        when (op) {
            PageOp.ROTATE -> page.rotation = (page.rotation + 90) % 360
            PageOp.DELETE -> d.removePage(index)
            PageOp.BLANK_AFTER -> {
                val box = page.cropBox; val rot = ((page.rotation % 360) + 360) % 360
                val sz = if (rot == 90 || rot == 270) PDRectangle(box.height, box.width) else PDRectangle(box.width, box.height)
                d.pages.insertAfter(PDPage(sz), page)
            }
        }
        protectIfNeeded(save(d))
    }

    override fun close() {
        runCatching { renderer.close() }; runCatching { pfd.close() }; runCatching { pd.close() }; file.delete()
    }
}
