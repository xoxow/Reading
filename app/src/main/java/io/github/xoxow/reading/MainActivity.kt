package io.github.xoxow.reading

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import io.github.xoxow.reading.reflow.Box
import io.github.xoxow.reading.reflow.DisplayOverrides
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** MuPDF 전용 스레드. 문서 하나를 여러 스레드가 동시에 만지지 않게 한다. */
val MuPdfThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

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

/** 사용자 보정 파일: 책마다 하나(앱 데이터 폴더). */
private fun overridesFile(context: Context, bookId: String) =
    File(File(context.filesDir, "overrides").apply { mkdirs() }, "$bookId.txt")

@Composable
private fun ReaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var session by remember { mutableStateOf<PdfSession?>(null) }
    var fileName by remember { mutableStateOf("") }
    var bookId by remember { mutableStateOf("") }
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

    // 사용자 보정(이미지로 보기 / 글로 보기). 바뀔 때마다 version을 올려 화면을 다시 그린다
    var overrides by remember { mutableStateOf(DisplayOverrides()) }
    var overridesVersion by remember { mutableIntStateOf(0) }

    // [원본] 보기와 확대 보기
    val listState = rememberLazyListState()
    var original by remember { mutableStateOf(false) }
    var originalState by remember { mutableStateOf(LazyListState()) }
    var pendingScroll by remember { mutableStateOf<Int?>(null) }
    var zoom by remember { mutableStateOf<Zoom?>(null) }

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

    /** 리플로우 화면에서 지금 보고 있는 원본 쪽. */
    fun currentPage(): Int {
        val i = listState.firstVisibleItemIndex.coerceAtMost(blocks.lastIndex)
        return if (i >= 0) blocks[i].page else ((startText.toIntOrNull() ?: 1) - 1).coerceAtLeast(0)
    }

    fun openOriginal(page: Int) {
        originalState = LazyListState(firstVisibleItemIndex = page.coerceIn(0, (session?.pageCount ?: 1) - 1))
        original = true
    }

    fun closeOriginal() {
        // 원본에서 보던 쪽이 변환된 범위에 있으면 리플로우도 그 쪽으로
        val page = originalState.firstVisibleItemIndex
        val target = blocks.indexOfFirst { it is PageMarker && it.page == page }
        if (target >= 0) pendingScroll = target
        original = false
    }

    BackHandler(enabled = original) { closeOriginal() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = "여는 중…"
        scope.launch {
            val old = session
            session = null
            blocks = emptyList()
            original = false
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
                    withContext(Dispatchers.Main) { status = "글자층 검사 중…" }
                    // 깨진 글자층(ToUnicode)을 고친 사본이 있으면 그것을 연다
                    val prepared = BookImport.prepare(context, file, name)
                    val saved = overridesFile(context, prepared.bookId).takeIf { it.exists() }?.readText().orEmpty()
                    Triple(PdfSession(prepared.path), prepared, DisplayOverrides.parse(saved))
                }
            }
            opened.onSuccess { (s, prepared, o) ->
                session = s
                fileName = name
                bookId = prepared.bookId
                overrides = o
                overridesVersion++
                val n = o.entries.size
                status = "$fileName · ${s.pageCount}쪽." + (prepared.note?.let { " $it." } ?: "") +
                    (if (n > 0) " 표시 보정 ${n}개." else "") + " 범위를 정하고 [변환]을 누르세요."
            }.onFailure { status = "열기 실패: ${it.message}" }
            busy = false
        }
    }

    fun setMode(block: Block, mode: io.github.xoxow.reading.reflow.DisplayMode?) {
        // 자동과 같은 방식을 고르면 보정을 지운다
        overrides.set(block, mode?.takeIf { it != autoMode(block) })
        overridesVersion++
        if (bookId.isNotEmpty()) runCatching { overridesFile(context, bookId).writeText(overrides.serialize()) }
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
                    val failed = mutableSetOf<Int>()
                    for ((n, i) in range.withIndex()) {
                        withContext(Dispatchers.Main) {
                            status = "분석 중 ${n + 1}/${range.count()}"
                        }
                        // 한 쪽이 실패해도 나머지는 계속한다. 실패한 쪽은 원본 그림으로 보여 준다
                        runCatching { inputs += s.extract(i) }.onFailure { failed += i }
                    }
                    // 반복 요소(머리말·쪽번호)는 변환할 쪽들 전체를 보고 판단한다
                    val running = RunningElements.learn(inputs)
                    val pages = inputs.map { input ->
                        runCatching { PageReflow.reflow(input, running) }.getOrElse { wholePage(input.index, input.width, input.height) }
                    } + failed.map { i ->
                        val (w, h) = runCatching { s.pageSize(i) }.getOrDefault(612f to 792f)
                        wholePage(i, w, h)
                    }
                    Triple(inputs, pages.sortedBy { it.index }, failed.size)
                }
            }
            result.onSuccess { (inputs, pages, nFailed) ->
                lastInputs = inputs
                lastPages = pages
                blocks = Assembler.assemble(pages)
                removedByPage = pages.associate { r -> r.index to r.removed.map { it.text } }
                val nFig = pages.sumOf { r -> r.blocks.count { it is Figure } }
                val nRemoved = pages.sumOf { it.removed.size }
                status = "${range.first + 1}~${range.last + 1}쪽 변환 · 그림 ${nFig}개 · 버린 줄 ${nRemoved}개" +
                    (if (nFailed > 0) " · 변환 실패 ${nFailed}쪽(원본으로 표시)" else "") +
                    " · 길게 누르면 표시 방식 변경"
                showControls = false
                pendingScroll = 0
            }.onFailure { status = "변환 실패: ${it::class.simpleName}: ${it.message}" }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        // ── 상단 조작부 ──
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (fileName.isEmpty()) "원서 리더 · M2" else fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = session != null,
                    onClick = { if (original) closeOriginal() else openOriginal(currentPage()) },
                ) { Text(if (original) "리플로우" else "원본") }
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
                    Button(enabled = !busy && session != null, onClick = { original = false; convert() }) { Text("변환") }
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
            if (blocks.isNotEmpty() && !original) {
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
        if (s != null && original) {
            OriginalPages(s, originalState) { zoom = it }
        } else {
            LaunchedEffect(pendingScroll) {
                pendingScroll?.let {
                    listState.scrollToItem(it)
                    pendingScroll = null
                }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(blocks) { _, block ->
                    when (block) {
                        is PageMarker -> PageMarkerRow(
                            page = block.page,
                            errors = errors[block.page] ?: 0,
                            onError = { d -> errors[block.page] = ((errors[block.page] ?: 0) + d).coerceAtLeast(0) },
                            removed = if (showDiag) removedByPage[block.page].orEmpty() else emptyList(),
                            onOriginal = { openOriginal(block.page) },
                        )
                        is Heading -> Text(
                            block.text,
                            style = TextStyle(
                                fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                                fontSize = (fontSize + 3).sp, lineHeight = ((fontSize + 3) * 1.4f).sp,
                            ),
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp),
                        )
                        is Paragraph, is Figure -> if (s != null) {
                            @Suppress("UNUSED_VARIABLE") val v = overridesVersion // 보정이 바뀌면 다시 그린다
                            val chosen = overrides.modeFor(block)
                            BlockItem(
                                session = s,
                                block = block,
                                mode = chosen ?: autoMode(block),
                                overridden = chosen != null,
                                fontSize = fontSize,
                                showDiag = showDiag,
                                onZoom = { zoom = it },
                                onSetMode = { setMode(block, it) },
                                onOriginal = { openOriginal(it) },
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(80.dp)) }
            }
        }
    }

    val z = zoom
    val zs = session
    if (z != null && zs != null) ZoomDialog(zs, z) { zoom = null }
}

