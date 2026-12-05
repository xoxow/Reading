package io.github.xoxow.reading

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.em
import io.github.xoxow.reading.reflow.INLINE_MARK
import io.github.xoxow.reading.reflow.InlineMath
import kotlin.math.max
import kotlin.math.min
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import io.github.xoxow.reading.pdf.BookImport
import io.github.xoxow.reading.pdf.PdfSession
import io.github.xoxow.reading.reflow.Assembler
import io.github.xoxow.reading.reflow.Block
import io.github.xoxow.reading.reflow.Figure
import io.github.xoxow.reading.reflow.Heading
import io.github.xoxow.reading.reflow.PageInput
import io.github.xoxow.reading.reflow.PageMarker
import io.github.xoxow.reading.reflow.PageReflow
import io.github.xoxow.reading.reflow.PageResult
import io.github.xoxow.reading.reflow.Paragraph
import io.github.xoxow.reading.reflow.RunningElements
import io.github.xoxow.reading.update.UpdateInfo
import io.github.xoxow.reading.update.Updater
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** MuPDF 전용 스레드. 문서 하나를 여러 스레드가 동시에 만지지 않게 한다. */
val MuPdfThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

/** 그림 조각 캐시(최대 약 64MB). */
private val figureCache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ReaderScreen()
                }
            }
        }
    }
}

