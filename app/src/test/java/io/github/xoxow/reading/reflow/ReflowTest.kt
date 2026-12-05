package io.github.xoxow.reading.reflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 가상의 페이지(612×792pt, 본문 72~540pt, 줄 높이 12pt, 줄 간격 4pt)로 규칙을 확인한다.
 */
class ReflowTest {

    private val W = 612f
    private val H = 792f
    private val L = 72f
    private val R = 540f

    /** y 위치에 본문 한 줄. indent는 들여쓰기(pt), right는 줄 끝 x. */
    private fun line(y: Float, text: String, indent: Float = 0f, right: Float = R, height: Float = 12f) =
        Line(Box(L + indent, y, right, y + height), text)

    private fun bodyLines(startY: Float, texts: List<String>): List<Line> =
        texts.mapIndexed { i, t -> line(startY + i * 16f, t) }

    private fun page(index: Int, lines: List<Line>, ink: InkProbe? = null) =
        PageInput(index, W, H, lines, ink)

    private fun header(index: Int) = listOf(
        Line(Box(L, 36f, 300f, 46f), "CHAPTER 1. SETS AND LOGIC"),
        Line(Box(500f, 36f, R, 46f), "${index + 10}"),
    )

    private fun footer(index: Int) = Line(Box(296f, 750f, 316f, 760f), "${index + 10}")

    private val WORDS = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet")

    /** 쪽마다 글자가 다른 본문(실제 책처럼 본문 줄은 쪽마다 반복되지 않는다). */
    private fun longTextFor(p: Int) = List(10) { "the quick brown fox jumps over the lazy dog ${WORDS[p]} ${WORDS[it]}" }

    private val longText = longTextFor(0)

    @Test
    fun removesRepeatedHeadersAndPageNumbers() {
        val pages = (0 until 6).map { i ->
            page(i, header(i) + bodyLines(80f, longTextFor(i)) + footer(i))
        }
        val running = RunningElements.learn(pages)
        val result = PageReflow.reflow(pages[2], running)
        assertEquals(3, result.removed.size)
        val text = result.blocks.filterIsInstance<Paragraph>().joinToString(" ") { it.text }
        assertFalse(text.contains("CHAPTER"))
        assertFalse(text.contains(" 12 ") || text.startsWith("12"))
    }

    @Test
    fun keepsFirstBodyLineThatIsNotRepeated() {
        val pages = (0 until 6).map { i -> page(i, bodyLines(60f, listOf("Unique opening ${WORDS[i]}") + longTextFor(i))) }
        val running = RunningElements.learn(pages)
        val result = PageReflow.reflow(pages[0], running)
        assertTrue(result.removed.isEmpty())
    }

    @Test
    fun joinsHyphenatedWords() {
        val sb = StringBuilder("this state-")
        PageReflow.appendLine(sb, "ment is true")
        assertEquals("this statement is true", sb.toString())

        val sb2 = StringBuilder("see Section-")
        PageReflow.appendLine(sb2, "Two")
        assertEquals("see Section- Two", sb2.toString())
    }

    @Test
    fun splitsParagraphsOnIndentAndShortLastLine() {
        val lines = listOf(
            line(100f, "First paragraph starts here and runs to the end", indent = 18f),
            line(116f, "of the column without stopping at all here and"),
            line(132f, "ends here.", right = 200f),
            line(148f, "Second paragraph begins with an indent and goes", indent = 18f),
            line(164f, "on to the end of the column like the first one."),
        )
        val result = PageReflow.reflow(page(0, lines), RunningElements.learn(emptyList()))
        val paras = result.blocks.filterIsInstance<Paragraph>()
        assertEquals(2, paras.size)
        assertTrue(paras[0].text.endsWith("ends here."))
        assertTrue(paras[1].text.startsWith("Second"))
    }

    @Test
    fun detectsHeadingByLargerText() {
        val lines = listOf(Line(Box(L, 80f, 300f, 100f), "1.2 Propositions")) +
            bodyLines(110f, longText)
        val result = PageReflow.reflow(page(0, lines), RunningElements.learn(emptyList()))
        val first = result.blocks.first()
        assertTrue(first is Heading)
        assertEquals("1.2 Propositions", (first as Heading).text)
    }

    @Test
    fun placesFigureWhereGapHasInk() {
        val top = bodyLines(100f, longText.take(4))           // 100..160
        val bottomLines = bodyLines(400f, longText.take(4))   // 400..460
        val figureBox = Box(150f, 200f, 450f, 360f)
        val ink = InkProbe { region ->
            if (region.y0 <= figureBox.y0 && region.y1 >= figureBox.y1) figureBox else null
        }
        val result = PageReflow.reflow(page(0, top + bottomLines, ink), RunningElements.learn(emptyList()))
        val kinds = result.blocks.map { it::class.simpleName }
        assertEquals(listOf("Paragraph", "Figure", "Paragraph"), kinds)
        assertEquals(figureBox, (result.blocks[1] as Figure).box)
    }

    @Test
    fun ignoresEmptyGap() {
        val lines = bodyLines(100f, longText.take(4)) + bodyLines(400f, longText.take(4))
        val result = PageReflow.reflow(page(0, lines, InkProbe { null }), RunningElements.learn(emptyList()))
        assertTrue(result.blocks.none { it is Figure })
    }

