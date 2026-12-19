package app.pdfeditor

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

private val BG = Color(0xFF1E293B); private val BAR = Color(0xFF0F172A); private val BTN = Color(0xFF334155); private val BLUE = Color(0xFF2563EB)
private val PALETTE = listOf(Rgb(0f, 0f, 0f), Rgb(0.88f, 0.11f, 0.28f), Rgb(0.98f, 0.45f, 0.09f), Rgb(1f, 0.9f, 0.2f), Rgb(0.13f, 0.65f, 0.3f),
    Rgb(0.15f, 0.39f, 0.92f), Rgb(0.55f, 0.27f, 0.9f), Rgb(0.5f, 0.5f, 0.5f), Rgb(1f, 1f, 1f))

@Composable
fun App(onReady: suspend (EditorState) -> Unit = {}) {
    MaterialTheme(colorScheme = darkColorScheme(primary = BLUE)) {
        val scope = rememberCoroutineScope()
        val st = remember { EditorState(scope) }
        LaunchedEffect(Unit) { onReady(st) }
        Column(Modifier.fillMaxSize().background(BG).windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBar(st)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (st.doc == null) EmptyScreen(st) else PageList(st)
                st.message?.let { m -> Toast(m) { st.message = null } }
                if (st.busy) Surface(Modifier.align(Alignment.TopCenter).padding(10.dp), shape = RoundedCornerShape(10.dp), color = BAR) { Text("Working…", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Color.White) }
            }
            if (st.doc != null) { PropsBar(st); ToolBar(st) }
        }
        Dialogs(st)
    }
}

@Composable private fun Toast(msg: String, dismiss: () -> Unit) {
    LaunchedEffect(msg) { delay(3800); dismiss() }
    Box(Modifier.fillMaxSize().padding(bottom = 16.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(10.dp), color = BAR, shadowElevation = 6.dp, modifier = Modifier.padding(horizontal = 16.dp).clickable { dismiss() }) {
            Text(msg, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = Color.White, fontSize = 14.sp)
        }
    }
}

@Composable private fun Btn(label: String, primary: Boolean = false, danger: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick, modifier, enabled = enabled, shape = RoundedCornerShape(10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (danger) Color(0xFFB91C1C) else if (primary) BLUE else BTN, contentColor = Color.White,
            disabledContainerColor = BTN.copy(alpha = 0.4f), disabledContentColor = Color.White.copy(alpha = 0.4f))) { Text(label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}

@Composable private fun TopBar(st: EditorState) {
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().background(BAR).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Btn("Open") { scope.launch { pickFile(PickKind.PDF)?.let { st.openFile(it.bytes, it.name) } } }
        Text(if (st.doc == null) "No file" else st.fileName, Modifier.weight(1f), color = Color(0xFF94A3B8), fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center)
        if (st.doc != null) { Btn("−") { st.zoom = (st.zoom / 1.25f).coerceAtLeast(0.6f) }; Btn("+") { st.zoom = (st.zoom * 1.25f).coerceAtMost(3.5f) } }
        Btn("Save", primary = true, enabled = st.doc != null && !st.busy) { st.save() }
    }
}

@Composable private fun EmptyScreen(st: EditorState) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Edit anything in a PDF", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Change text and numbers, draw, highlight, erase, add shapes and images.", Modifier.padding(vertical = 14.dp), color = Color(0xFFCBD5E1), textAlign = TextAlign.Center)
        Btn("Open PDF", primary = true) { scope.launch { pickFile(PickKind.PDF)?.let { st.openFile(it.bytes, it.name) } } }
    }
}

@Composable private fun PageList(st: EditorState) {
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pageW = androidx.compose.ui.unit.min(maxWidth - 20.dp, 900.dp) * st.zoom
        val list = rememberLazyListState(); val hs = rememberScrollState(); val boxW = maxWidth
        LaunchedEffect(Unit) { st.panBy = { dx, dy -> scope.launch { list.scrollBy(-dy); hs.scrollBy(-dx) } } }
        Box(Modifier.fillMaxSize().horizontalScroll(hs)) {
            LazyColumn(Modifier.width(if (pageW + 20.dp > boxW) pageW + 20.dp else boxW), state = list, horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(st.pages, key = { i, _ -> "${st.docVersion}-$i" }) { i, info -> PageView(st, i, info, pageW) }
            }
        }
    }
}

