package io.github.xoxow.reading.pdf

import android.content.Context
import io.github.xoxow.reading.fix.GlyphTables
import java.io.File
import java.security.MessageDigest

/**
 * 책을 열기 전 준비: 글자층을 고친 사본이 필요하면 만들어 두고, 열 파일의 경로를 돌려준다.
 * 같은 책(이름·크기)과 같은 보정표면 지난번 결과를 다시 쓴다.
 */
object BookImport {
    /** bookId: 책 이름·크기로 정한 고유 번호(보정표가 바뀌어도 그대로). 사용자 보정을 책별로 저장하는 데 쓴다. */
    class Prepared(val path: String, val note: String?, val bookId: String)

    private var tables: Pair<String, GlyphTables>? = null

    /** assets/glyph-tables 폴더의 json 파일들과 그 내용의 지문(보정표가 바뀌면 사본을 다시 만들기 위해). */
    private fun tables(context: Context): Pair<String, GlyphTables> = tables ?: run {
        val dir = "glyph-tables"
        val texts = context.assets.list(dir).orEmpty().sorted().filter { it.endsWith(".json") }
            .map { name -> context.assets.open("$dir/$name").use { it.readBytes().toString(Charsets.UTF_8) } }
        (sha(texts.joinToString("\u0000")) to GlyphTables.parse(texts)).also { tables = it }
    }

    /** MuPdfThread에서만 부른다. 보정이 실패해도 원본을 그대로 연다. */
    fun prepare(context: Context, original: File, displayName: String): Prepared {
        val bookId = sha("$displayName\u0000${original.length()}")
        return runCatching {
            val (version, glyphTables) = tables(context)
            val dir = File(context.filesDir, "fixed").apply { mkdirs() }
            val key = sha("$displayName\u0000${original.length()}\u0000$version")
            val fixed = File(dir, "$key.pdf")
            val none = File(dir, "$key.none")
            when {
                fixed.exists() -> Prepared(fixed.path, "글자층 보정본 사용", bookId)
                none.exists() -> Prepared(original.path, none.readText().ifBlank { null }, bookId)
                else -> {
                    // 지난 책의 사본은 지운다 (한 번에 책 한 권만 다룬다)
                    dir.listFiles()?.forEach { it.delete() }
                    val tmp = File(dir, "$key.tmp")
                    val r = PdfFixer.fix(original.path, tmp.path, glyphTables)
                    val unknown = if (r.unknown > 0) " · 표에 없는 글리프 ${r.unknown}개" else ""
                    if (r.changed && tmp.renameTo(fixed)) {
                        Prepared(fixed.path, "글자층 보정: 글꼴 ${r.fonts}개, 글리프 ${r.glyphs}개$unknown", bookId)
                    } else {
                        tmp.delete()
                        val note = if (unknown.isEmpty()) "" else "글자층 보정 없음$unknown"
                        none.writeText(note)
                        Prepared(original.path, note.ifBlank { null }, bookId)
                    }
                }
            }
        }.getOrElse { Prepared(original.path, "글자층 보정 실패: ${it.message}", bookId) }
    }

    private fun sha(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
}
