package io.github.xoxow.reading.reflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 확률 교재(Word로 만든 PDF)에서 본 사례를 줄인 것.
 * 본문 글자 크기 12.8pt, 줄 간격 17pt, 본문 90~520pt.
 */
class InlineAndListTest {

    private val W = 612f
    private val H = 792f

    /** 글자 폭을 6pt로 친 줄 조각. xs는 글자마다 왼쪽 끝. */
    private fun frag(x: Float, baseline: Float, text: String, size: Float = 12.8f, top: Float = baseline - 10.5f, bottom: Float = baseline + 2.3f): Line {
        val n = text.codePointCount(0, text.length)
        return Line(Box(x, top, x + 6f * n, bottom), text, baseline, size, FloatArray(n) { x + 6f * it })
    }

    private fun reflowText(vararg lines: Line): List<Block> {
        val page = PageInput(0, W, H, lines.toList())
        return PageReflow.reflow(page, RunningElements.learn(listOf(page))).blocks
    }

    private fun paragraphs(blocks: List<Block>) = blocks.filterIsInstance<Paragraph>().map { it.text }

    @Test
    fun inlineMathGoesIntoTheGapOfTheProseLine() {
        // MuPDF: 문장 줄은 수식 자리를 빈칸 둘로 비운 한 조각, 수식 글자는 따로
        val prose = frag(90f, 50f, "there were  types of fish")
        val r = frag(90f + 6f * 11, 50f, "𝑟")
        assertEquals("there were 𝑟 types of fish", Rows.group(listOf(prose, r)).single().text)
    }

    @Test
    fun nestedInsertsAreKept() {
        // "and say that" ← "(𝑛" ← "𝑟)" : 끼운 조각 속에 다시 끼운 조각 (모두 본문 높이 안: 글자로 남는다)
        val host = frag(90f, 50f, "and say that  (read as)")
        val open = Line(Box(166f, 40f, 180f, 52f), "(𝑛", 50f, 12.8f, floatArrayOf(166f, 171f))
        val close = Line(Box(176f, 40f, 189f, 52f), "𝑟)", 50f, 12.8f, floatArrayOf(176f, 182f))
        val text = Rows.group(listOf(host, open, close)).single().text
        assertTrue(text, text.contains("(𝑛 𝑟)"))
    }

    @Test
    fun binomialInProseBecomesOneInlineImage() {
        // 실제 21쪽: "(𝑛"은 본문 위로, "𝑟)"는 아래로 튀어나온다. "𝑟)"는 기준선이 8pt 아래라 따로 묶이지만
        // 문장 줄과 세로로 겹치므로 붙이고, 두 조각을 한 장의 그림으로 만든다
        val prose = frag(90f, 100f, "and say that  represents the number of possible")
        val open = Line(Box(166f, 81f, 180f, 103f), "(𝑛", 100f, 13.4f, floatArrayOf(166f, 171f))
        val close = Line(Box(173f, 89f, 186f, 111f), "𝑟)", 108.4f, 13.4f, floatArrayOf(173f, 179f))
        val rows = Rows.group(listOf(prose, open, close))
        assertEquals(1, rows.size)
        val row = rows[0]
        assertEquals("and say that $INLINE_MARK represents the number of possible", row.text)
        assertEquals(listOf(Box(166f, 81f, 186f, 111f)), row.inlines)
    }

    @Test
    fun fractionInProseBecomesOneInlineImage() {
        // "There are  = 1140" 속 분수: 분자·분모를 함께 붙여 한 장의 그림으로(한쪽만 글자로 붙으면 틀린 식이 된다)
        val prose = frag(110f, 100f, "There are  = 1140 possible committees.")
        val num = frag(200f, 94f, "20·19·18", top = 84f, bottom = 97f)
        val den = frag(203f, 108f, "3·2·1", top = 98f, bottom = 111f)
        val rows = Rows.group(listOf(prose, num, den))
        val row = rows.single()
        assertFalse(row.text, row.text.contains("3·2·1") || row.text.contains("20·19·18"))
        assertEquals(1, row.inlines.size)
        assertEquals(Box(200f, 84f, 248f, 111f), row.inlines[0])
    }

