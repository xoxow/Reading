package io.github.xoxow.reading.reflow

import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 선·면·이미지로 그린 그림과 표의 영역을 찾는다.
 *
 * 그려진 도형만으로는 판단할 수 없다. 제목을 두른 상자, 정리(Fact)를 두른 테두리, 분수 막대,
 * 구분선도 모두 도형이기 때문이다. 그래서 도형은 "후보"일 뿐이고, 결정은 그 안의 글자가 한다:
 * - 안의 글이 대부분 문장(영어 단어 3개 이상)이나 제목이면 글 상자다. 글로 둔다.
 * - 라벨(Yes/No, A∪B, T/F 같은 짧은 조각)뿐이면 그림·표다. 주변 라벨까지 끌어모아 한 장의 그림으로 만든다.
 */
object FigureRegions {

    /**
     * 그림 영역과 그 안에 있던 글자 줄(글로 보기용).
     * inline: 문장 줄 속에 놓인 작은 그림(예: 주사위 눈). 따로 떼지 않고 문장 속 그림 조각으로 넣는다.
     */
    class Region(val box: Box, val lines: List<Line>, val inline: Boolean = false) {
        val text: String get() = lines.sortedWith(compareBy({ it.baseline }, { it.box.x0 })).joinToString(" ") { it.text }
    }

    /** 이 비율 이상이 문장이면 그림이 아니라 글 상자. */
    private const val SENTENCE_SHARE = 0.4f

    fun find(page: PageInput, lines: List<Line>, h: Float): List<Region> {
        val pageArea = page.width * page.height
        val shapes = page.graphics.mapNotNull { g ->
            val b = Box(max(0f, g.x0), max(0f, g.y0), min(page.width, g.x1), min(page.height, g.y1))
            b.takeIf { it.width > 0f || it.height > 0f }?.takeIf { it.width * it.height < 0.5f * pageArea }
        }
        if (shapes.isEmpty()) return emptyList()

        // 1) 가까운 도형끼리 묶는다(표의 칸 선, 벤 다이어그램의 원과 칠한 면)
        val clusters = cluster(shapes, 0.5f * h)

        // 2) 안의 글이 문장이 아닌 묶음만 그림 후보. 충분히 큰 것이 씨앗, 작은 것은 씨앗 옆에 있을 때만 붙는다
        fun notText(c: Box): Boolean {
            val inside = lines.filter { coverage(it.box, c) >= 0.6f }
            val total = inside.sumOf { it.box.width.toDouble() }
            // 다섯 단어 넘는 진짜 문장이 하나라도 있으면 글 상자(정리 상자 속 수식이 넓어도)
            if (inside.any { MathText.proseWords(it.text) >= 5 }) return false
            val sentences = inside.filter { isSentence(it, h) }.sumOf { it.box.width.toDouble() }
            return total == 0.0 || sentences < SENTENCE_SHARE * total
        }
        val (big, small) = clusters.filter(::notText).partition { it.width >= 1.5f * h && it.height >= 1.5f * h }
        if (big.isEmpty()) return emptyList()

        // 3) 이웃한 조각을 합친다: 씨앗 가까이의 작은 도형, 나란히 놓인 (a)(b)(c) 그림
        var boxes = mergeNear(big, h)
        // 작은 도형은 홀로 그림이 되지 않는다: 2h 안의 씨앗에 바로 합친다
        val seeds = boxes.toMutableList()
        for (sm in small) {
            val k = seeds.indices.firstOrNull { intersects(sm, grow(seeds[it], 2f * h)) } ?: continue
            seeds[k] = seeds[k].union(sm)
        }
        boxes = mergeNear(seeds, h)

        // 4) 주변의 라벨 줄을 끌어들인다. 같은 줄에 문장이 걸쳐 있으면 그 줄은 본문이다
        val taken = Collections.newSetFromMap(IdentityHashMap<Line, Boolean>())
        lines.filter { l -> boxes.any { coverage(l.box, it) >= 0.6f } }.forEach { taken += it }
        val sentenceLines = lines.filter { isSentence(it, h) }
        for (round in 0 until 4) {
            var grew = false
            boxes = boxes.map { b ->
                var r = b
                val near = grow(b, 1.2f * h)
                for (l in lines) {
                    if (l in taken || isSentence(l, h) || l.size > 1.15f * h) continue
                    if (!intersects(l.box, near)) continue
                    val sharesRowWithSentence = sentenceLines.any { s ->
                        s.box.vOverlap(l.box) > 0.5f * min(s.box.height, l.box.height) && coverage(s.box, b) < 0.6f
                    }
                    if (sharesRowWithSentence) continue
                    // 문단의 끝 줄("an exercise."): 바로 위·아래 문장 줄과 왼쪽 끝이 맞으면 본문이다
                    val tailOfParagraph = MathText.proseWords(l.text) >= 1 && sentenceLines.any { s ->
                        abs(s.box.x0 - l.box.x0) < h && abs(s.baseline - l.baseline) < 2.5f * h
                    }
                    if (tailOfParagraph) continue
                    taken += l
                    r = r.union(l.box)
                    grew = true
                }
                r
            }
            boxes = mergeNear(boxes, h)
            if (!grew) break
        }

        val pad = 0.2f * h
        return boxes.sortedBy { it.y0 }.map { b ->
            val inside = lines.filter { coverage(it.box, b) >= 0.6f }
            // 같은 줄 높이에 문장이 이어지는 낮은 그림은 문장 속 그림
            val inline = b.height <= 3f * h && sentenceLines.any { s ->
                coverage(s.box, b) < 0.6f && s.box.vOverlap(b) > 0.5f * min(s.box.height, b.height)
            }
            Region(Box(max(0f, b.x0 - pad), max(0f, b.y0 - pad), min(page.width, b.x1 + pad), min(page.height, b.y1 + pad)), inside, inline)
        }
    }