    @Test
    fun mergesParagraphAcrossPages() {
        val p0 = page(0, bodyLines(100f, longText.take(3)) + line(148f, "and the sentence goes on to the very end of the"))
        val p1 = page(1, listOf(
            line(100f, "next page where it finally ends.", right = 300f),
            line(116f, "A new paragraph starts here with an indent and", indent = 18f),
            line(132f, "continues to the end of the column as usual here."),
        ))
        val running = RunningElements.learn(emptyList())
        val r0 = PageReflow.reflow(p0, running)
        val r1 = PageReflow.reflow(p1, running)
        assertTrue((r0.blocks.last() as Paragraph).continuesToNext)
        assertFalse((r1.blocks.first() as Paragraph).startsNew)

        val out = Assembler.assemble(listOf(r0, r1))
        val paras = out.filterIsInstance<Paragraph>()
        assertEquals(2, paras.size)
        assertTrue(paras[0].text.endsWith("very end of the next page where it finally ends."))
    }

    @Test
    fun readsTwoColumnsLeftThenRight() {
        val left = (0 until 10).map { i -> Line(Box(72f, 100f + i * 16, 290f, 112f + i * 16), "left column line number $i") }
        val right = (0 until 10).map { i -> Line(Box(322f, 100f + i * 16, 540f, 112f + i * 16), "right column line number $i") }
        val streams = Columns.split(right + left)
        assertEquals(2, streams.size)
        assertTrue(streams[0].all { it.text.startsWith("left") })
        assertTrue(streams[1].all { it.text.startsWith("right") })
    }

    @Test
    fun singleColumnIsNotSplit() {
        val lines = bodyLines(100f, longText)
        assertEquals(1, Columns.split(lines).size)
    }

    // ── 수식·첨자 (실기기 스크린샷에서 나온 사례) ──

    @Test
    fun classifiesMathRows() {
        assertTrue(MathText.isMathRow("n!"))
        assertTrue(MathText.isMathRow("9!"))
        assertTrue(MathText.isMathRow("4! 3! 2! \uFFFD1260"))
        assertTrue(MathText.isMathRow("\uD835\uDC43\uFFFD\uD835\uDC43\uFFFD\uD835\uDC38\uFFFD\uD835\uDC45"))
        assertTrue(MathText.isMathRow("n\uFFFD! n\uFFFD! \u22EF n\uFFFD!"))
        assertFalse(MathText.isMathRow("there are"))
        assertFalse(MathText.isMathRow("Solution"))
        assertFalse(MathText.isMathRow("Example 3e"))
        assertFalse(MathText.isMathRow("1.4 Combinations"))
        assertFalse(MathText.isMathRow("there are 6!/\uFFFD3! 2!\uFFFD\uFFFD60 possible letter"))
    }

    @Test
    fun subscriptStaysOnItsLine() {
        // "of which n" + 아래첨자 "1" + " are alike" : 첨자는 기준선이 3pt 내려가고 글자가 작다
        val main = Line(Box(72f, 100f, 300f, 112f), "different objects, of which n", baseline = 109f, size = 12f)
        val sub = Line(Box(301f, 105f, 306f, 113f), "1", baseline = 112f, size = 8f)
        val rest = Line(Box(308f, 100f, 540f, 112f), "are alike, and so on to the end", baseline = 109f, size = 12f)
        val next = Line(Box(72f, 116f, 540f, 128f), "and the next line of the same paragraph goes here", baseline = 125f, size = 12f)
        val rows = Rows.group(listOf(sub, rest, next, main))
        assertEquals(2, rows.size)
        assertEquals("different objects, of which n 1 are alike, and so on to the end", rows[0].text)
    }

    @Test
    fun tallMathLineDoesNotSplitParagraph() {
        // 수식 글꼴 때문에 줄 상자가 위아래로 부푼 줄: 기준선 간격은 그대로이므로 문단이 이어져야 한다
        val lines = listOf(
            Line(Box(72f, 100f, 540f, 112f), "made from a set of 4 white flags, 3 red flags, and", baseline = 109f, size = 12f),
            Line(Box(72f, 110f, 540f, 134f), "2 blue flags if all flags of the same color are", baseline = 125f, size = 12f),
            Line(Box(72f, 132f, 540f, 144f), "identical and nothing else is different at all?", baseline = 141f, size = 12f),
        )
        val result = PageReflow.reflow(page(0, lines), RunningElements.learn(emptyList()))
        assertEquals(1, result.blocks.filterIsInstance<Paragraph>().size)
    }

    @Test
    fun displayEquationBecomesOneImage() {
        val lines = listOf(
            line(100f, "In general, the same reasoning shows that there are"),
            Line(Box(280f, 124f, 300f, 136f), "n!", baseline = 133f, size = 12f),                     // 분자
            Line(Box(250f, 142f, 340f, 154f), "n\uFFFD! n\uFFFD! \u22EF n\uFFFD!", baseline = 151f, size = 12f), // 분모
            line(166f, "different permutations of objects, of which are alike."),
        )
        val result = PageReflow.reflow(page(0, lines), RunningElements.learn(emptyList()))
        val kinds = result.blocks.map { it::class.simpleName }
        assertEquals(listOf("Paragraph", "Figure", "Paragraph"), kinds)
        val fig = result.blocks[1] as Figure
        assertTrue(fig.box.y0 < 124f && fig.box.y1 > 154f)
        assertTrue(fig.box.x0 < 250f && fig.box.x1 > 340f)
    }
}
