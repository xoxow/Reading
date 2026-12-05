package io.github.xoxow.reading.reflow

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 같은 기준선에 놓인 줄 조각들을 묶은 한 줄. */
data class Row(val box: Box, val lines: List<Line>) {
    /** 가장 긴 조각(본문 글자)의 기준선과 글자 크기. 첨자 조각에 끌려가지 않게 한다. */
    private val main: Line = lines.maxBy { it.text.length }
    val baseline: Float get() = main.baseline
    val size: Float get() = main.size
    val mainBox: Box get() = main.box

    /** 읽는 순서의 글. 문장 속 수식 그림 자리는 INLINE_MARK. */
    val text: String

    /** 문장 속 수식 그림 영역(글 속 INLINE_MARK 차례대로). */
    val inlines: List<Box>

    init {
        val plain = RowText.join(lines)
        val clusters = if (MathText.proseWords(plain) >= 2) InlineClusters.find(lines, main) else emptyList()
        if (clusters.isEmpty()) {
            text = plain
            inlines = emptyList()
        } else {
            val members = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Line, Boolean>())
            clusters.forEach { members.addAll(it.members) }
            val marks = clusters.map { Line(it.box, INLINE_MARK.toString(), main.baseline, main.size) }
            text = RowText.join(lines.filter { it !in members } + marks)
            inlines = clusters.map { it.box }.sortedBy { it.x0 }
        }
    }
}

/**
 * 문장 줄 속의 "키 큰" 수식: 본문 글자 높이 범위를 위나 아래로 크게 벗어나는 조각들
 * (이항계수, 분수, 큰 괄호). 글자로 풀면 구조가 사라지므로 원본 그대로 그림으로 넣는다.
 */
object InlineClusters {
    class Cluster(val members: List<Line>, val box: Box)

    fun find(lines: List<Line>, main: Line): List<Cluster> {
        val h = main.size
        val band = main.box
        // 그림 자리표시 조각(문장 속 작은 그림)은 높이와 상관없이 그림 조각이다
        fun tall(l: Line) = l !== main &&
            (l.text == INLINE_MARK.toString() || l.box.y0 < band.y0 - 0.3f * h || l.box.y1 > band.y1 + 0.3f * h)
        val seeds = lines.filter(::tall)
        if (seeds.isEmpty()) return emptyList()
        // 가로로 겹치거나 맞닿은 키 큰 조각끼리 묶는다
        val groups = ArrayList<MutableList<Line>>()
        for (l in seeds.sortedBy { it.box.x0 }) {
            val g = groups.lastOrNull()
            if (g != null && l.box.x0 <= g.maxOf { it.box.x1 } + 0.25f * h) g += l else groups += mutableListOf(l)
        }
        return groups.map { g ->
            var box = g.map { it.box }.reduce(Box::union)
            // 묶음의 가로 범위 안에 대부분 들어가는 보통 조각(분수 속 "=" 등)도 함께
            val inside = lines.filter { l ->
                l !== main && l !in g && overlapX(l.box, box) > 0.5f * l.box.width
            }
            val members = (g + inside).toMutableList()
            box = members.map { it.box }.reduce(Box::union)
            // 바로 옆에 붙은 짧은 기호 조각도 함께: 큰 괄호 "("는 MuPDF가 상자를 보통 글자 높이로 준다
            var grew = true
            while (grew) {
                grew = false
                for (l in lines) {
                    if (l === main || l in members || !isSymbolPiece(l)) continue
                    val gap = max(l.box.x0 - box.x1, box.x0 - l.box.x1)
                    if (gap <= 0.3f * h && l.box.vOverlap(box) > 0.5f * l.box.height) {
                        members += l
                        box = box.union(l.box)
                        grew = true
                    }
                }
            }
            Cluster(members, box)
        }
    }

    /** 괄호·기호·숫자로만 된 짧은 조각("(", "4!(", ")."): 영어 글자가 없다. */
    private fun isSymbolPiece(l: Line): Boolean {
        val t = l.text.trim()
        return t.isNotEmpty() && t.codePointCount(0, t.length) <= 4 && t.none { it in 'A'..'Z' || it in 'a'..'z' }
    }

    private fun overlapX(a: Box, b: Box) = min(a.x1, b.x1) - max(a.x0, b.x0)
}

/** 한 줄 안의 조각들을 읽는 순서대로 잇는다. */
object RowText {
    private val SPACES = Regex("""\s+""")