    @Test
    fun paragraphCarriesInlineImagesInOrder() {
        val prose = frag(90f, 100f, "Thus,  represents the number of groups of size that could be selected")
        val open = Line(Box(124f, 81f, 136f, 103f), "(𝑛", 100f, 13.4f, floatArrayOf(124f, 129f))
        val close = Line(Box(131f, 89f, 143f, 111f), "𝑟)", 108.4f, 13.4f, floatArrayOf(131f, 137f))
        val para = reflowText(prose, open, close).filterIsInstance<Paragraph>().single()
        assertEquals(1, para.text.count { it == INLINE_MARK })
        assertEquals(1, para.inlines.size)
        assertTrue(para.inlines[0].heightEm > 1.5f)
    }

    private val body = List(6) { "the quick brown fox jumps over the lazy dog and keeps running far" }

    @Test
    fun indentedBoxIsOneParagraph() {
        // 본문(90) 다음 들여 쓴 상자(110) 안의 세 줄은 한 문단
        val lines = body.mapIndexed { i, t -> Line(Box(90f, 40f + 17f * i, 520f, 52f + 17f * i), t) } +
            listOf(
                "A committee of 3 is to be formed from a group of 20 people. How many",
                "different committees are possible if we choose them at random from",
                "the group of twenty people that we described in the previous example?",
            ).mapIndexed { i, t -> Line(Box(110f, 150f + 17f * i, 520f, 162f + 17f * i), t) }
        val paras = paragraphs(reflowText(*lines.toTypedArray()))
        assertEquals(2, paras.size)
        assertTrue(paras[1].startsWith("A committee") && paras[1].endsWith("previous example?"))
    }

    @Test
    fun hangingIndentListSplitsAtItemsOnly() {
        val lines = body.mapIndexed { i, t -> Line(Box(90f, 40f + 17f * i, 520f, 52f + 17f * i), t + ".") } + listOf(
            Line(Box(148f, 150f, 520f, 162f), "b. If a student is chosen randomly, what is the probability that he or she is"),
            Line(Box(161f, 167f, 330f, 179f), "taking exactly one language class?"),
            Line(Box(148f, 184f, 520f, 196f), "c. If 2 students are chosen randomly, what is the probability that at least 1"),
            Line(Box(161f, 201f, 330f, 213f), "is taking a language class?"),
            Line(Box(148f, 218f, 400f, 230f), "d. How many people do not read any newspapers?"),
        )
        val paras = paragraphs(reflowText(*lines.toTypedArray()))
        assertEquals(
            listOf(
                "b. If a student is chosen randomly, what is the probability that he or she is taking exactly one language class?",
                "c. If 2 students are chosen randomly, what is the probability that at least 1 is taking a language class?",
                "d. How many people do not read any newspapers?",
            ),
            paras.drop(1),
        )
    }

    @Test
    fun pageNumberForms() {
        for (t in listOf("21 of 848", "Page 12", "12 / 300", "- 7 -", "xii")) {
            assertTrue(t, RunningElements.looksLikePageNumber(t))
        }
        assertFalse(RunningElements.looksLikePageNumber("Solution"))
    }

    @Test
    fun repeatedWordAtDifferentHeightsIsNotARunningHeader() {
        // "Solution"이 여러 쪽 아래쪽에 나오지만 높이가 제각각이면 머리말이 아니다
        val pages = (0 until 6).map { p ->
            val y = 680f + 15f * p
            PageInput(p, W, H, listOf(
                Line(Box(90f, 300f, 520f, 312f), "body text that differs on every page number $p here"),
                Line(Box(110f, y, 170f, y + 14f), "Solution"),
            ))
        }
        val running = RunningElements.learn(pages)
        assertFalse(pages.any { p -> p.lines.any { running.isRunning(p, it) && it.text == "Solution" } })
    }
}
