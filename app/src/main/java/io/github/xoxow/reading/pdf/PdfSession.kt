package io.github.xoxow.reading.pdf

import android.graphics.Bitmap
import android.graphics.Color
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import io.github.xoxow.reading.reflow.Box
import io.github.xoxow.reading.reflow.InkProbe
import io.github.xoxow.reading.reflow.Line
import io.github.xoxow.reading.reflow.PageInput
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 열린 PDF 하나. MuPDF는 여러 스레드에서 동시에 쓰면 안 되므로
 * 이 객체의 메서드는 한 스레드(MuPdfThread)에서만 부른다.
 */
class PdfSession(path: String) : Closeable {
    private val doc: Document = Document.openDocument(path)

    val pageCount: Int = doc.countPages()

    /** 한 쪽의 글자 줄과 잉크 지도를 뽑는다. 좌표는 쪽 왼쪽 위 기준 포인트. */
    fun extract(index: Int): PageInput {
        val page = doc.loadPage(index)
        try {
            val b = page.bounds
            val ox = b.x0
            val oy = b.y0
            val st = page.toStructuredText()
            val lines = mutableListOf<Line>()
            try {
                for (block in st.blocks) {
                    for (ln in block.lines) {
                        val baselines = ArrayList<Float>(ln.chars.size)
                        val sizes = ArrayList<Float>(ln.chars.size)
                        // 앞뒤 공백을 떼면서 글자별 x도 함께 맞춘다
                        var first = 0
                        var last = ln.chars.size - 1
                        while (first <= last && Character.isWhitespace(ln.chars[first].c)) first++
                        while (last >= first && Character.isWhitespace(ln.chars[last].c)) last--
                        if (first > last) continue
                        val sb = StringBuilder()
                        val xs = FloatArray(last - first + 1)
                        for (k in first..last) {
                            val ch = ln.chars[k]
                            sb.appendCodePoint(ch.c)
                            xs[k - first] = min(ch.quad.ul_x, ch.quad.ll_x) - ox
                            if (ch.c != ' '.code) {
                                baselines += ch.origin.y - oy
                                sizes += abs(ch.quad.ll_y - ch.quad.ul_y)
                            }
                        }
                        val text = sb.toString()
                        val r = ln.bbox
                        val box = Box(r.x0 - ox, r.y0 - oy, r.x1 - ox, r.y1 - oy)
                        lines += Line(
                            box = box,
                            text = text,
                            baseline = middle(baselines) ?: (box.y1 - box.height * 0.2f),
                            size = middle(sizes)?.takeIf { it > 0f } ?: box.height,
                            xs = xs,
                        )
                    }
                }
            } finally {
                st.destroy()
            }
            val w = b.x1 - b.x0
            val h = b.y1 - b.y0
            return PageInput(index, w, h, lines, renderInk(page, ox, oy, w, h), graphics(page, ox, oy))
        } finally {
            page.destroy()
        }
    }

    /** 쪽 본문에 그려진 선·면·이미지의 상자(주석·링크 상자는 빼고). 실패하면 빈 목록: 잉크 지도만으로도 동작한다. */
    private fun graphics(page: Page, ox: Float, oy: Float): List<Box> {
        val dev = GraphicsDevice(ox, oy)
        return try {
            page.runPageContents(dev, Matrix(), null as Cookie?)
            dev.close()
            dev.boxes
        } catch (e: RuntimeException) {
            emptyList()
        } finally {
            dev.destroy()
        }
    }

    /** 원본 쪽 전체를 widthPx 폭으로 그린다([원본] 보기용). */
    fun renderPage(index: Int, widthPx: Int): Bitmap {
        val page = doc.loadPage(index)
        try {
            val b = page.bounds
            val scale = widthPx / max(b.x1 - b.x0, 1f)
            val bw = max(1, widthPx)
            val bh = max(1, ((b.y1 - b.y0) * scale).roundToInt())
            return draw(page, scale, b.x0 * scale, b.y0 * scale, bw, bh)
        } finally {
            page.destroy()
        }
    }

