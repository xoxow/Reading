package io.github.xoxow.reading.reflow

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 같은 높이에 놓인 줄 조각들을 묶은 한 줄. */
data class Row(val box: Box, val lines: List<Line>) {
    val text: String = lines.joinToString(" ") { it.text }
}

object Rows {
    /** 세로로 절반 이상 겹치는 줄 조각을 한 줄로 묶고, 위에서 아래 순서로 돌려준다. */
    fun group(lines: List<Line>): List<Row> {
        val rows = mutableListOf<MutableList<Line>>()
        val boxes = mutableListOf<Box>()
        for (l in lines.sortedBy { it.box.y0 }) {
            val i = boxes.indexOfFirst { b ->
                b.vOverlap(l.box) >= 0.5f * min(b.height, l.box.height)
            }
            if (i >= 0) {
                rows[i].add(l)
                boxes[i] = boxes[i].union(l.box)
            } else {
                rows.add(mutableListOf(l))
                boxes.add(l.box)
            }
        }
        return rows.indices
            .map { Row(boxes[it], rows[it].sortedBy { l -> l.box.x0 }) }
            .sortedBy { it.box.y0 }
    }
}

object Columns {
    /**
     * 2단 편집이면 [왼쪽 열, 오른쪽 열] 순서로, 아니면 한 덩어리로 돌려준다.
     * 가운데 띠(35~65%)에서 가로지르는 줄이 가장 적은 세로선을 찾고,
     * 그 선을 넘는 줄이 거의 없고 양쪽에 줄이 충분하면 2단으로 본다.
     */
    fun split(lines: List<Line>): List<List<Line>> {
        if (lines.size < 8) return listOf(lines)
        val left0 = lines.minOf { it.box.x0 }
        val right0 = lines.maxOf { it.box.x1 }
        val w = right0 - left0
        var bestX = 0f
        var bestCross = Int.MAX_VALUE
        var x = left0 + 0.35f * w
        while (x <= left0 + 0.65f * w) {
            val cross = lines.count { it.box.x0 < x && it.box.x1 > x }
            if (cross < bestCross) {
                bestCross = cross
                bestX = x
            }
            x += 1f
        }
        val left = lines.filter { it.box.x1 <= bestX }
        val right = lines.filter { it.box.x0 >= bestX }
        val crossing = lines.filter { it.box.x0 < bestX && it.box.x1 > bestX }
        val twoColumns = bestCross <= 0.1f * lines.size &&
            left.size >= 0.25f * lines.size &&
            right.size >= 0.25f * lines.size
        if (!twoColumns) return listOf(lines)
        // 두 열을 가로지르는 줄(장 제목 등)은 왼쪽 열 흐름에 넣는다
        return listOf(crossing + left, right)
    }
}

/** 한 쪽을 블록 목록으로 바꾼다. */
object PageReflow {

    private val SENTENCE_END = Regex("""[.?!:]["'”’)\]]*$""")

    fun endsSentence(text: String) = SENTENCE_END.containsMatchIn(text.trimEnd())

