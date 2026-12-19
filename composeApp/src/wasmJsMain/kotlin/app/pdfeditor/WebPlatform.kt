@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package app.pdfeditor

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import kotlin.io.encoding.Base64
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.Promise

@JsFun("() => Date.now()") private external fun jsNow(): Double
@JsFun("(kind) => PdfBridge.pickFile(kind)") private external fun jsPick(kind: String): Promise<JsString>
@JsFun("(name, b64) => PdfBridge.share(name, b64)") private external fun jsShare(name: String, b64: String): Promise<JsAny?>
@JsFun("(init) => PdfBridge.textDialog(init)") private external fun jsTextDialog(init: String): Promise<JsString>
@JsFun("(msg, def) => PdfBridge.prompt(msg, def)") private external fun jsPrompt(msg: String, def: String): JsString

actual fun currentTimeMillis(): Long = jsNow().toLong()
actual fun createEngine(): PdfEngine = WebEngine()

actual suspend fun pickFile(kind: PickKind): PickedFile? {
    val s = jsPick(if (kind == PickKind.PDF) "pdf" else "image").await<JsString>().toString()
    if (s.isEmpty()) return null
    val o = Json.parseToJsonElement(s).jsonObject
    return PickedFile(o["name"]!!.jsonPrimitive.content, Base64.decode(o["b64"]!!.jsonPrimitive.content))
}

actual suspend fun shareFile(name: String, bytes: ByteArray) { jsShare(name, Base64.encode(bytes)).await<JsAny?>() }

actual fun decodeImage(bytes: ByteArray): ImageBitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()
actual fun encodeJpeg(img: ImageBitmap, quality: Int): ByteArray =
    Image.makeFromBitmap(img.asSkiaBitmap()).encodeToData(EncodedImageFormat.JPEG, quality)!!.bytes

actual val usesNativeTextDialog: Boolean = true

actual suspend fun nativeTextDialog(init: TextDialogInit): TextDialogResult? {
    val json = buildJsonObject {
        put("title", init.title); put("text", init.text); put("size", init.size)
        put("color", JsonArray(listOf(init.color.r, init.color.g, init.color.b).map { JsonPrimitive(it) }))
        put("family", init.family.name); put("bold", init.bold); put("canErase", init.canErase); put("eraseLabel", init.eraseLabel); put("canMove", init.canMove)
    }.toString()
    val s = jsTextDialog(json).await<JsString>().toString()
    if (s.isEmpty()) return null
    val o = Json.parseToJsonElement(s).jsonObject
    val c = o["color"] as JsonArray
    return TextDialogResult(
        DialogAction.valueOf(o["action"]!!.jsonPrimitive.content), o["text"]!!.jsonPrimitive.content, o["size"]!!.jsonPrimitive.float,
        Rgb(c[0].jsonPrimitive.float, c[1].jsonPrimitive.float, c[2].jsonPrimitive.float), Family.valueOf(o["family"]!!.jsonPrimitive.content), o["bold"]!!.jsonPrimitive.boolean,
    )
}

actual suspend fun nativePrompt(message: String, initial: String): String? {
    val e = Json.parseToJsonElement(jsPrompt(message, initial).toString())
    return if (e is JsonNull) null else e.jsonPrimitive.contentOrNull
}
