package app.pdfeditor

import androidx.compose.ui.graphics.ImageBitmap

// The desktop target only exists to run the shared unit tests quickly; the real apps are Android and Web.
private fun nope(): Nothing = throw UnsupportedOperationException("Desktop target is test-only")
actual fun createEngine(): PdfEngine = nope()
actual suspend fun pickFile(kind: PickKind): PickedFile? = nope()
actual suspend fun shareFile(name: String, bytes: ByteArray) { nope() }
actual fun decodeImage(bytes: ByteArray): ImageBitmap = nope()
actual fun encodeJpeg(img: ImageBitmap, quality: Int): ByteArray = nope()
actual val usesNativeTextDialog: Boolean = false
actual suspend fun nativeTextDialog(init: TextDialogInit): TextDialogResult? = nope()
actual suspend fun nativePrompt(message: String, initial: String): String? = nope()
actual fun currentTimeMillis(): Long = System.currentTimeMillis()