// ---------------- tools ----------------
private class ToolDef(val tool: Tool?, val label: String)
private val TOOLS = listOf(ToolDef(Tool.SELECT, "Select"), ToolDef(Tool.TEXT, "Text"), ToolDef(Tool.PEN, "Draw"), ToolDef(Tool.HIGHLIGHT, "Highlight"), ToolDef(Tool.ERASE, "Erase"),
    ToolDef(Tool.RECT, "Box"), ToolDef(Tool.ELLIPSE, "Circle"), ToolDef(Tool.LINE, "Line"), ToolDef(Tool.ARROW, "Arrow"), ToolDef(null, "Image"))

@Composable private fun ToolBar(st: EditorState) {
    val scope = rememberCoroutineScope()
    LazyRow(Modifier.fillMaxWidth().background(BAR).padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(TOOLS.size + 2) { n ->
            when {
                n < TOOLS.size -> { val d = TOOLS[n]; ToolButton(d.label, d.tool?.let { st.tool == it && st.selected() == null || st.tool == it } ?: false, d.tool) {
                    if (d.tool == null) scope.launch { pickFile(PickKind.IMAGE)?.let { st.addImage(it.bytes) } } else { st.chooseTool(d.tool); if (d.tool == Tool.TEXT) st.toast("Tap any text to change it, or tap empty space to add text") }
                } }
                n == TOOLS.size -> ToolButton("Undo", false, null, enabled = st.canUndo) { st.undo() }
                else -> ToolButton("More", false, null) { st.menuOpen = true }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.items(count: Int, content: @Composable (Int) -> Unit) = items(count) { content(it) }

@Composable private fun ToolButton(label: String, on: Boolean, tool: Tool?, enabled: Boolean = true, onClick: () -> Unit) {
    Column(Modifier.width(66.dp).background(if (on) BLUE else BTN, RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        ToolIcon(label, if (enabled) Color.White else Color.White.copy(alpha = 0.35f))
        Text(label, color = if (enabled) Color.White else Color.White.copy(alpha = 0.35f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable private fun ToolIcon(name: String, c: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width; val s = Stroke(2.2f * density, cap = StrokeCap.Round)
        fun p(x: Float, y: Float) = Offset(x * w, y * w)
        when (name) {
            "Select" -> { val pa = Path().apply { moveTo(w * .25f, w * .15f); lineTo(w * .25f, w * .8f); lineTo(w * .45f, w * .62f); lineTo(w * .62f, w * .9f); lineTo(w * .72f, w * .84f); lineTo(w * .56f, w * .57f); lineTo(w * .8f, w * .55f); close() }; drawPath(pa, c) }
            "Text" -> { drawLine(c, p(.2f, .2f), p(.8f, .2f), 2.6f * density); drawLine(c, p(.5f, .2f), p(.5f, .85f), 2.6f * density) }
            "Draw" -> { val pa = Path().apply { moveTo(w * .12f, w * .75f); cubicTo(w * .3f, w * .1f, w * .45f, w * 1f, w * .6f, w * .45f); cubicTo(w * .7f, w * .2f, w * .8f, w * .35f, w * .9f, w * .25f) }; drawPath(pa, c, style = s) }
            "Highlight" -> { drawRect(c.copy(alpha = .55f), p(.12f, .4f), Size(w * .76f, w * .3f)); drawLine(c, p(.12f, .82f), p(.88f, .82f), 2f * density) }
            "Erase" -> { drawRect(c, p(.18f, .3f), Size(w * .64f, w * .4f), style = s); drawLine(c, p(.18f, .5f), p(.82f, .5f), 1.5f * density) }
            "Box" -> drawRect(c, p(.15f, .25f), Size(w * .7f, w * .5f), style = s)
            "Circle" -> drawOval(c, p(.15f, .22f), Size(w * .7f, w * .56f), style = s)
            "Line" -> drawLine(c, p(.15f, .8f), p(.85f, .2f), 2.4f * density, StrokeCap.Round)
            "Arrow" -> { drawLine(c, p(.15f, .8f), p(.82f, .22f), 2.4f * density, StrokeCap.Round); drawLine(c, p(.82f, .22f), p(.58f, .24f), 2.4f * density, StrokeCap.Round); drawLine(c, p(.82f, .22f), p(.8f, .46f), 2.4f * density, StrokeCap.Round) }
            "Image" -> { drawRect(c, p(.12f, .2f), Size(w * .76f, w * .6f), style = s); drawCircle(c, w * .08f, p(.35f, .4f)); val pa = Path().apply { moveTo(w * .15f, w * .75f); lineTo(w * .42f, w * .5f); lineTo(w * .6f, w * .66f); lineTo(w * .72f, w * .56f); lineTo(w * .86f, w * .75f) }; drawPath(pa, c, style = Stroke(1.8f * density)) }
            "Undo" -> { val pa = Path().apply { moveTo(w * .8f, w * .75f); cubicTo(w * .8f, w * .4f, w * .55f, w * .35f, w * .28f, w * .4f) }; drawPath(pa, c, style = s); drawLine(c, p(.15f, .4f), p(.35f, .22f), 2.4f * density, StrokeCap.Round); drawLine(c, p(.15f, .4f), p(.36f, .58f), 2.4f * density, StrokeCap.Round) }
            else -> { for (i in 0..2) drawCircle(c, w * .07f, p(.2f + i * .3f, .5f)) }
        }
    }
}

// ---------------- properties ----------------
@Composable private fun Swatches(current: Rgb?, onPick: (Rgb) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (c in PALETTE) Box(Modifier.size(28.dp).background(c.c(), CircleShape).border(if (c == current) 3.dp else 1.dp, if (c == current) BLUE else Color(0xFF64748B), CircleShape).clickable { onPick(c) })
    }
}

@Composable private fun PropsBar(st: EditorState) {
    val o = st.selected()
    val kind = when { o != null -> when (o) { is TextObj -> "text"; is ImgObj -> "img"; is LineObj -> "line"; is InkObj -> "pen"; is ShapeObj -> if (o.cover) "cover" else if (o.alpha < 1f) "hl" else "shape" }
        else -> when (st.tool) { Tool.PEN -> "pen"; Tool.HIGHLIGHT -> "hl"; Tool.ERASE -> "none"; Tool.RECT, Tool.ELLIPSE -> "shape"; Tool.LINE, Tool.ARROW -> "line"; else -> "none" } }
    if (kind == "none" && o == null) return
    val c = st.cfg
    val stroke = when (o) { is TextObj -> o.color; is LineObj -> o.color; is InkObj -> o.color; is ShapeObj -> o.stroke ?: c.stroke; else -> c.stroke }
    val fill = (o as? ShapeObj)?.fill ?: if (st.tool == Tool.HIGHLIGHT) c.hl else c.fill
    val fillOn = if (o is ShapeObj) o.fill != null else c.fillOn
    val sw = when (o) { is ShapeObj -> o.sw; is LineObj -> o.sw; is InkObj -> o.sw; else -> c.sw }
    Column(Modifier.fillMaxWidth().background(BG).padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (kind in setOf("text", "line", "pen", "shape")) { Text("Color", color = Color.White, fontSize = 13.sp); Swatches(stroke) { st.setStroke(it) } }
            if (kind == "hl") { Text("Color", color = Color.White, fontSize = 13.sp); Swatches(fill) { st.setFill(it) } }
            if (kind == "cover") { Text("Fill", color = Color.White, fontSize = 13.sp); Swatches(fill) { st.setFill(it) } }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (kind in setOf("line", "pen", "shape")) { for (w in listOf(1f, 2f, 4f, 8f)) Chip("${w.toInt()}", sw == w) { st.setWidth(w) } }
            if (kind == "shape") { Text("Fill", color = Color.White, fontSize = 13.sp); Switch(fillOn, { st.setFillOn(it) }); if (fillOn) Swatches(fill) { st.setFill(it) } }
            if (o != null) { Btn("Delete", danger = true) { st.remove(o.id) }; Btn("Done") { st.select(null) } }
        }
    }
}

@Composable private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(width = 44.dp, height = 34.dp).background(if (on) BLUE else BTN, RoundedCornerShape(8.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Text(label, color = Color.White, fontSize = 14.sp) }
}

// ---------------- dialogs ----------------
@Composable private fun Dialogs(st: EditorState) {
    val scope = rememberCoroutineScope()
    val req = st.dialog
    if (req != null) {
        if (usesNativeTextDialog) LaunchedEffect(req) { st.dialogResult(req, nativeTextDialog(req.init)) }
        else TextDialog(req.init) { st.dialogResult(req, it) }
    }
    st.passwordAsk?.let { cb -> PasswordDialog(cb) }
    st.fieldAsk?.let { f -> FieldDialog(st, f) }
    if (st.menuOpen) Dialog(onDismissRequest = { st.menuOpen = false }) {
        Surface(shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("More", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Rotate page", Modifier.weight(1f)) { st.menuOpen = false; st.pageOp(PageOp.ROTATE) }; Btn("Blank page after", Modifier.weight(1f)) { st.menuOpen = false; st.pageOp(PageOp.BLANK_AFTER) } }
                Btn("Delete this page", danger = true, modifier = Modifier.fillMaxWidth()) { st.menuOpen = false; st.pageOp(PageOp.DELETE) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Flatten edited pages", color = Color.Black, fontWeight = FontWeight.SemiBold); Text("Makes them images so the original text is gone for good (not searchable).", color = Color(0xFF475569), fontSize = 12.sp) }
                    Switch(st.flatten, { st.flatten = it })
                }
                Btn("Open another PDF", modifier = Modifier.fillMaxWidth()) { st.menuOpen = false; scope.launch { pickFile(PickKind.PDF)?.let { st.openFile(it.bytes, it.name) } } }
                Text("Page actions apply to the page you last touched (page ${st.currentPage + 1}).", color = Color(0xFF475569), fontSize = 12.sp)
                Btn("Close", primary = true, modifier = Modifier.fillMaxWidth()) { st.menuOpen = false }
            }
        }
    }
}

@Composable private fun Btn(label: String, modifier: Modifier, onClick: () -> Unit) = Btn(label, false, false, true, modifier, onClick)

@Composable private fun PasswordDialog(cb: (String?) -> Unit) {
    var pw by remember { mutableStateOf("") }
    Dialog(onDismissRequest = { cb(null) }) {
        Surface(shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Password required", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text("Password") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Cancel") { cb(null) }; Btn("Open", primary = true) { cb(pw) } }
            }
        }
    }
}

@Composable private fun TextDialog(init: TextDialogInit, onResult: (TextDialogResult?) -> Unit) {
    var text by remember { mutableStateOf(init.text) }
    var size by remember { mutableStateOf(init.size) }
    var color by remember { mutableStateOf(init.color) }
    var family by remember { mutableStateOf(init.family) }
    var bold by remember { mutableStateOf(init.bold) }
    fun result(a: DialogAction) = TextDialogResult(a, text, size, color, family, bold)
    Dialog(onDismissRequest = { onResult(null) }) {
        Surface(shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(init.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Size", color = Color.Black); Btn("−") { size = (size - 1f).coerceAtLeast(4f) }
                    Text(((size * 10).toInt() / 10f).toString(), color = Color.Black, modifier = Modifier.width(44.dp), textAlign = TextAlign.Center); Btn("+") { size = (size + 1f).coerceAtMost(200f) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) { Swatches(color) { color = it } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    for ((f, l) in listOf(Family.SANS to "Sans", Family.SERIF to "Serif", Family.MONO to "Mono")) FilterChip(family == f, { family = f }, { Text(l) })
                    FilterChip(bold, { bold = !bold }, { Text("Bold") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (init.canErase) Btn(init.eraseLabel, danger = true) { onResult(result(DialogAction.ERASE)) }
                    if (init.canMove) Btn("Move") { onResult(result(DialogAction.MOVE)) }
                    Btn("Cancel") { onResult(null) }
                    Btn("Apply", primary = true) { onResult(result(DialogAction.APPLY)) }
                }
            }
        }
    }
}

@Composable private fun FieldDialog(st: EditorState, f: FormField) {
    var text by remember { mutableStateOf(st.valueOf(f)) }
    Dialog(onDismissRequest = { st.fieldAsk = null }) {
        Surface(shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(f.name.ifBlank { "Form field" }, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                if (f.kind == FIELD_CHOICE) {
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(f.options) { _, o -> Btn(o, o == st.valueOf(f), false, true, Modifier.fillMaxWidth()) { st.setField(f, o) } }
                    }
                    Btn("Cancel") { st.fieldAsk = null }
                } else {
                    OutlinedTextField(text, { text = it }, singleLine = !f.multiline, label = { Text("Value") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Cancel") { st.fieldAsk = null }; Btn("Apply", primary = true) { st.setField(f, text) } }
                }
            }
        }
    }
}
