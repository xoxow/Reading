package io.github.xoxow.reading

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.xoxow.reading.pdf.PdfSession
import io.github.xoxow.reading.reflow.Block
import io.github.xoxow.reading.reflow.Box as PdfBox
import io.github.xoxow.reading.reflow.DisplayMode
import io.github.xoxow.reading.reflow.Figure
import io.github.xoxow.reading.reflow.INLINE_MARK
import io.github.xoxow.reading.reflow.InlineMath
import io.github.xoxow.reading.reflow.Paragraph
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** 그림 조각 캐시(최대 약 64MB). */
internal val figureCache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

/** 확대해 볼 대상. box가 null이면 쪽 전체. */
data class Zoom(val page: Int, val box: PdfBox?)

private const val LINE_HEIGHT = 1.6f
private const val INLINE_SCALE = 1.15f
private const val INLINE_MAX_EM = 1.55f

internal val INVERT = ColorMatrix(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )
)

/** 블록의 기본 표시 방식: 문단은 글, 그림은 이미지. */
fun autoMode(block: Block): DisplayMode = if (block is Figure) DisplayMode.IMAGE else DisplayMode.TEXT

/**
 * 문단·그림 블록 하나. 길게 누르면 표시 방식 메뉴, 그림을 누르면 확대.
 * mode는 사용자 보정을 반영한 실제 표시 방식, overridden은 보정이 있는지.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BlockItem(
    session: PdfSession,
    block: Block,
    mode: DisplayMode,
    overridden: Boolean,
    fontSize: Float,
    showDiag: Boolean,
    onZoom: (Zoom) -> Unit,
    onSetMode: (DisplayMode?) -> Unit,
    onOriginal: (Int) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.fillMaxWidth().combinedClickable(
            interactionSource = interaction,
            indication = null,
            onLongClick = { menu = true },
            onClick = { if (block is Figure && mode == DisplayMode.IMAGE) onZoom(Zoom(block.page, block.box)) },
        )
    ) {
        when {
            block is Paragraph && mode == DisplayMode.TEXT -> ParagraphText(session, block, fontSize, onZoom)
            block is Paragraph -> Column {
                // 문단을 원본 그대로: 쪽마다 차지한 영역을 잘라 차례로
                for (src in block.sources) CropImage(session, src.page, src.box, 1f, showDiag) { onZoom(Zoom(src.page, src.box)) }
            }
            block is Figure && mode == DisplayMode.IMAGE -> CropImage(session, block.page, block.box, (block.box.width / block.bodyWidth).coerceIn(0.2f, 1f), showDiag, null)
            block is Figure -> Text(
                block.text.ifBlank { "(이 영역에는 글자가 없습니다)" },
                style = TextStyle(fontFamily = FontFamily.Serif, fontSize = fontSize.sp, lineHeight = (fontSize * LINE_HEIGHT).sp,
                    fontStyle = if (block.text.isBlank()) FontStyle.Italic else FontStyle.Normal),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val other = if (mode == DisplayMode.IMAGE) DisplayMode.TEXT else DisplayMode.IMAGE
            DropdownMenuItem(
                text = { Text(if (other == DisplayMode.IMAGE) "이미지로 보기" else "글로 보기") },
                onClick = { menu = false; onSetMode(other) },
            )
            if (overridden) {
                DropdownMenuItem(text = { Text("자동으로 되돌리기") }, onClick = { menu = false; onSetMode(null) })
            }
            DropdownMenuItem(text = { Text("원본 ${block.page + 1}쪽 보기") }, onClick = { menu = false; onOriginal(block.page) })
        }
    }
}

/** 문단. 문장 속 수식(INLINE_MARK 자리)은 원본 쪽에서 잘라 낸 그림으로 글 속에 넣는다. 그림을 누르면 확대. */
@Composable
private fun ParagraphText(session: PdfSession, block: Paragraph, fontSize: Float, onZoom: (Zoom) -> Unit) {
    val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = fontSize.sp, lineHeight = (fontSize * LINE_HEIGHT).sp)
    val modifier = Modifier.padding(horizontal = 20.dp, vertical = 7.dp)
    if (block.inlines.isEmpty()) {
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
        ) { InlineMathImage(session, m, fontSize * m.widthEm * scale) { onZoom(Zoom(m.page, m.box)) } }
    }.toMap()
    Text(text, inlineContent = inline, style = style, modifier = modifier)
}

