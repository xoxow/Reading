package io.github.xoxow.reading.fix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class GlyphFixTest {

    /**
     * fontTools로 만든 합성 글꼴(tools/pdffix의 Python과 지문이 같은지 확인용).
     * 0 .notdef, 1 box(윤곽 2개), 2 tri(곡선·짧은/긴 좌표), 3 empty, 4 comp(복합), 5 scaled(복합+스케일·2x2 변환)
     */
    private val synth = Base64.getDecoder().decode(
        "AAEAAAAKAIAAAwAgT1MvMkD2QZwAAAEoAAAAYGNtYXAADABGAAABmAAAACxnbHlmCT1+MwAAAdQAAACWaGVhZDGAZrIAAACsAAAANmhoZWEFAv+xAAAA5AAAACRobXR4AlgAAAAAAYgAAAAObG9jYQCXAHIAAAHEAAAADm1heHAADgAYAAABCAAAACBuYW1lAJlcyAAAAmwAAAA8cG9zdCg7yvAAAAKoAAAASAABAAAAAQAATG39718PPPUAAQPoAAAAAOc5kQkAAAAA5zmRCf7Z/9gFHwPoAAAAAwACAAAAAAAAAAEAAAAAAAAAAAJYAAD9VwUBAAEAAAAAAAAAAAAAAAAAAAABAAEAAAAGAAgAAgANAAMAAgAAAAAAAAAAAAAAAAACAAEAAwJYAZAABQAEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAPz8/PwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAACWAAAAAAAAAAAAAAAAAAAAAAAAgAAAAMAAAAUAAMAAQAAABQABAAYAAAAAgACAAAAAP//AAD//wABAAAAAAAKAB4ALgAuADoASwAAAAEAAAAAAAoACgACAAAxNTMKCgAAAgAAAAAB9AK8AAMABwAAMREhESUhESEB9P5wASz+1AK8/URkAfQAAAEACv/sAmMDhAAEAAAXAAEzFwoBIgEsCgEUA5j8dwH//wAe/9gFHwOJACYAAR7YAAcAAgK8AAX///7Z//YBdwPoAC8AAv7UAAAgAACGAAEAADAAEADwAFAAAAAAAAAEADYAAQAAAAAAAQABAAAAAQAAAAAAAgABAAEAAwABBAkAAQACAAIAAwABBAkAAgACAARUUgBUAFIAAgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGAAABAgEDAQQBBQEGA2JveAN0cmkFZW1wdHkEY29tcAZzY2FsZWQ="
    )

    /** tools/pdffix/pdffix.py glyph_hash가 같은 글꼴에서 낸 값. */
    private val pythonHashes = mapOf(
        1 to "aed587d6cec5de84",
        2 to "b0a8ef98d5a61ca8",
        4 to "e49a025de4b76f91",
        5 to "4aa7d9dd994cb0c2",
    )

    @Test
    fun hashMatchesPythonTool() {
        val tt = TrueTypeGlyphs(synth)
        assertEquals(6, tt.glyphCount)
        for ((gid, h) in pythonHashes) assertEquals("gid $gid", h, tt.hash(gid))
        assertFalse(tt.hasOutline(3))
        assertNull("gid 0(.notdef)은 보지 않는다", tt.hash(0))
        assertNull(tt.hash(3))
    }

    @Test
    fun toUnicodeRoundTrip() {
        val text = """
            2 beginbfchar
            <06fd><d835 dc0e>
            <0010><0041>
            endbfchar
            2 beginbfrange
            <0020><0022><0061>
            <0030><0031>[<03B1><2212>]
            endbfrange
        """.trimIndent()
        val m = ToUnicode.parse(text)
        assertEquals("𝐎", m[0x6fd])
        assertEquals("A", m[0x10])
        assertEquals("c", m[0x22])
        assertEquals("−", m[0x31])
        assertEquals(m, ToUnicode.parse(ToUnicode.write(m, twoByte = true)))
    }

    private val tables = GlyphTables.parse(
        listOf(
            """{"font":"T","kind":"glyph","glyphs":[{"gid":4,"hash":"e49a025de4b76f91","char":"("},{"gid":1,"hash":"aed587d6cec5de84","char":""}]}""",
            """{"font":"F","kind":"glyphname","rules":{"parenleft":"(","parenlefttp":"⎛","summation":"∑"}}""",
        )
    )

    @Test
    fun type0FillsOnlyMissingGlyphsFoundInTable() {
        // gid 2는 이미 표에 있다. gid 4(복합)는 보정표로 채우고, 1·5는 모른다(1은 char가 비어 있음). 0(.notdef)은 보지 않는다
        val facts = FontFacts("T", "Type0", true, synth, null, "1 beginbfchar\n<0002><0078>\nendbfchar")
        val plan = GlyphFix.plan(facts, tables)
        assertEquals(1, plan.added)
        assertEquals(2, plan.unknown)
        val m = ToUnicode.parse(plan.cmap!!)
        assertEquals("(", m[4])
        assertEquals("x", m[2])
    }

    @Test
    fun type0WithoutIdentityEncodingIsLeftAlone() {
        val plan = GlyphFix.plan(FontFacts("T", "Type0", false, synth, null, null), tables)
        assertNull(plan.cmap)
    }

    @Test
    fun type1UsesGlyphNameRulesLongestPrefixFirst() {
        val program = "%!PS-AdobeFont-1.0\n/Encoding 256 array\ndup 40 /parenleftBigg put\ndup 48 /parenlefttp put\ndup 88 /summationdisplay put\ndup 90 /weird put\nreadonly def\ncurrentfile eexec\n\u0001\u0002"
        val facts = FontFacts("F", "Type1", false, null, program.toByteArray(Charsets.ISO_8859_1), null)
        val plan = GlyphFix.plan(facts, tables)
        val m = ToUnicode.parse(plan.cmap!!)
        assertEquals(mapOf(40 to "(", 48 to "⎛", 88 to "∑"), m)
        assertEquals(1, plan.unknown)
        // 이미 ToUnicode가 있는 Type1은 건드리지 않는다
        assertNull(GlyphFix.plan(FontFacts("F", "Type1", false, null, program.toByteArray(), "x"), tables).cmap)
    }

    @Test
    fun stripsSubsetPrefix() {
        assertEquals("Cambria", GlyphFix.stripSubset("/AAAAAO+Cambria"))
        assertEquals("ArialMT", GlyphFix.stripSubset("ArialMT"))
    }

    @Test
    fun bundledTablesParseAndHaveNoConflicts() {
        val dir = listOf(File("src/main/assets/glyph-tables"), File("app/src/main/assets/glyph-tables")).first { it.isDirectory }
        val texts = dir.listFiles()!!.filter { it.name.endsWith(".json") }.map { it.readText() }
        assertTrue(texts.size >= 3)
        val t = GlyphTables.parse(texts)
        assertEquals("∑", t.charForName("Fourier-Math-Extension", "summationdisplay"))
        assertEquals("⎛", t.charForName("Fourier-Math-Extension", "parenlefttp"))
    }
}
