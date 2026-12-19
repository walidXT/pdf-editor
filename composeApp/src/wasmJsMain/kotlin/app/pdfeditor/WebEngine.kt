@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package app.pdfeditor

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skia.Image
import kotlin.io.encoding.Base64
import kotlin.js.JsString
import kotlin.js.Promise

@JsFun("(b64, pw) => PdfBridge.open(b64, pw)") private external fun jsOpen(b64: String, pw: String): Promise<JsString>
@JsFun("(id, i) => PdfBridge.pageInfo(id, i)") private external fun jsPageInfo(id: Int, i: Int): Promise<JsString>
@JsFun("(id, i, px) => PdfBridge.render(id, i, px)") private external fun jsRender(id: Int, i: Int, px: Int): Promise<JsString>
@JsFun("(id, i) => PdfBridge.textRuns(id, i)") private external fun jsTextRuns(id: Int, i: Int): Promise<JsString>
@JsFun("(id) => PdfBridge.bytes(id)") private external fun jsBytes(id: Int): Promise<JsString>
@JsFun("(id, ov, pages, mats, flat, form) => PdfBridge.applyOverlay(id, ov, pages, mats, flat, form)") private external fun jsOverlay(id: Int, ov: String, pages: String, mats: String, flat: String, form: String): Promise<JsString>
@JsFun("(id, i) => PdfBridge.formFields(id, i)") private external fun jsFields(id: Int, i: Int): Promise<JsString>
@JsFun("(id, op, i) => PdfBridge.pageOp(id, op, i)") private external fun jsPageOp(id: Int, op: String, i: Int): Promise<JsString>
@JsFun("(id) => PdfBridge.close(id)") private external fun jsClose(id: Int)

/** pdf.js renders and reads, pdf-lib writes; Kotlin owns everything else. Data crosses as base64 text. */
class WebEngine : PdfEngine {
    override suspend fun open(bytes: ByteArray, password: String?): PdfDocument {
        val o = Json.parseToJsonElement(jsOpen(Base64.encode(bytes), password ?: "").await<JsString>().toString()).jsonObject
        if (o["password"] != null) throw PasswordRequired(o["wrong"]!!.jsonPrimitive.boolean)
        return WebDoc(o["id"]!!.jsonPrimitive.int, o["count"]!!.jsonPrimitive.int, o["enc"]?.jsonPrimitive?.boolean == true)
    }
}

private class WebDoc(private val id: Int, override val pageCount: Int, private val encrypted: Boolean) : PdfDocument {
    override val keepsPassword: Boolean get() = !encrypted
    override val saveNote: String? get() = if (encrypted) "Saved as an unprotected copy with pages as images (browsers can't re-encrypt). Use the Android app to keep the password." else null

    override suspend fun formFields(index: Int): List<RawField> =
        Json.parseToJsonElement(jsFields(id, index).await<JsString>().toString()).jsonArray.map { e ->
            val o = e.jsonObject; val r = o["r"]!!.jsonArray
            RawField(o["n"]!!.jsonPrimitive.content, o["k"]!!.jsonPrimitive.int, o["v"]!!.jsonPrimitive.content, o["o"]!!.jsonArray.map { it.jsonPrimitive.content },
                o["m"]!!.jsonPrimitive.boolean, r[0].jsonPrimitive.float, r[1].jsonPrimitive.float, r[2].jsonPrimitive.float, r[3].jsonPrimitive.float)
        }

    override suspend fun pageInfo(index: Int): PageInfo {
        val o = Json.parseToJsonElement(jsPageInfo(id, index).await<JsString>().toString()).jsonObject
        fun f(k: String) = o[k]!!.jsonPrimitive.float
        return PageInfo(f("w"), f("h"), o["rot"]!!.jsonPrimitive.int, f("bx"), f("by"), f("rw"), f("rh"))
    }

    override suspend fun render(index: Int, pixelWidth: Int): ImageBitmap {
        val b64 = jsRender(id, index, pixelWidth).await<JsString>().toString()
        return Image.makeFromEncoded(Base64.decode(b64)).toComposeImageBitmap()
    }

    override suspend fun textRuns(index: Int): List<TextRun> {
        val arr = Json.parseToJsonElement(jsTextRuns(id, index).await<JsString>().toString()).jsonArray
        return arr.mapIndexed { k, e ->
            val o = e.jsonObject
            TextRun("$index:$k", o["t"]!!.jsonPrimitive.content, o["x"]!!.jsonPrimitive.float, o["y"]!!.jsonPrimitive.float, o["w"]!!.jsonPrimitive.float, o["s"]!!.jsonPrimitive.float,
                when (o["f"]!!.jsonPrimitive.int) { 2 -> Family.MONO; 1 -> Family.SERIF; else -> Family.SANS }, o["b"]!!.jsonPrimitive.int == 1, o["i"]?.jsonPrimitive?.int == 1)
        }
    }

    override suspend fun bytes(): ByteArray = Base64.decode(jsBytes(id).await<JsString>().toString())

    override suspend fun applyOverlay(overlay: ByteArray, pageIndices: List<Int>, flatten: Set<Int>, form: Map<String, String>): ByteArray {
        val mats = JsonArray(pageIndices.map { i -> JsonArray(placementMatrix(pageInfo(i)).map { JsonPrimitive(it) }) }).toString()
        val pages = JsonArray(pageIndices.map { JsonPrimitive(it) }).toString()
        val flat = JsonArray(flatten.sorted().map { JsonPrimitive(it) }).toString()
        val formJson = JsonObject(form.mapValues { JsonPrimitive(it.value) }).toString()
        return Base64.decode(jsOverlay(id, Base64.encode(overlay), pages, mats, flat, formJson).await<JsString>().toString())
    }

    override suspend fun pageOp(op: PageOp, index: Int): ByteArray =
        Base64.decode(jsPageOp(id, when (op) { PageOp.ROTATE -> "rotate"; PageOp.DELETE -> "delete"; PageOp.BLANK_AFTER -> "blank" }, index).await<JsString>().toString())

    override fun close() = jsClose(id)
}
