package io.github.xoxow.reading.reflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Book of Proof(TeX)에서 본 그림·표·글 상자를 줄인 것. 본문 글자 10.9pt, 줄 간격 14pt. */
class FigureRegionsTest {

    private val W = 504f
    private val H = 720f

    private fun line(x0: Float, y: Float, text: String, w: Float = 5.5f * text.length) =
        Line(Box(x0, y - 9f, x0 + w, y + 2f), text, y, 10.9f)

    private val body = List(8) { i ->
        line(79f, 60f + 14f * i, "the quick brown fox jumps over the lazy dog and keeps on running far", 371f)
    }

    private fun reflow(lines: List<Line>, graphics: List<Box>): List<Block> {
        val page = PageInput(0, W, H, lines, graphics = graphics)
        return PageReflow.reflow(page, RunningElements.learn(listOf(page))).blocks
    }

    @Test
    fun treeDiagramBecomesOneFigureWithItsLabels() {
        // 갈래 그림: 선 여러 개와 "Insert a?", "Yes", "No" 같은 라벨
        val labels = listOf(
            line(160f, 200f, "Insert a?"), line(230f, 200f, "Insert b?"), line(300f, 200f, "Insert c?"),
            line(200f, 240f, "No"), line(200f, 300f, "Yes"), line(260f, 230f, "{b}"), line(330f, 260f, "{a,b}"),
        )
        val strokes = listOf(
            Box(180f, 210f, 240f, 250f), Box(180f, 250f, 240f, 310f), Box(240f, 215f, 320f, 245f),
            Box(240f, 255f, 320f, 290f), Box(170f, 205f, 172f, 320f),
        )
        val caption = line(150f, 340f, "Figure 1.3. A tree for listing subsets")
        val blocks = reflow(body + labels + caption, strokes)
        val figs = blocks.filterIsInstance<Figure>()
        assertEquals(1, figs.size)
        assertTrue(figs[0].text, figs[0].text.contains("Insert a?") && figs[0].text.contains("Yes"))
        val texts = blocks.filterIsInstance<Paragraph>().map { it.text }
        assertFalse(texts.toString(), texts.any { it.contains("Insert") || it == "No" || it.startsWith("Yes") })
        assertTrue(texts.any { it.startsWith("Figure 1.3.") })
    }

    @Test
    fun ruledTableBecomesOneFigure() {
        val rows = (0 until 5).flatMap { r ->
            val y = 220f + 14f * r
            listOf("P", "Q", "∼P", "P ⇒ Q").mapIndexed { c, t -> line(170f + 45f * c, y, if (r == 0) t else listOf("T", "F")[(r + c) % 2]) }
        }
        val grid = (0..5).map { r -> Box(165f, 209f + 14f * r, 360f, 209.5f + 14f * r) } +
            (0..4).map { c -> Box(165f + 48f * c, 209f, 165.5f + 48f * c, 279f) }
        val figs = reflow(body + rows, grid).filterIsInstance<Figure>()
        assertEquals(1, figs.size)
        assertTrue(figs[0].box.x0 <= 165f && figs[0].box.x1 >= 360f)
    }

    @Test
    fun framedFactStaysText() {
        // "Fact 1.1" 테두리 상자 속 문장은 글이다
        val fact = line(120f, 220f, "Fact 1.1 If A and B are finite sets, then |A × B| = |A|·|B|.", 280f)
        val frame = listOf(Box(110f, 205f, 410f, 206f), Box(110f, 226f, 410f, 227f), Box(110f, 205f, 111f, 227f), Box(409f, 205f, 410f, 227f))
        val blocks = reflow(body + fact, frame)
        assertTrue(blocks.none { it is Figure })
        assertTrue(blocks.filterIsInstance<Paragraph>().any { it.text.startsWith("Fact 1.1") })
    }

    @Test
    fun frameAroundTheoremWithWideMathStaysText() {
        // 정리 상자: 수식 조각이 넓어도 다섯 단어 넘는 문장이 있으면 글 상자
        val inside = listOf(
            line(100f, 230f, "∑ (n1,...,nr) x1^n1 x2^n2 ··· xr^nr = (x1 + x2 + ··· + xr)^n", 330f),
            line(100f, 250f, "∑ n1 + ··· + nr = n", 200f),
            line(100f, 270f, "That is, the sum is over all nonnegative integer vectors", 300f),
        )
        val frame = listOf(Box(90f, 215f, 450f, 215f), Box(90f, 280f, 450f, 280f), Box(90f, 215f, 91f, 280f), Box(450f, 215f, 450f, 280f))
        val blocks = reflow(body + inside, frame)
        // 수식 줄은 기존 규칙대로 수식 그림이 될 수 있지만, 문장은 글로 남고 상자 전체가 그림이 되지는 않는다
        assertTrue(blocks.filterIsInstance<Paragraph>().any { it.text.startsWith("That is") })
        assertTrue(blocks.filterIsInstance<Figure>().none { it.text.contains("That is") })
    }

    @Test
    fun smallGraphicInsideASentenceBecomesInlineImage() {
        // "Let A = {⚀,⚁,…} be the set": 주사위 눈은 문장 속 그림 조각
        val y = 220f
        val sentence = listOf(line(79f, y, "Example 1.3 Let A = {", 110f), line(270f, y, "} be the set consisting of the six faces", 180f))
        val dice = (0 until 6).map { k -> Box(195f + 12f * k, y - 12f, 205f + 12f * k, y + 6f) }
        val blocks = reflow(body + sentence, dice)
        assertTrue(blocks.none { it is Figure })
        val p = blocks.filterIsInstance<Paragraph>().single { it.text.startsWith("Example") }
        assertEquals(1, p.inlines.size)
        assertTrue(p.text, p.text.contains(INLINE_MARK))
    }

    @Test
    fun paragraphTailNextToFigureIsNotALabel() {
        // 그림 바로 위 문단의 끝 줄 "an exercise."는 라벨로 끌려가지 않는다
        val tail = line(79f, 186f, "an exercise.", 60f)
        val labels = listOf(line(200f, 215f, "A"), line(260f, 215f, "B"))
        val venn = listOf(Box(190f, 200f, 250f, 250f), Box(220f, 200f, 280f, 250f))
        val blocks = reflow(body + tail + labels, venn)
        assertTrue(blocks.filterIsInstance<Paragraph>().any { it.text.endsWith("an exercise.") })
        assertFalse(blocks.filterIsInstance<Figure>().single().text.contains("exercise"))
    }

    @Test
    fun inflatedBraceBoxIsDeflated() {
        // TeX 중괄호: 글리프는 보통 크기인데 줄 상자가 윗줄까지 부푼다
        val above = line(79f, 153.6f, "a of B, we have a choice: insert it into the set", 371f)
        val brace = Line(Box(377f, 148f, 401f, 169f), "{} or", 167.8f, 11f)
        val fixed = LineBoxes.deflate(listOf(above, brace))
        assertTrue(fixed[1].box.y0 >= 156f)
        // 기준선이 같은 문장과만 있으면(이항계수) 그대로
        val prose = line(90f, 100f, "and say that the number of possible groups is", 300f)
        val binom = Line(Box(166f, 81f, 180f, 103f), "(𝑛", 100f, 13.4f)
        assertEquals(binom.box, LineBoxes.deflate(listOf(prose, binom))[1].box)
    }

    @Test
    fun paragraphRemembersWhereItCameFrom() {
        val p = reflow(body, emptyList()).filterIsInstance<Paragraph>().first()
        assertEquals(1, p.sources.size)
        assertEquals(79f, p.sources[0].box.x0, 0.01f)
    }
}