@Composable
private fun ReaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var session by remember { mutableStateOf<PdfSession?>(null) }
    var fileName by remember { mutableStateOf("") }
    var startText by remember { mutableStateOf("1") }
    var countText by remember { mutableStateOf("20") }
    var status by remember { mutableStateOf("PDF를 열고 변환할 쪽 범위를 정하세요.") }
    var busy by remember { mutableStateOf(false) }
    var blocks by remember { mutableStateOf<List<Block>>(emptyList()) }
    var removedByPage by remember { mutableStateOf<Map<Int, List<String>>>(emptyMap()) }
    var lastInputs by remember { mutableStateOf<List<PageInput>>(emptyList()) }
    var lastPages by remember { mutableStateOf<List<PageResult>>(emptyList()) }
    var showDiag by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var fontSize by remember { mutableStateOf(19f) }
    val errors = remember { mutableStateMapOf<Int, Int>() }

    // 앱 안 업데이트: 켤 때 한 번 확인한다
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateApk by remember { mutableStateOf<File?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { update = Updater.check(context) }

    fun runUpdate() {
        val info = update ?: return
        updating = true
        scope.launch {
            runCatching {
                val apk = updateApk ?: Updater.download(context, info) { f ->
                    updateStatus = if (f < 0) "받는 중…" else "받는 중 ${(f * 100).toInt()}%"
                }.also { updateApk = it }
                updateStatus = if (Updater.install(context, apk)) {
                    "설치 화면에서 [업데이트]를 누르세요."
                } else {
                    "이 앱의 '설치 허용'을 켠 뒤 돌아와 [업데이트]를 다시 누르세요."
                }
            }.onFailure { updateStatus = "업데이트 실패: ${it.message}" }
            updating = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = "여는 중…"
        scope.launch {
            val old = session
            session = null
            blocks = emptyList()
            errors.clear()
            figureCache.evictAll()
            val name = displayName(context, uri)
            val opened = withContext(MuPdfThread) {
                runCatching {
                    old?.close()
                    val file = File(context.cacheDir, "book.pdf")
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    withContext(kotlinx.coroutines.Dispatchers.Main) { status = "글자층 검사 중…" }
                    // 깨진 글자층(ToUnicode)을 고친 사본이 있으면 그것을 연다
                    val prepared = BookImport.prepare(context, file, name)
                    PdfSession(prepared.path) to prepared.note
                }
            }
            opened.onSuccess { (s, note) ->
                session = s
                fileName = name
                status = "$fileName · ${s.pageCount}쪽." + (note?.let { " $it." } ?: "") + " 범위를 정하고 [변환]을 누르세요."
            }.onFailure { status = "열기 실패: ${it.message}" }
            busy = false
        }
    }

    fun convert() {
        val s = session ?: return
        val start = (startText.toIntOrNull() ?: 1).coerceIn(1, s.pageCount)
        val count = (countText.toIntOrNull() ?: 20).coerceIn(1, 60)
        val range = (start - 1) until minOf(s.pageCount, start - 1 + count)
        busy = true
        errors.clear()
        figureCache.evictAll()
        scope.launch {
            val result = withContext(MuPdfThread) {
                runCatching {
                    val inputs = mutableListOf<PageInput>()
                    for ((n, i) in range.withIndex()) {
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            status = "분석 중 ${n + 1}/${range.count()}"
                        }
                        inputs += s.extract(i)
                    }
                    // 반복 요소(머리말·쪽번호)는 변환할 쪽들 전체를 보고 판단한다
                    val running = RunningElements.learn(inputs)
                    val pages: List<PageResult> = inputs.map { PageReflow.reflow(it, running) }
                    inputs to pages
                }
            }
            result.onSuccess { (inputs, pages) ->
                lastInputs = inputs
                lastPages = pages
                blocks = Assembler.assemble(pages)
                removedByPage = pages.associate { r -> r.index to r.removed.map { it.text } }
                val nFig = pages.sumOf { r -> r.blocks.count { it is Figure } }
                val nRemoved = pages.sumOf { it.removed.size }
                status = "${range.first + 1}~${range.last + 1}쪽 변환 · 그림 ${nFig}개 · 버린 줄 ${nRemoved}개"
                showControls = false
            }.onFailure { status = "변환 실패: ${it::class.simpleName}: ${it.message}" }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        // ── 상단 조작부 ──
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (fileName.isEmpty()) "원서 리더 · M1" else fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { fontSize = (fontSize - 1f).coerceAtLeast(14f) }) { Text("가−") }
                TextButton(onClick = { fontSize = (fontSize + 1f).coerceAtMost(30f) }) { Text("가+") }
                TextButton(onClick = { showControls = !showControls }) { Text(if (showControls) "접기" else "설정") }
            }
            update?.let { info ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        updateStatus ?: "새 버전 #${info.versionCode} (${info.commit})이 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(enabled = !updating, onClick = { runUpdate() }) { Text("업데이트") }
                }
            }
            if (showControls) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !busy, onClick = { picker.launch(arrayOf("application/pdf")) }) { Text("PDF 열기") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = startText, onValueChange = { startText = it.filter(Char::isDigit) },
                        label = { Text("시작 쪽") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(84.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(
                        value = countText, onValueChange = { countText = it.filter(Char::isDigit) },
                        label = { Text("쪽 수") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(72.dp),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(enabled = !busy && session != null, onClick = { convert() }) { Text("변환") }
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = showDiag, onClick = { showDiag = !showDiag }, label = { Text("진단 보기") })
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        enabled = lastInputs.isNotEmpty(),
                        onClick = { shareDiagnostics(context, fileName, lastInputs, lastPages) },
                    ) { Text("진단 내보내기") }
                }
            }
            Text(status, style = MaterialTheme.typography.bodySmall)
            if (blocks.isNotEmpty()) {
                val pagesShown = blocks.count { it is PageMarker }
                val total = errors.values.sum()
                Text(
                    "기록한 오류 ${total}개 / ${pagesShown}쪽 = 쪽당 " +
                        String.format(Locale.US, "%.2f", total.toFloat() / maxOf(pagesShown, 1)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        HorizontalDivider()

        // ── 본문 ──
        val s = session
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(blocks) { _, block ->
                when (block) {
                    is PageMarker -> PageMarkerRow(
                        page = block.page,
                        errors = errors[block.page] ?: 0,
                        onError = { d -> errors[block.page] = ((errors[block.page] ?: 0) + d).coerceAtLeast(0) },
                        removed = if (showDiag) removedByPage[block.page].orEmpty() else emptyList(),
                    )
                    is Heading -> Text(
                        block.text,
                        style = TextStyle(
                            fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                            fontSize = (fontSize + 3).sp, lineHeight = ((fontSize + 3) * 1.4f).sp,
                        ),
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp),
                    )
                    is Paragraph -> ParagraphText(s, block, fontSize)
                    is Figure -> if (s != null) FigureView(s, block, showDiag)
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

/** 문단. 문장 속 수식(INLINE_MARK 자리)은 원본 쪽에서 잘라 낸 그림으로 글 속에 넣는다. */
@Composable
private fun ParagraphText(session: PdfSession?, block: Paragraph, fontSize: Float) {
    val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = fontSize.sp, lineHeight = (fontSize * LINE_HEIGHT).sp)
    val modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp)
    if (block.inlines.isEmpty() || session == null) {
        Text(block.text.replace(INLINE_MARK.toString(), "▢"), style = style, modifier = modifier)
        return
    }
    val text = buildAnnotatedString {
        var k = 0
        for (ch in block.text) {
            if (ch == INLINE_MARK && k < block.inlines.size) {
                appendInlineContent("m$k", "[수식]")
                k++
            } else {
                append(ch)
            }
        }
    }
    val inline = block.inlines.mapIndexed { i, m ->
        // 책의 글자 높이(글리프 상자)는 글꼴 크기의 약 1.15배. 줄 높이를 넘으면 윗줄과 겹치므로 줄 높이 안으로 줄인다
        val scale = min(INLINE_SCALE, INLINE_MAX_EM / max(m.heightEm, 0.01f))
        "m$i" to InlineTextContent(
            Placeholder((m.widthEm * scale).em, (m.heightEm * scale).em, PlaceholderVerticalAlign.TextCenter),
        ) { InlineMathImage(session, m, fontSize * m.widthEm * scale) }
    }.toMap()
    Text(text, inlineContent = inline, style = style, modifier = modifier)
}

@Composable
private fun InlineMathImage(session: PdfSession, m: InlineMath, widthSp: Float) {
    val invert = if (isSystemInDarkTheme()) ColorFilter.colorMatrix(INVERT) else null
    val widthPx = with(LocalDensity.current) { widthSp.sp.toPx() }.toInt().coerceAtLeast(1)
    val key = "i:${m.page}:${m.box}:$widthPx"
    val bmp by produceState<Bitmap?>(figureCache.get(key), key) {
        if (value == null) {
            value = withContext(MuPdfThread) {
                runCatching { session.renderCrop(m.page, m.box, widthPx) }.getOrNull()
            }?.also { figureCache.put(key, it) }
        }
    }
    bmp?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = "수식",
            contentScale = ContentScale.FillBounds,
            colorFilter = invert,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private const val LINE_HEIGHT = 1.6f
private const val INLINE_SCALE = 1.15f
private const val INLINE_MAX_EM = 1.55f

@Composable
private fun PageMarkerRow(page: Int, errors: Int, onError: (Int) -> Unit, removed: List<String>) {
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("— 원본 ${page + 1}쪽 —", style = MaterialTheme.typography.labelSmall, color = faint)
            Spacer(Modifier.weight(1f))
            Text("오류 $errors", style = MaterialTheme.typography.labelSmall, color = faint)
            TextButton(onClick = { onError(-1) }) { Text("−", color = faint) }
            TextButton(onClick = { onError(+1) }) { Text("+", color = faint) }
        }
        for (r in removed) {
            Text(
                "버림: $r",
                style = MaterialTheme.typography.labelSmall.copy(textDecoration = TextDecoration.LineThrough),
                color = faint,
            )
        }
    }
}

@Composable
private fun FigureView(session: PdfSession, fig: Figure, showDiag: Boolean) {
    // 어두운 화면에서는 흰 바탕 그림을 반전해 눈부심을 없앤다
    val invert = if (isSystemInDarkTheme()) ColorFilter.colorMatrix(INVERT) else null
    // 책에서 본문 폭 대비 그림 폭 비율을 화면에서도 유지한다
    val fraction = (fig.box.width / fig.bodyWidth).coerceIn(0.2f, 1f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val widthPx = with(LocalDensity.current) { (maxWidth * fraction).toPx() }.toInt().coerceAtLeast(1)
        val key = "${fig.page}:${fig.box}:$widthPx"
        val bmp by produceState<Bitmap?>(figureCache.get(key), key) {
            if (value == null) {
                value = withContext(MuPdfThread) {
                    runCatching { session.renderCrop(fig.page, fig.box, widthPx) }.getOrNull()
                }?.also { figureCache.put(key, it) }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val b = bmp
            if (b != null) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = "원본 ${fig.page + 1}쪽 그림",
                    contentScale = ContentScale.FillWidth,
                    colorFilter = invert,
                    modifier = Modifier.fillMaxWidth(fraction),
                )
            } else {
                Box(Modifier.fillMaxWidth(fraction).height(60.dp))
            }
            if (showDiag) {
                Text(
                    "그림 영역 ${fig.box.x0.toInt()},${fig.box.y0.toInt()} – ${fig.box.x1.toInt()},${fig.box.y1.toInt()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                )
            }
        }
    }
}

private fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "book.pdf"

private val INVERT = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )
)

