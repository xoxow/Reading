package io.github.xoxow.reading.pdf

import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import io.github.xoxow.reading.fix.FontFacts
import io.github.xoxow.reading.fix.GlyphFix
import io.github.xoxow.reading.fix.GlyphTables

/**
 * 책을 처음 열 때 PDF의 글자층(ToUnicode)을 고친 사본을 만든다.
 * 쪽 모양은 그대로 두고, 글꼴마다 "글리프 → 문자" 표에 빠진 항목만 채운다.
 * 판단은 모두 fix/GlyphFix(순수 Kotlin)가 하고, 여기서는 MuPDF로 꺼내고 써 넣기만 한다.
 */
object PdfFixer {
    class Report(val fonts: Int, val glyphs: Int, val unknown: Int) {
        val changed get() = fonts > 0
    }

    /** src를 검사해 고칠 것이 있으면 dst에 저장한다. MuPdfThread에서만 부른다. */
    fun fix(src: String, dst: String, tables: GlyphTables): Report {
        val doc = Document.openDocument(src)
        try {
            val pdf: PDFDocument = doc.asPDF() ?: return Report(0, 0, 0)
            var fonts = 0
            var glyphs = 0
            var unknown = 0
            for (num in 1 until pdf.countObjects()) {
                val font = runCatching { pdf.newIndirect(num, 0).resolve() }.getOrNull() ?: continue
                val facts = runCatching { facts(font) }.getOrNull() ?: continue
                val plan = GlyphFix.plan(facts, tables)
                unknown += plan.unknown
                val cmap = plan.cmap ?: continue
                val tu = font.get("ToUnicode")
                if (tu.isStream) {
                    tu.writeStream(cmap)
                } else {
                    font.put("ToUnicode", pdf.addStream(cmap))
                }
                fonts++
                glyphs += plan.added
            }
            if (fonts > 0) pdf.save(dst, "garbage,compress,objstms")
            return Report(fonts, glyphs, unknown)
        } finally {
            doc.destroy()
        }
    }

    private fun name(o: PDFObject?): String? = if (o != null && o.isName) o.asName() else null

    private fun stream(o: PDFObject?): ByteArray? = if (o != null && o.isStream) o.readStream() else null

    private fun facts(font: PDFObject): FontFacts? {
        if (!font.isDictionary || name(font.get("Type")) != "Font") return null
        val subtype = name(font.get("Subtype")) ?: return null
        val base = name(font.get("BaseFont")) ?: return null
        val tu = stream(font.get("ToUnicode"))?.toString(Charsets.ISO_8859_1)
        return when (subtype) {
            "Type0" -> {
                val desc = font.get("DescendantFonts").get(0)
                FontFacts(
                    baseName = GlyphFix.stripSubset(base),
                    subtype = subtype,
                    identityH = name(font.get("Encoding")) == "Identity-H",
                    trueType = stream(desc.get("FontDescriptor").get("FontFile2")),
                    type1Program = null,
                    toUnicode = tu,
                )
            }
            "Type1" -> FontFacts(
                baseName = GlyphFix.stripSubset(base),
                subtype = subtype,
                identityH = false,
                trueType = null,
                type1Program = stream(font.get("FontDescriptor").get("FontFile")),
                toUnicode = tu,
            )
            else -> null
        }
    }
}
