package app.pdfeditor

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

fun readUri(uri: Uri): PickedFile? {
    val cr: ContentResolver = AppCtx.app.contentResolver
    val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: return null
    var name = "document.pdf"
    runCatching {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
    }
    return PickedFile(name, bytes)
}

actual fun createEngine(): PdfEngine = AndroidEngine()

actual suspend fun pickFile(kind: PickKind): PickedFile? {
    val a = AppCtx.activity ?: return null
    val uri = a.pick(if (kind == PickKind.PDF) arrayOf("application/pdf") else arrayOf("image/*")) ?: return null
    return readUri(uri)
}

actual suspend fun shareFile(name: String, bytes: ByteArray) {
    val a = AppCtx.activity ?: return
    val dir = File(AppCtx.app.cacheDir, "shared").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
    val f = File(dir, name.replace(Regex("[^A-Za-z0-9._ -]"), "_")).also { it.writeBytes(bytes) }
    val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    a.startActivity(Intent.createChooser(send, "Save or share $name"))
}

actual fun decodeImage(bytes: ByteArray): ImageBitmap {
    val o = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return (BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: error("Unsupported image")).asImageBitmap()
}

actual fun encodeJpeg(img: ImageBitmap, quality: Int): ByteArray {
    val src = img.asAndroidBitmap()
    // JPEG has no alpha: flatten onto white.
    val flat = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(flat).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(src, 0f, 0f, null) }
    return ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, quality, it); flat.recycle() }.toByteArray()
}

actual val usesNativeTextDialog: Boolean = false
actual suspend fun nativeTextDialog(init: TextDialogInit): TextDialogResult? = null
actual suspend fun nativePrompt(message: String, initial: String): String? = null
actual fun currentTimeMillis(): Long = System.currentTimeMillis()
