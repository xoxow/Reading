package io.github.xoxow.reading.reflow

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 같은 기준선에 놓인 줄 조각들을 묶은 한 줄. */
data class Row(val box: Box, val lines: List<Line>) {
    val text: String = lines.joinToString(" ") { it.text }

    /** 가장 긴 조각(본문 글자)의 기준선과 글자 크기. 첨자 조각에 끌려가지 않게 한다. */
    private val main: Line = lines.maxBy { it.text.length }
    val baseline: Float get() = main.baseline
    val size: Float get() = main.size
}

object Rows {
    /**
     * 기준선이 가까운(글자 크기의 45% 이내) 줄 조각을 한 줄로 묶는다.
     * 아래·위 첨자는 기준선이 조금 어긋나도 같은 줄로 들어오고,
     * 분수의 분자·분모처럼 한 줄 이상 떨어진 것은 다른 줄이 된다.
     */
    fun group(lines: List<Line>): List<Row> {
        val groups = mutableListOf<MutableList<Line>>()
        // 큰 글자(본문)부터 자리를 잡게 해서, 첨자가 먼저 줄을 차지하지 않게 한다
        for (l in lines.sortedByDescending { it.text.length }) {
            val g = groups.firstOrNull { g ->
                val m = g.first()
                abs(m.baseline - l.baseline) < 0.45f * max(m.size, l.size)
            }
            if (g != null) g.add(l) else groups.add(mutableListOf(l))
        }
        return groups
            .map { g -> Row(g.map { it.box }.reduce(Box::union), g.sortedBy { it.box.x0 }) }
            .sortedBy { it.baseline }
    }
}

/** 수식 줄 판정. */
object MathText {
    private val PROSE_WORD = Regex("""[A-Za-z]{3,}""")
    private const val SYMBOLS = "=+−-<>≤≥^!/|()[]{}∑∏∫√∞·×÷±∈∉⊂⊆∪∩∀∃→⇒⇔¬∧∨"

    fun isMathChar(cp: Int): Boolean =
        cp == 0xFFFD ||                       // 유니코드로 옮길 수 없는 글리프(대개 수식 기호)
            cp in 0x1D400..0x1D7FF ||         // 수학용 이탤릭·굵은 글자
            cp in 0x2200..0x22FF ||           // 수학 연산자
            cp in 0x2190..0x21FF ||           // 화살표
            cp in 0x0391..0x03C9 ||           // 그리스 문자
            Character.isDigit(cp) ||
            (cp < 0x10000 && SYMBOLS.indexOf(cp.toChar()) >= 0)

    /** 일반 영어 단어(소문자 포함 3글자 이상)의 수. */
    fun proseWords(text: String): Int =
        PROSE_WORD.findAll(text).count { m -> m.value.any { it.isLowerCase() } }