    /**
     * 다른 조각의 가로 범위 안에서 시작하는 조각은 그 조각(가장 좁은 것) 속 제자리에 끼워 넣는다.
     * 예: "there were␣␣types"(빈칸에 수식이 빠짐) + "𝑟" → "there were 𝑟 types".
     * 글자별 x가 없는 조각은 시작 x 순서로만 잇는다.
     */
    fun join(lines: List<Line>): String {
        val sorted = lines.sortedBy { it.box.x0 }
        val inserts = java.util.IdentityHashMap<Line, MutableList<Line>>()
        val top = ArrayList<Line>()
        for (l in sorted) {
            val host = sorted.filter { h ->
                h !== l && hasXs(h) && h.box.width > l.box.width &&
                    l.box.x0 > h.box.x0 && l.box.x0 < h.box.x1
            }.minByOrNull { it.box.width } // 가장 좁은(가장 구체적인) 조각 속에
            if (host != null) inserts.getOrPut(host) { ArrayList() }.add(l) else top += l
        }
        return top.joinToString(" ") { spliced(it, inserts) }.replace(SPACES, " ").trim()
    }

    /** 끼워 넣은 조각에 다시 끼운 조각이 있을 수 있다: "and say that" ← "(𝑛" ← "𝑟)" */
    private fun spliced(l: Line, inserts: Map<Line, List<Line>>, depth: Int = 0): String {
        val ins = inserts[l].orEmpty()
        if (ins.isEmpty() || depth > 8) return l.text
        return splice(l, ins.map { it to spliced(it, inserts, depth + 1) })
    }

    private fun hasXs(l: Line) = l.xs != null && l.xs.size == l.text.codePointCount(0, l.text.length)

    private fun splice(host: Line, ins: List<Pair<Line, String>>): String {
        val xs = host.xs!!
        val cps = host.text.codePoints().toArray()
        val sb = StringBuilder()
        var k = 0
        for ((l, text) in ins.sortedBy { it.first.box.x0 }) {
            while (k < cps.size && xs[k] < l.box.x0) sb.appendCodePoint(cps[k++])
            sb.append(' ').append(text).append(' ')
        }
        while (k < cps.size) sb.appendCodePoint(cps[k++])
        return sb.toString()
    }
}

object Rows {
    /**
     * 기준선이 가까운(글자 크기의 45% 이내) 줄 조각을 한 줄로 묶는다.
     * 아래·위 첨자는 기준선이 조금 어긋나도 같은 줄로 들어오고,
     * 분수의 분자·분모처럼 한 줄 이상 떨어진 것은 다른 줄이 된다.
     * 단, 문장 줄 속에 위아래로 쌓인 작은 수식 조각(이항계수의 아래 칸 등)은 그 문장 줄에 붙인다.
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
        val rows = groups.map { toRow(it) }.toMutableList()
        attachSatellites(rows)
        return rows.sortedBy { it.baseline }
    }

    /** s와 위아래로 쌓인(문장 줄이 아닌) 줄들을 차례로 모은다. */
    private fun stackOf(s: Row, rows: List<Row>): List<Row> {
        val stack = mutableListOf(s)
        var i = 0
        while (i < stack.size) {
            val a = stack[i++]
            for (o in rows) if (o !in stack && !isProse(o) && stacked(a, o)) stack += o
        }
        return stack
    }

    /** 분수 한 칸이 될 만한 짧은 수식 줄. */
    private fun isStackPart(r: Row) = MathText.proseWords(r.text) == 0 && r.text.count { !it.isWhitespace() } <= 20

    /** 가로로 절반 이상 겹치고 세로로 맞닿은(글자 크기의 절반 이내) 두 줄. */
    private fun stacked(a: Row, b: Row): Boolean {
        val xo = min(a.box.x1, b.box.x1) - max(a.box.x0, b.box.x0)
        if (xo < 0.5f * min(a.box.width, b.box.width)) return false
        val gap = max(a.box.y0, b.box.y0) - min(a.box.y1, b.box.y1)
        return gap < 0.5f * max(a.size, b.size)
    }

    private fun toRow(g: List<Line>) = Row(g.map { it.box }.reduce(Box::union), g.sortedBy { it.box.x0 })

    private fun isProse(r: Row) = MathText.proseWords(r.text) >= 2

    /** 위성 조각: 영어 단어가 없는 짧은 줄. */
    private fun isSatellite(r: Row): Boolean =
        MathText.proseWords(r.text) == 0 && r.text.count { !it.isWhitespace() } <= 8

