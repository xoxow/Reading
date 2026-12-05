package io.github.xoxow.reading.reflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayOverridesTest {
    private val para = Paragraph(3, "text", true, false, sources = listOf(PageBox(3, Box(80f, 100f, 450f, 160f))))
    private val fig = Figure(3, Box(150f, 200f, 380f, 300f), 370f, "T F")

    @Test
    fun overrideFollowsTheBlockAfterReconversion() {
        val o = DisplayOverrides()
        o.set(para, DisplayMode.IMAGE)
        // 다시 변환해 문단 경계가 조금 달라져도(위로 한 줄 늘어남) 같은 자리의 블록에 붙는다
        val again = para.copy(sources = listOf(PageBox(3, Box(80f, 86f, 450f, 160f))))
        assertEquals(DisplayMode.IMAGE, o.modeFor(again))
        assertNull(o.modeFor(fig))
        // 다른 쪽의 같은 좌표에는 붙지 않는다
        assertNull(o.modeFor(para.copy(page = 4, sources = listOf(PageBox(4, Box(80f, 100f, 450f, 160f))))))
    }

    @Test
    fun resetAndRoundTrip() {
        val o = DisplayOverrides()
        o.set(fig, DisplayMode.TEXT)
        o.set(para, DisplayMode.IMAGE)
        val back = DisplayOverrides.parse(o.serialize())
        assertEquals(DisplayMode.TEXT, back.modeFor(fig))
        back.set(fig, null)
        assertNull(back.modeFor(fig))
        assertEquals(DisplayMode.IMAGE, back.modeFor(para))
        assertEquals(1, DisplayOverrides.parse(back.serialize() + "\nbroken line").entries.size)
    }
}