/** 변환에 실패한 쪽: 쪽 전체를 그림 하나로. */
private fun wholePage(index: Int, w: Float, h: Float) =
    PageResult(index, listOf(Figure(index, Box(0f, 0f, w, h), w)), emptyList())

@Composable
private fun PageMarkerRow(page: Int, errors: Int, onError: (Int) -> Unit, removed: List<String>, onOriginal: () -> Unit) {
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onOriginal) {
                Text("— 원본 ${page + 1}쪽 —", style = MaterialTheme.typography.labelSmall, color = faint)
            }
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

private fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "book.pdf"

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
        w.write("# GRAPHIC\tpage\tx0\ty0\tx1\ty1\n")
        for (p in inputs) {
            w.write("PAGE\t${p.index + 1}\t${f(p.width)}\t${f(p.height)}\n")
            for (l in p.lines) {
                val b = l.box
                w.write("LINE\t${p.index + 1}\t${f(b.x0)}\t${f(b.y0)}\t${f(b.x1)}\t${f(b.y1)}\t${f(l.baseline)}\t${f(l.size)}\t${clean(l.text)}\n")
            }
            for (g in p.graphics.take(2000)) {
                w.write("GRAPHIC\t${p.index + 1}\t${f(g.x0)}\t${f(g.y0)}\t${f(g.x1)}\t${f(g.y1)}\n")
            }
        }
        w.write("# RESULT\n")
        for (r in pages) {
            for (l in r.removed) w.write("REMOVED\t${r.index + 1}\t${clean(l.text)}\n")
            for (b in r.blocks) {
                val desc = when (b) {
                    is Heading -> "HEADING\t${clean(b.text)}"
                    is Paragraph -> "PARA\tnew=${b.startsNew} cont=${b.continuesToNext}\t${clean(b.text).take(80)}"
                    is Figure -> "FIGURE\t${f(b.box.x0)},${f(b.box.y0)},${f(b.box.x1)},${f(b.box.y1)}\t${clean(b.text).take(80)}"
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