    /**
     * 위성 조각이 어떤 문장 줄의 글자 높이와 세로로 40% 이상 겹치고 가로로 그 줄 안에 있으면 합친다.
     * 문장 줄이 아닌 수식 줄(분수의 분자·분모)끼리는 합치지 않는다: 그것은 수식 영역으로 따로 모인다.
     */
    private fun attachSatellites(rows: MutableList<Row>) {
        var changed = true
        while (changed) {
            changed = false
            for (s in rows) {
                if (!isSatellite(s)) continue
                // 분수의 분자·분모처럼 위아래로 쌓인 조각은 한 묶음으로만 붙인다(한쪽만 붙으면 틀린 식이 된다).
                // 붙은 묶음은 문장 속 수식 그림이 된다(InlineClusters).
                val stack = stackOf(s, rows)
                if (stack.size > 1 && stack.any { !isStackPart(it) }) continue
                val sBox = stack.map { it.box }.reduce(Box::union)
                val host = rows.filter { p ->
                    // 가로로는 문장 줄 안이거나 바로 옆(줄 끝의 분수 "less than 1/2?" 등)
                    p !in stack && isProse(p) &&
                        sBox.x1 >= p.box.x0 - p.size && sBox.x0 <= p.box.x1 + p.size &&
                        sBox.vOverlap(p.mainBox) >= (if (stack.size > 1) 0.25f else 0.4f) * sBox.height
                }.maxByOrNull { sBox.vOverlap(it.mainBox) } ?: continue
                rows.removeAll { it === host || it in stack }
                rows.add(toRow(host.lines + stack.flatMap { it.lines }))
                changed = true
                break
            }
        }
    }
}

/** 수식 줄 판정. */
object MathText {
    private val PROSE_WORD = Regex("""[A-Za-z]{3,}""")
    private const val SYMBOLS = "=+−-<>≤≥^!/|()[]{}∑∏∫√∞·×÷±∈∉⊂⊆∪∩∀∃→⇒⇔¬∧∨"

    fun isMathChar(cp: Int): Boolean =
        cp == 0xFFFD ||                       // 유니코드로 옮길 수 없는 글리프(대개 수식 기호)
            cp == INLINE_MARK.code ||         // 문장 속 수식 그림 자리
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

/**
 * 글꼴 정보 탓에 부푼 줄 상자를 바로잡는다.
 * TeX 글꼴의 중괄호처럼 글리프는 보통 크기인데 상자만 위아래로 큰 경우가 있다. 그대로 두면
 * "키 큰 수식"으로 오인해 윗줄 글자까지 잘라 넣는다. 진짜 큰 수식(이항계수)이 있으면 책은 줄 간격을
 * 벌리므로, 부푼 상자가 기준선이 다른 문장 줄과 겹친다면 그 높이는 잉크가 아니라 글꼴 수치다.
 */
object LineBoxes {
    fun deflate(lines: List<Line>): List<Line> {
        val prose = lines.filter { MathText.proseWords(it.text) >= 3 }
        return lines.map { l ->
            if (l.box.height <= 1.4f * l.size) return@map l
            val collides = prose.any { m ->
                m !== l && abs(m.baseline - l.baseline) > 0.6f * l.size &&
                    min(m.box.x1, l.box.x1) - max(m.box.x0, l.box.x0) > 0f && m.box.vOverlap(l.box) > 0f
            }
            if (!collides) return@map l
            val b = l.box
            l.copy(box = Box(b.x0, max(b.y0, l.baseline - l.size), b.x1, min(b.y1, l.baseline + 0.35f * l.size)))
        }
    }
}

/** 한 쪽을 블록 목록으로 바꾼다. */
object PageReflow {

    private val SENTENCE_END = Regex("""[.?!:]["'”’)\]]*$""")

    /** 목록 항목의 시작: "a. ", "(b) ", "13. ", "iv) ", "• " */
    private val LIST_MARKER = Regex("""^(\(?[a-zA-Z]\)|[a-zA-Z]\.|\(?\d{1,3}[.)]|\(?[ivx]{1,4}\)|[•●▪◦])\s""")

    fun startsListItem(text: String) = LIST_MARKER.containsMatchIn(text.trimStart())

    fun endsSentence(text: String) = SENTENCE_END.containsMatchIn(text.trimEnd())