    fun reflow(page: PageInput, running: RunningElements): PageResult {
        val removed = page.lines.filter { running.isRunning(page, it) }
        val body = page.lines.filter { l -> removed.none { it === l } }
        val streams = Columns.split(body).map { Rows.group(it) }.filter { it.isNotEmpty() }

        // 위·아래 경계: 버린 머리말/꼬리말 바깥은 보지 않는다
        val top = removed.filter { it.box.cy < page.height / 2 }.maxOfOrNull { it.box.y1 }
            ?: (page.height * 0.04f)
        val bottom = removed.filter { it.box.cy >= page.height / 2 }.minOfOrNull { it.box.y0 }
            ?: (page.height * 0.96f)

        val allRows = streams.flatten()
        if (allRows.isEmpty()) {
            // 글자가 없는 쪽: 잉크가 있으면 쪽 전체를 그림으로
            val fig = page.ink?.inkBounds(Box(0f, top, page.width, bottom))
            val blocks = if (fig != null) listOf(Figure(page.index, fig, page.width * 0.8f)) else emptyList()
            return PageResult(page.index, blocks, removed)
        }

        val longRows = allRows.filter { it.text.length >= 15 }.ifEmpty { allRows }
        val h = median(longRows.map { it.box.height })
        val gaps = streams.flatMap { rows -> rows.zipWithNext { a, b -> b.box.y0 - a.box.y1 } }
            .filter { it > -h && it < 2 * h }
        val typicalGap = if (gaps.isEmpty()) 0.3f * h else median(gaps)

        val blocks = mutableListOf<Block>()
        val figures = mutableListOf<Figure>()

        fun tryFigure(region: Box, colL: Float, colR: Float) {
            if (region.height <= 0f) return
            val ink = page.ink?.inkBounds(region) ?: return
            if (figures.any { overlapRatio(it.box, ink) > 0.5f }) return
            val fig = Figure(page.index, ink, colR - colL)
            figures += fig
            blocks += fig
        }

        for ((s, rows) in streams.withIndex()) {
            val streamLong = rows.filter { it.text.length >= 15 }.ifEmpty { rows }
            val colL = percentile(streamLong.map { it.box.x0 }, 0.1f)
            val colR = percentile(streamLong.map { it.box.x1 }, 0.9f)
            val colW = max(colR - colL, 1f)
            val figL = max(0f, colL - 0.1f * colW)
            val figR = min(page.width, colR + 0.1f * colW)

            var para: StringBuilder? = null
            var paraStartsNew = true
            var prev: Row? = null
            var prevBottom = top

            fun flush(continues: Boolean = false) {
                val p = para ?: return
                if (p.isNotBlank()) {
                    blocks += Paragraph(page.index, p.toString(), paraStartsNew, continues)
                }
                para = null
            }

            for (row in rows) {
                // 1) 줄 사이 큰 빈 구간에 잉크가 있으면 그림
                val gapAbove = row.box.y0 - prevBottom
                val bigGap = gapAbove > max(2.0f * h, typicalGap + 1.5f * h)
                if (bigGap) {
                    val before = figures.size
                    tryFigure(
                        Box(figL, prevBottom + 0.3f * h, figR, row.box.y0 - 0.3f * h),
                        colL, colR,
                    )
                    if (figures.size > before) {
                        // 그림 앞 문단을 닫고 그림을 그 뒤에 둔다
                        val fig = blocks.removeAt(blocks.size - 1)
                        flush()
                        blocks += fig
                    }
                }

                val indent = row.box.x0 - colL
                val isIndented = indent > 0.8f * h && indent < 0.3f * colW
                val centered = abs((row.box.x0 + row.box.x1) / 2 - (colL + colR) / 2) < 0.05f * colW &&
                    row.box.width < 0.7f * colW && indent > 2f * h

                // 2) 제목: 주변보다 큰 글씨의 짧은 줄
                if (row.box.height > 1.3f * h && row.text.length < 120 && row.box.width < 0.9f * colW) {
                    flush()
                    val last = blocks.lastOrNull()
                    if (last is Heading && prev != null && row.box.y0 - prev.box.y1 < h) {
                        blocks[blocks.size - 1] = last.copy(text = last.text + " " + row.text)
                    } else {
                        blocks += Heading(page.index, clean(row.text))
                    }
                    prev = row
                    prevBottom = row.box.y1
                    continue
                }

                // 3) 문단 경계
                val p = prev
                val startNew = when {
                    para == null -> true
                    p == null -> true
                    bigGap -> true
                    row.box.y0 - p.box.y1 > typicalGap + 0.7f * h -> true
                    isIndented -> true
                    centered -> true
                    p.box.x1 < colR - max(2f * h, 0.12f * colW) && endsSentence(p.text) -> true
                    else -> false
                }
                if (startNew) {
                    flush()
                    para = StringBuilder()
                    // 쪽의 첫 줄이 들여쓰기 없이 시작하면 앞 쪽 문단의 연속일 수 있다
                    paraStartsNew = !(s == 0 && p == null && blocks.none { it !is Figure } && !isIndented)
                }
                appendLine(para!!, clean(row.text))

                // 가운데 정렬된 짧은 줄(수식 등)은 따로 한 블록
                if (centered) flush()

                prev = row
                prevBottom = row.box.y1
            }

            // 쪽 끝 처리: 마지막 열의 마지막 문단이 문장 중간에서 끝나면 다음 쪽으로 이어짐
            val last = prev
            val isLastStream = s == streams.lastIndex
            val continues = isLastStream && last != null && para != null &&
                !endsSentence(last.text) &&
                last.box.x1 >= colR - max(2f * h, 0.12f * colW)
            flush(continues)

            // 마지막 줄 아래 빈 구간의 그림
            if (bottom - prevBottom > 2f * h) {
                tryFigure(Box(figL, prevBottom + 0.3f * h, figR, bottom), colL, colR)
            }
        }
        return PageResult(page.index, blocks, removed)
    }