/**
 * MuPDF가 뽑은 줄 정보와 변환 결과를 텍스트 파일로 만들어 공유한다.
 * 이 파일이 있으면 실제 책의 사례를 그대로 단위 테스트로 옮겨 규칙을 고칠 수 있다.
 */
private fun shareDiagnostics(context: Context, fileName: String, inputs: List<PageInput>, pages: List<PageResult>) {
    fun clean(t: String) = t.replace('\t', ' ').replace('\n', ' ')
    fun f(x: Float) = String.format(Locale.US, "%.1f", x)
    val dir = File(context.cacheDir, "diag").apply { mkdirs() }
    val file = File(dir, "reflow-diag.txt")
    file.bufferedWriter().use { w ->
        w.write("# reflow diagnostics · $fileName\n")
        w.write("# LINE\tpage\tx0\ty0\tx1\ty1\tbaseline\tsize\ttext\n")
        for (p in inputs) {
            w.write("PAGE\t${p.index + 1}\t${f(p.width)}\t${f(p.height)}\n")
            for (l in p.lines) {
                val b = l.box
                w.write("LINE\t${p.index + 1}\t${f(b.x0)}\t${f(b.y0)}\t${f(b.x1)}\t${f(b.y1)}\t${f(l.baseline)}\t${f(l.size)}\t${clean(l.text)}\n")
            }
        }
        w.write("# RESULT\n")
        for (r in pages) {
            for (l in r.removed) w.write("REMOVED\t${r.index + 1}\t${clean(l.text)}\n")
            for (b in r.blocks) {
                val desc = when (b) {
                    is Heading -> "HEADING\t${clean(b.text)}"
                    is Paragraph -> "PARA\tnew=${b.startsNew} cont=${b.continuesToNext}\t${clean(b.text).take(80)}"
                    is Figure -> "FIGURE\t${f(b.box.x0)},${f(b.box.y0)},${f(b.box.x1)},${f(b.box.y1)}"
                    is PageMarker -> "MARK"
                }
                w.write("${desc.substringBefore('\t')}\t${r.index + 1}\t${desc.substringAfter('\t')}\n")
            }
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "진단 파일 보내기"))
}