    /** 문장 줄: 영어 단어 3개 이상, 또는 본문보다 큰 글씨의 낱말(제목). */
    fun isSentence(l: Line, h: Float): Boolean {
        val words = MathText.proseWords(l.text)
        return words >= 3 || (l.size > 1.15f * h && words >= 1)
    }

    /** a 넓이 중 b 안에 든 비율. 높이나 폭이 0이면 중심이 안에 드는지로 본다. */
    fun coverage(a: Box, b: Box): Float {
        val w = min(a.x1, b.x1) - max(a.x0, b.x0)
        val hh = min(a.y1, b.y1) - max(a.y0, b.y0)
        val area = a.width * a.height
        if (area <= 0f) {
            val cx = (a.x0 + a.x1) / 2f
            return if (cx >= b.x0 && cx <= b.x1 && a.cy >= b.y0 && a.cy <= b.y1) 1f else 0f
        }
        if (w <= 0f || hh <= 0f) return 0f
        return w * hh / area
    }

    private fun intersects(a: Box, b: Box) = a.x0 <= b.x1 && b.x0 <= a.x1 && a.y0 <= b.y1 && b.y0 <= a.y1

    private fun grow(b: Box, d: Float) = Box(b.x0 - d, b.y0 - d, b.x1 + d, b.y1 + d)

    /** 간격 gap 안에 닿는 상자끼리 묶어 각 묶음을 감싸는 상자를 돌려준다. */
    fun cluster(boxes: List<Box>, gap: Float): List<Box> {
        val n = boxes.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        // 위쪽 끝으로 정렬해 쓸어 가며, 아래로 gap 넘게 떨어진 것은 더 보지 않는다
        val order = (0 until n).sortedBy { boxes[it].y0 }
        for ((k, i) in order.withIndex()) {
            val a = grow(boxes[i], gap)
            for (m in k + 1 until n) {
                val j = order[m]
                if (boxes[j].y0 > a.y1) break
                if (intersects(a, boxes[j])) parent[find(i)] = find(j)
            }
        }
        return (0 until n).groupBy { find(it) }.values.map { g -> g.map { boxes[it] }.reduce(Box::union) }
    }

    /** 간격 h 안에 닿거나, 나란히 놓여(세로로 절반 이상 겹침) 가로 간격이 3h 이하인 상자를 합친다. */
    private fun mergeNear(boxes: List<Box>, h: Float): List<Box> {
        var cur = cluster(boxes, h)
        while (true) {
            var merged = false
            outer@ for (i in cur.indices) for (j in i + 1 until cur.size) {
                val a = cur[i]
                val b = cur[j]
                val side = a.vOverlap(b) > 0.5f * min(a.height, b.height) &&
                    max(a.x0, b.x0) - min(a.x1, b.x1) <= 3f * h
                if (side) {
                    cur = cur.filterIndexed { k, _ -> k != i && k != j } + a.union(b)
                    merged = true
                    break@outer
                }
            }
            if (!merged) return cur
            cur = cluster(cur, h)
        }
    }
}