    /**
     * 본문 글이 아니라 수식만 있는 줄인가.
     * 영어 단어가 없고 수식 글자가 있거나, 영어 단어가 하나 이하이고 수식 글자가 40% 이상이면 수식 줄.
     */
    fun isMathRow(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val words = proseWords(t)
        var math = 0
        var nonSpace = 0
        t.codePoints().forEach { cp ->
            if (!Character.isWhitespace(cp)) {
                nonSpace++
                if (isMathChar(cp)) math++
            }
        }
        return (words == 0 && math >= 1) || (words <= 1 && math >= 0.4f * nonSpace)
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

        // 본문 글자 크기(h)와 줄 간격(leading: 기준선 사이 거리)
        val proseRows = allRows.filter { it.text.length >= 15 && !MathText.isMathRow(it.text) }
            .ifEmpty { allRows }
        val h = median(proseRows.map { it.size }).coerceAtLeast(1f)
        val steps = streams.flatMap { rows -> rows.zipWithNext { a, b -> b.baseline - a.baseline } }
            .filter { it > 0.8f * h && it < 2.5f * h }
        val leading = if (steps.isEmpty()) 1.3f * h else median(steps)

        val blocks = mutableListOf<Block>()
        val figures = mutableListOf<Figure>()

        fun addFigure(box: Box, colW: Float): Boolean {
            if (figures.any { overlapRatio(it.box, box) > 0.5f }) return false
            val fig = Figure(page.index, box, colW)
            figures += fig
            blocks += fig
            return true
        }

        for ((s, rows) in streams.withIndex()) {
            val streamProse = rows.filter { it.text.length >= 15 && !MathText.isMathRow(it.text) }
                .ifEmpty { rows }
            val colL = percentile(streamProse.map { it.box.x0 }, 0.1f)
            val colR = percentile(streamProse.map { it.box.x1 }, 0.9f)
            val colW = max(colR - colL, 1f)
            val figL = max(0f, colL - 0.1f * colW)
            val figR = min(page.width, colR + 0.1f * colW)

            var para: StringBuilder? = null
            var paraStartsNew = true
            var prev: Row? = null          // 직전 글 줄(수식 줄 제외)
            var prevBottom = top           // 직전에 놓인 것(글·수식)의 아래 끝
            var equation: Box? = null      // 모으는 중인 수식 영역
            var equationLastBaseline = 0f

            fun flush(continues: Boolean = false) {
                val p = para ?: return
                if (p.isNotBlank()) {
                    blocks += Paragraph(page.index, p.toString(), paraStartsNew, continues)
                }
                para = null
            }

            fun flushEquation() {
                val e = equation ?: return
                val pad = 0.25f * h
                addFigure(Box(max(0f, e.x0 - pad), e.y0 - pad, min(page.width, e.x1 + pad), e.y1 + pad), colW)
                equation = null
            }

            for (row in rows) {
                // 1) 줄 사이 큰 빈 구간에 잉크가 있으면 그림
                val gapAbove = row.box.y0 - prevBottom
                val bigGap = gapAbove > max(2.0f * h, leading + 1.2f * h)
                if (bigGap) {
                    flushEquation()
                    val ink = page.ink?.inkBounds(
                        Box(figL, prevBottom + 0.3f * h, figR, row.box.y0 - 0.3f * h)
                    )
                    if (ink != null && figures.none { overlapRatio(it.box, ink) > 0.5f }) {
                        flush()
                        addFigure(ink, colW)
                    }
                }

                // 2) 수식만 있는 줄: 가까운 수식 줄끼리 한 영역으로 모아 원본 그대로 보여 준다
                if (MathText.isMathRow(row.text)) {
                    val e = equation
                    equation = if (e != null && row.baseline - equationLastBaseline < 2.5f * h) {
                        e.union(row.box)
                    } else {
                        flushEquation()
                        flush()
                        row.box
                    }
                    equationLastBaseline = row.baseline
                    prevBottom = max(prevBottom, row.box.y1)
                    continue
                }
                flushEquation()

                val indent = row.box.x0 - colL
                val isIndented = indent > 0.8f * h && indent < 0.3f * colW

                // 3) 제목: 본문보다 큰 글자의 짧은 줄
                if (row.size > 1.25f * h && row.text.length < 120 && row.box.width < 0.9f * colW) {
                    flush()
                    val last = blocks.lastOrNull()
                    val p = prev
                    if (last is Heading && p != null && row.baseline - p.baseline < 2f * row.size) {
                        blocks[blocks.size - 1] = last.copy(text = last.text + " " + clean(row.text))
                    } else {
                        blocks += Heading(page.index, clean(row.text))
                    }
                    prev = row
                    prevBottom = row.box.y1
                    continue
                }

                // 4) 문단 경계 (기준선 사이 거리로 판단: 수식 글꼴로 부푼 줄 상자에 속지 않는다)
                val p = prev
                val startNew = when {
                    para == null -> true
                    p == null -> true
                    bigGap -> true
                    row.baseline - p.baseline > 1.45f * leading -> true
                    isIndented -> true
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

                prev = row
                prevBottom = row.box.y1
            }
            flushEquation()

            // 쪽 끝 처리: 마지막 열의 마지막 문단이 문장 중간에서 끝나면 다음 쪽으로 이어짐
            val last = prev
            val isLastStream = s == streams.lastIndex
            val continues = isLastStream && last != null && para != null &&
                !endsSentence(last.text) &&
                last.box.x1 >= colR - max(2f * h, 0.12f * colW)
            flush(continues)

            // 마지막 줄 아래 빈 구간의 그림
            if (bottom - prevBottom > 2f * h) {
                page.ink?.inkBounds(Box(figL, prevBottom + 0.3f * h, figR, bottom))?.let { addFigure(it, colW) }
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