@Composable
private fun InlineMathImage(session: PdfSession, m: InlineMath, widthSp: Float, onClick: () -> Unit) {
    val invert = if (isSystemInDarkTheme()) ColorFilter.colorMatrix(INVERT) else null
    val widthPx = with(LocalDensity.current) { widthSp.sp.toPx() }.toInt().coerceAtLeast(1)
    val bmp = rememberCrop(session, m.page, m.box, widthPx, "i")
    bmp?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = "수식",
            contentScale = ContentScale.FillBounds,
            colorFilter = invert,
            modifier = Modifier.fillMaxSize().clickable(onClick = onClick),
        )
    }
}

/** 원본 쪽의 box 영역을 잘라 화면 폭의 fraction만큼으로 보여 준다. */
@Composable
private fun CropImage(session: PdfSession, page: Int, box: PdfBox, fraction: Float, showDiag: Boolean, onClick: (() -> Unit)?) {
    // 어두운 화면에서는 흰 바탕 그림을 반전해 눈부심을 없앤다
    val invert = if (isSystemInDarkTheme()) ColorFilter.colorMatrix(INVERT) else null
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val widthPx = with(LocalDensity.current) { (maxWidth * fraction).toPx() }.toInt().coerceAtLeast(1)
        val bmp = rememberCrop(session, page, box, widthPx, "f")
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val m = Modifier.fillMaxWidth(fraction).let { if (onClick != null) it.clickable(onClick = onClick) else it }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "원본 ${page + 1}쪽 그림",
                    contentScale = ContentScale.FillWidth,
                    colorFilter = invert,
                    modifier = m,
                )
            } else {
                Box(m.aspectRatio(max(box.width, 1f) / max(box.height, 1f)))
            }
            if (showDiag) {
                Text(
                    "영역 ${box.x0.toInt()},${box.y0.toInt()} – ${box.x1.toInt()},${box.y1.toInt()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                )
            }
        }
    }
}

@Composable
private fun rememberCrop(session: PdfSession, page: Int, box: PdfBox, widthPx: Int, tag: String): Bitmap? {
    val key = "$tag:$page:$box:$widthPx"
    val bmp by produceState<Bitmap?>(figureCache.get(key), key) {
        if (value == null) {
            value = withContext(MuPdfThread) {
                runCatching { session.renderCrop(page, box, widthPx) }.getOrNull()
            }?.also { figureCache.put(key, it) }
        }
    }
    return bmp
}

/** [원본] 보기: 원래 PDF 쪽들을 화면 폭으로 그려 세로로 넘긴다. 쪽을 누르면 확대. */
@Composable
internal fun OriginalPages(session: PdfSession, state: LazyListState, onZoom: (Zoom) -> Unit) {
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(session.pageCount) { i ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("원본 ${i + 1}쪽", style = MaterialTheme.typography.labelSmall, color = faint,
                        modifier = Modifier.padding(horizontal = 12.dp))
                    val key = "p:$i:$widthPx"
                    val bmp by produceState<Bitmap?>(figureCache.get(key), key) {
                        if (value == null) {
                            value = withContext(MuPdfThread) {
                                runCatching { session.renderPage(i, widthPx) }.getOrNull()
                            }?.also { figureCache.put(key, it) }
                        }
                    }
                    val b = bmp
                    if (b != null) {
                        // 원본 보기는 책 그대로(반전하지 않는다): 리플로우가 틀린 곳을 대조하는 용도
                        Image(
                            bitmap = b.asImageBitmap(),
                            contentDescription = "원본 ${i + 1}쪽",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth().clickable { onZoom(Zoom(i, null)) },
                        )
                    } else {
                        Box(Modifier.fillMaxWidth().aspectRatio(0.77f).background(Color.White))
                    }
                }
            }
        }
    }
}

/** 확대 보기: 두 손가락으로 키우고 끌어 옮긴다. */
@Composable
internal fun ZoomDialog(session: PdfSession, zoom: Zoom, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val renderPx = (with(LocalDensity.current) { maxWidth.toPx() } * 2f).toInt().coerceIn(1, 4096)
            val bmp by produceState<Bitmap?>(null, zoom) {
                value = withContext(MuPdfThread) {
                    runCatching {
                        if (zoom.box == null) session.renderPage(zoom.page, renderPx)
                        else session.renderCrop(zoom.page, zoom.box, renderPx)
                    }.getOrNull()
                }
            }
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            bmp?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = "확대",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, z, _ ->
                                scale = (scale * z).coerceIn(1f, 8f)
                                offset = if (scale == 1f) Offset.Zero else offset + pan
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                )
            } ?: Box(Modifier.fillMaxWidth().height(40.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd)) {
                Text("닫기", color = Color.White)
            }
        }
    }
}