    fun reflow(page: PageInput, running: RunningElements): PageResult {
        val removed = page.lines.filter { running.isRunning(page, it) }
        val kept = LineBoxes.deflate(page.lines.filter { l -> removed.none { it === l } })

        // 선·면·이미지로 그린 그림과 표: 그 안의 라벨 줄은 글 흐름에서 빼고 그림에 넣는다
        val lineH = median(
            kept.filter { it.text.length >= 15 && !MathText.isMathRow(it.text) }.ifEmpty { kept }.map { it.size }
        ).coerceAtLeast(1f)
        val found = FigureRegions.find(page, kept, lineH)
        val regions = found.filter { !it.inline }
        val inRegion = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Line, Boolean>())
        regions.forEach { inRegion.addAll(it.lines) }
        // 문장 속 작은 그림: 그 자리에 키 큰 자리표시 조각을 두면 문장 속 수식 그림과 같은 길로 그림 조각이 된다
        val inlineMarks = found.filter { it.inline }.map { r ->
            Line(r.box, INLINE_MARK.toString(), r.box.y1 - 0.2f * r.box.height, lineH)
        }
        val body = kept.filter { it !in inRegion } + inlineMarks
        val streams = Columns.split(body).map { Rows.group(it) }.filter { it.isNotEmpty() }

        // 위·아래 경계: 버린 머리말/꼬리말 바깥은 보지 않는다
        val top = removed.filter { it.box.cy < page.height / 2 }.maxOfOrNull { it.box.y1 }
            ?: (page.height * 0.04f)
        val bottom = removed.filter { it.box.cy >= page.height / 2 }.minOfOrNull { it.box.y0 }
            ?: (page.height * 0.96f)

