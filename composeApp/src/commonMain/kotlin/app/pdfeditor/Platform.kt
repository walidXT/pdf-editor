package app.pdfeditor

import androidx.compose.ui.graphics.ImageBitmap

/** One open PDF. Implemented per platform (Android: PdfRenderer + PDFBox, Web: pdf.js + pdf-lib). */
interface PdfDocument {
    val pageCount: Int
    suspend fun pageInfo(index: Int): PageInfo
    /** Renders the page (rotation applied) at the given pixel width. */
    suspend fun render(index: Int, pixelWidth: Int): ImageBitmap
    /** Existing, horizontally-set text runs of a page, in display space. */
    suspend fun textRuns(index: Int): List<TextRun>
    /** Fillable form fields (text, check box, drop-down) of a page. */
    suspend fun formFields(index: Int): List<RawField>
    suspend fun bytes(): ByteArray
    /** True when saved files and page changes keep the document password (so it must be reused to reopen them). */
    val keepsPassword: Boolean get() = true
    /** Shown after saving when the engine had to compromise (e.g. web + encrypted PDF). */
    val saveNote: String? get() = null
    /** [form] maps field name to new value ("true"/"false" for check boxes). An empty [overlay] means form changes only. Output keeps the original password, if any. */
    /** Stamps overlay page k (built by [OverlayPdf]) onto original page pageIndices[k]; pages in [flatten] become images. */
    suspend fun applyOverlay(overlay: ByteArray, pageIndices: List<Int>, flatten: Set<Int>, form: Map<String, String>): ByteArray
    suspend fun pageOp(op: PageOp, index: Int): ByteArray
    fun close()
}

interface PdfEngine {
    /** @throws PasswordRequired when the file is encrypted and [password] is missing or wrong. */
    suspend fun open(bytes: ByteArray, password: String?): PdfDocument
}

enum class PickKind { PDF, IMAGE }
class PickedFile(val name: String, val bytes: ByteArray)

expect fun createEngine(): PdfEngine
expect suspend fun pickFile(kind: PickKind): PickedFile?
/** Android: share sheet. Web: native share or download. */
expect suspend fun shareFile(name: String, bytes: ByteArray)
expect fun decodeImage(bytes: ByteArray): ImageBitmap
expect fun encodeJpeg(img: ImageBitmap, quality: Int): ByteArray

/** Web uses real HTML inputs for typing (mobile browsers do not raise the keyboard for canvas text fields). */
expect val usesNativeTextDialog: Boolean
expect suspend fun nativeTextDialog(init: TextDialogInit): TextDialogResult?
expect suspend fun nativePrompt(message: String, initial: String = ""): String?

enum class DialogAction { APPLY, ERASE, MOVE }
class TextDialogInit(val title: String, val text: String, val size: Float, val color: Rgb, val family: Family, val bold: Boolean, val canErase: Boolean, val eraseLabel: String, val canMove: Boolean)
class TextDialogResult(val action: DialogAction, val text: String, val size: Float, val color: Rgb, val family: Family, val bold: Boolean)

expect fun currentTimeMillis(): Long