    /** 쪽 크기(포인트). */
    fun pageSize(index: Int): Pair<Float, Float> {
        val page = doc.loadPage(index)
        try {
            val b = page.bounds
            return (b.x1 - b.x0) to (b.y1 - b.y0)
        } finally {
            page.destroy()
        }
    }

    /** 쪽 전체를 낮은 해상도 회색조로 그려 잉크 지도를 만든다(스캔본의 그림·수식 찾기용). */
    private fun renderInk(page: Page, ox: Float, oy: Float, w: Float, h: Float): InkProbe {
        val scale = INK_DPI / 72f
        val bw = max(1, ceil(w * scale).toInt())
        val bh = max(1, ceil(h * scale).toInt())
        val bmp = draw(page, scale, ox * scale, oy * scale, bw, bh)
        val px = IntArray(bw * bh)
        bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
        bmp.recycle()
        val dark = BooleanArray(px.size) { i ->
            val c = px[i]
            val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            Color.alpha(c) > 0 && lum < INK_LUMA
        }
        return InkMap(dark, bw, bh, scale)
    }

    /** 원본 쪽의 box 영역을 widthPx 폭으로 그린다. */
    fun renderCrop(index: Int, box: Box, widthPx: Int): Bitmap {
        val page = doc.loadPage(index)
        try {
            val b = page.bounds
            val scale = min(widthPx / max(box.width, 1f), MAX_CROP_SCALE)
            val bw = max(1, (box.width * scale).roundToInt())
            val bh = max(1, (box.height * scale).roundToInt())
            return draw(page, scale, (box.x0 + b.x0) * scale, (box.y0 + b.y0) * scale, bw, bh)
        } finally {
            page.destroy()
        }
    }

    private fun draw(page: Page, scale: Float, originX: Float, originY: Float, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val dev = AndroidDrawDevice(bmp, originX.roundToInt(), originY.roundToInt())
        try {
            page.run(dev, Matrix(scale, 0f, 0f, scale, 0f, 0f), null as Cookie?)
            dev.close()
        } finally {
            dev.destroy()
        }
        return bmp
    }

    private fun middle(xs: List<Float>): Float? =
        if (xs.isEmpty()) null else xs.sorted()[xs.size / 2]

    override fun close() {
        doc.destroy()
    }

    companion object {
        private const val INK_DPI = 72f
        private const val INK_LUMA = 140
        private const val MAX_CROP_SCALE = 6f
    }
}

/** 회색조 쪽 그림 위의 잉크 지도. */
private class InkMap(
    private val dark: BooleanArray,
    private val w: Int,
    private val h: Int,
    private val scale: Float,
) : InkProbe {
    override fun inkBounds(region: Box): Box? {
        val x0 = (region.x0 * scale).toInt().coerceIn(0, w)
        val x1 = (region.x1 * scale).toInt().coerceIn(0, w)
        val y0 = (region.y0 * scale).toInt().coerceIn(0, h)
        val y1 = (region.y1 * scale).toInt().coerceIn(0, h)
        if (x1 <= x0 || y1 <= y0) return null
        var count = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        for (y in y0 until y1) {
            val row = y * w
            for (x in x0 until x1) {
                if (dark[row + x]) {
                    count++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val area = (x1 - x0) * (y1 - y0)
        // 먼지·얼룩 무시: 잉크 픽셀이 너무 적거나, 잉크 영역이 너무 작으면 버린다
        if (count < max(MIN_INK_PIXELS, (area * MIN_INK_RATIO).toInt())) return null
        if (maxX - minX < MIN_SIZE_PX && maxY - minY < MIN_SIZE_PX) return null
        val pad = 3f
        return Box(
            max(0f, minX / scale - pad),
            max(0f, minY / scale - pad),
            min(w / scale, (maxX + 1) / scale + pad),
            min(h / scale, (maxY + 1) / scale + pad),
        )
    }

    companion object {
        private const val MIN_INK_PIXELS = 25
        private const val MIN_INK_RATIO = 0.002f
        private const val MIN_SIZE_PX = 8
    }
}