        val allRows = streams.flatten()
        if (allRows.isEmpty()) {
            // 글자가 없는 쪽: 잉크가 있으면 쪽 전체를 그림으로
            val blocks: List<Block> = if (regions.isNotEmpty()) {
                regions.map { Figure(page.index, it.box, page.width * 0.8f, it.text) }
            } else {
                listOfNotNull(page.ink?.inkBounds(Box(0f, top, page.width, bottom))?.let { Figure(page.index, it, page.width * 0.8f) })
            }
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

        fun addFigure(box: Box, colW: Float, text: String = ""): Boolean {
            if (figures.any { overlapRatio(it.box, box) > 0.5f }) return false
            val fig = Figure(page.index, box, colW, text)
            figures += fig
            blocks += fig
            return true
        }

        // 그림 영역을 가로로 가장 많이 겹치는 열에 배정한다
        val pendingByStream = regions.groupBy { r ->
            streams.indices.maxBy { i ->
                val x0 = streams[i].minOf { it.box.x0 }
                val x1 = streams[i].maxOf { it.box.x1 }
                min(x1, r.box.x1) - max(x0, r.box.x0)
            }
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
            val paraInlines = ArrayList<InlineMath>()
            var paraBox: Box? = null       // 지금 문단이 원본에서 차지한 영역
            val pending = ArrayDeque(pendingByStream[s].orEmpty().sortedBy { it.box.y0 })
            var equationText = StringBuilder()
            var paraStartsNew = true
            var prev: Row? = null          // 직전 글 줄(수식 줄 제외)
            var prevBottom = top           // 직전에 놓인 것(글·수식)의 아래 끝
            var equation: Box? = null      // 모으는 중인 수식 영역
            var equationLastBaseline = 0f
            var paraLines = 0              // 지금 문단의 줄 수
            var paraBodyX = 0f             // 지금 문단 둘째 줄부터의 왼쪽 끝(상자 안 문단이면 상자 왼쪽)

            fun flush(continues: Boolean = false) {
                val p = para ?: return
                if (p.isNotBlank()) {
                    val src = paraBox?.let { listOf(PageBox(page.index, it)) }.orEmpty()
                    blocks += Paragraph(page.index, p.toString(), paraStartsNew, continues, paraInlines.toList(), src)
                }
                para = null
                paraBox = null
                paraInlines.clear()
            }

            fun flushEquation() {
                val e = equation ?: return
                val pad = 0.25f * h
                addFigure(Box(max(0f, e.x0 - pad), e.y0 - pad, min(page.width, e.x1 + pad), e.y1 + pad), colW, clean(equationText.toString()))
                equation = null
                equationText = StringBuilder()
            }

            /** 위쪽 끝이 y보다 위에 있는 그림 영역을 차례대로 내놓는다. */
            fun emitRegionsAbove(y: Float) {
                while (pending.isNotEmpty() && pending.first().box.y0 < y) {
                    val r = pending.removeFirst()
                    val e = equation
                    if (e != null && r.box.y0 - e.y1 < 2f * h) {
                        // 바로 위에서 모으던 수식(식 번호 "(3.1)" 등)과 한 그림으로
                        equation = e.union(r.box)
                        equationText.append(r.text).append(' ')
                        equationLastBaseline = r.box.y1
                        prevBottom = max(prevBottom, r.box.y1)
                        continue
                    }
                    flushEquation()
                    flush()
                    addFigure(r.box, colW, clean(r.text))
                    prevBottom = max(prevBottom, r.box.y1)
                }
            }

            for (row in rows) {
                emitRegionsAbove(row.box.y0)

                // 1) 줄 사이 큰 빈 구간에 잉크가 있으면 그림
                val gapAbove = row.box.y0 - prevBottom
                val bigGap = gapAbove > max(2.0f * h, leading + 1.2f * h)
                if (bigGap) {
                    flushEquation()
                    val ink = page.ink?.inkBounds(
                        Box(figL, prevBottom + 0.3f * h, figR, row.box.y0 - 0.3f * h)
                    )
                    if (ink != null && !isRule(ink, h) && figures.none { overlapRatio(it.box, ink) > 0.5f }) {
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
                    equationText.append(row.text).append(' ')
                    equationLastBaseline = row.baseline
                    prevBottom = max(prevBottom, row.box.y1)
                    continue
                }
                flushEquation()

                /** 앞줄이 문단의 끝처럼 보이는가: 문장이 끝났거나 오른쪽 끝까지 가지 않은 짧은 줄. */
                fun looksFinished(prevRow: Row) =
                    endsSentence(prevRow.text) || prevRow.box.x1 < colR - max(2f * h, 0.12f * colW)

                val indent = row.box.x0 - colL
                val isIndented = indent > 0.8f * h && indent < 0.3f * colW

                // 3) 제목: 본문보다 큰 글자의 짧은 줄
                if (row.size > 1.15f * h && row.text.length < 120 && row.box.width < 0.9f * colW) {
                    flush()
                    val last = blocks.lastOrNull()
                    val p = prev
                    if (last is Heading && p != null && row.baseline - p.baseline < 2f * row.size) {
                        blocks[blocks.size - 1] = last.copy(text = last.text + " " + headingText(row.text))
                    } else {
                        blocks += Heading(page.index, headingText(row.text))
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
                    // 들여쓰기는 앞줄보다 들어갔고 앞줄이 문단 끝처럼 보일 때만 새 문단:
                    // 들여 쓴 상자(예제·정의) 안의 줄, 내어쓰기 목록의 둘째 줄에서 끊지 않는다
                    isIndented && row.box.x0 > p.box.x0 + 0.8f * h && looksFinished(p) -> true
                    // 목록 항목(a. b. 1. 2. …)의 첫 줄
                    startsListItem(row.text) && looksFinished(p) -> true
                    // 내어쓰기: 문단의 이어지는 줄들보다 왼쪽으로 나오면(상자가 끝남, 다음 항목) 새 문단
                    paraLines >= 2 && row.box.x0 < paraBodyX - 0.8f * h -> true
                    p.box.x1 < colR - max(2f * h, 0.12f * colW) && endsSentence(p.text) -> true
                    else -> false
                }
                if (startNew) {
                    flush()
                    para = StringBuilder()
                    // 쪽의 첫 줄이 들여쓰기 없이 시작하면 앞 쪽 문단의 연속일 수 있다
                    paraStartsNew = !(s == 0 && p == null && blocks.none { it !is Figure } && !isIndented &&
                        !startsListItem(row.text))
                    paraLines = 0
                }
                appendLine(para!!, clean(row.text))
                paraBox = paraBox?.union(row.box) ?: row.box
                for (b in row.inlines) {
                    val pad = 0.15f * h
                    val box = Box(max(0f, b.x0 - pad), max(0f, b.y0 - pad), min(page.width, b.x1 + pad), min(page.height, b.y1 + pad))
                    paraInlines += InlineMath(page.index, box, box.width / h, box.height / h)
                }
                paraLines++
                if (paraLines == 2) paraBodyX = row.box.x0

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
            emitRegionsAbove(Float.MAX_VALUE)

            // 마지막 줄 아래 빈 구간의 그림
            if (bottom - prevBottom > 2f * h) {
                page.ink?.inkBounds(Box(figL, prevBottom + 0.3f * h, figR, bottom))
                    ?.takeIf { !isRule(it, h) }?.let { addFigure(it, colW) }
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

    private fun headingText(t: String) = clean(t.replace(INLINE_MARK.toString(), ""))

    fun clean(text: String): String {
        var t = text
        for ((k, v) in LIGATURES) t = t.replace(k, v)
        return t.replace(Regex("""\s+"""), " ").trim()
    }

    /** 잉크 상자(위아래 3pt 여백 포함)가 가로 구분선처럼 얇은가. */
    private fun isRule(ink: Box, h: Float) = ink.height - 6f < 0.5f * h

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
                    out[prevIdx] = prevPara.copy(
                        text = sb.toString(),
                        continuesToNext = next.continuesToNext,
                        inlines = prevPara.inlines + next.inlines,
                        sources = prevPara.sources + next.sources,
                    )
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