    /** 줄 끝 하이픈 처리 후 이어 붙인다. */
    fun appendLine(sb: StringBuilder, next: String) {
        if (next.isEmpty()) return
        if (sb.isEmpty()) {
            sb.append(next)
            return
        }
        val n = sb.length
        val hyphenated = sb[n - 1] == '-' && n >= 2 && sb[n - 2].isLetter() && next[0].isLowerCase()
        if (hyphenated) {
            // "state-" + "ment" → "statement". (well-known 같은 복합어는 단어 목록이 생기면 구분한다)
            sb.setLength(n - 1)
            sb.append(next)
        } else {
            sb.append(' ').append(next)
        }
    }

    private val LIGATURES = mapOf(
        "ﬀ" to "ff", "ﬁ" to "fi", "ﬂ" to "fl", "ﬃ" to "ffi", "ﬄ" to "ffl", "­" to "",
    )

    fun clean(text: String): String {
        var t = text
        for ((k, v) in LIGATURES) t = t.replace(k, v)
        return t.replace(Regex("""\s+"""), " ").trim()
    }

    private fun overlapRatio(a: Box, b: Box): Float {
        val w = min(a.x1, b.x1) - max(a.x0, b.x0)
        val hh = min(a.y1, b.y1) - max(a.y0, b.y0)
        if (w <= 0 || hh <= 0) return 0f
        return (w * hh) / min(a.width * a.height, b.width * b.height)
    }
}

/** 쪽별 결과를 읽기 화면용 목록으로 잇는다. 쪽을 넘어가는 문단은 여기서 합친다. */
object Assembler {
    fun assemble(pages: List<PageResult>): List<Block> {
        val out = mutableListOf<Block>()
        for (r in pages.sortedBy { it.index }) {
            val blocks = r.blocks.toMutableList()
            val prevIdx = out.indexOfLast { it is Paragraph || it is Heading }
            val prevPara = out.getOrNull(prevIdx) as? Paragraph
            if (prevPara != null && prevPara.continuesToNext) {
                val firstText = blocks.indexOfFirst { it is Paragraph || it is Heading }
                val next = blocks.getOrNull(firstText) as? Paragraph
                if (next != null && !next.startsNew) {
                    val sb = StringBuilder(prevPara.text)
                    PageReflow.appendLine(sb, next.text)
                    out[prevIdx] = prevPara.copy(text = sb.toString(), continuesToNext = next.continuesToNext)
                    blocks.removeAt(firstText)
                }
            }
            out += PageMarker(r.index)
            out += blocks
        }
        return out
    }
}

internal fun median(xs: List<Float>): Float {
    if (xs.isEmpty()) return 0f
    val s = xs.sorted()
    val m = s.size / 2
    return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2f
}

internal fun percentile(xs: List<Float>, q: Float): Float {
    if (xs.isEmpty()) return 0f
    val s = xs.sorted()
    val i = ((s.size - 1) * q).toInt().coerceIn(0, s.lastIndex)
    return s[i]
}
