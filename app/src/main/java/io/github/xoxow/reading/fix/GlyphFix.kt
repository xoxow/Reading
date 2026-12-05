package io.github.xoxow.reading.fix

import org.json.JSONObject

/**
 * 보정표. app/src/main/assets/glyph-tables 폴더의 json 파일들 (PC 도구 tools/pdffix와 같은 파일).
 *  - kind "glyph": 글리프 모양 지문 → 문자 (Word의 Cambria Math 등)
 *  - kind "glyphname": 글리프 이름 접두어 → 문자 (TeX fourier 글꼴 등)
 */
class GlyphTables(
    private val byHash: Map<String, Map<String, String>>,
    private val nameRules: Map<String, Map<String, String>>,
) {
    fun charFor(font: String, hash: String): String? = byHash[font]?.get(hash)

    /** 긴 접두어부터 맞춰 본다(parenlefttp가 parenleft보다 먼저). */
    fun charForName(font: String, glyphName: String): String? {
        val rules = nameRules[font] ?: return null
        return rules.keys.sortedByDescending { it.length }.firstOrNull { glyphName.startsWith(it) }?.let { rules[it] }
    }

    fun hasNameRules(font: String) = font in nameRules

    companion object {
        fun parse(jsons: List<String>): GlyphTables {
            val byHash = HashMap<String, HashMap<String, String>>()
            val rules = HashMap<String, HashMap<String, String>>()
            for (text in jsons) {
                val t = JSONObject(text)
                val font = t.getString("font")
                when (t.getString("kind")) {
                    "glyph" -> {
                        val gs = t.getJSONArray("glyphs")
                        val m = byHash.getOrPut(font) { HashMap() }
                        for (i in 0 until gs.length()) {
                            val g = gs.getJSONObject(i)
                            val ch = g.getString("char")
                            if (ch.isNotEmpty()) m[g.getString("hash")] = ch
                        }
                    }
                    "glyphname" -> {
                        val r = t.getJSONObject("rules")
                        val m = rules.getOrPut(font) { HashMap() }
                        for (k in r.keys()) m[k] = r.getString(k)
                    }
                }
            }
            return GlyphTables(byHash, rules)
        }
    }
}

/** PDF 글꼴 객체 하나에서 보정에 필요한 것만 뽑은 것. MuPDF와 무관하게 다룰 수 있다. */
class FontFacts(
    /** 부분집합 접두어(ABCDEF+)를 뗀 글꼴 이름. */
    val baseName: String,
    /** "Type0", "Type1", "TrueType" */
    val subtype: String,
    val identityH: Boolean,
    /** Type0의 내장 TrueType(FontFile2). */
    val trueType: ByteArray?,
    /** Type1의 내장 글꼴 프로그램(FontFile). */
    val type1Program: ByteArray?,
    /** 기존 ToUnicode CMap. 없으면 null. */
    val toUnicode: String?,
)

/** 한 글꼴의 보정 결과. cmap이 null이면 고칠 것이 없다. */
class FontPlan(val cmap: String?, val added: Int, val unknown: Int)

object GlyphFix {
    fun stripSubset(name: String): String {
        val n = name.removePrefix("/")
        return if (Regex("^[A-Z]{6}\\+").containsMatchIn(n)) n.substring(7) else n
    }

    private val T1_ENC = Regex("""dup (\d+) /(\S+) put""")

    /** Type1 글꼴 프로그램 앞부분(평문)에 적힌 내장 인코딩: 코드 → 글리프 이름. */
    fun type1Encoding(program: ByteArray): Map<Int, String> {
        val text = String(program, Charsets.ISO_8859_1)
        val clear = text.indexOf("eexec").let { if (it >= 0) text.substring(0, it) else text }
        return T1_ENC.findAll(clear).associate { it.groupValues[1].toInt() to it.groupValues[2] }
    }

    fun plan(f: FontFacts, tables: GlyphTables): FontPlan {
        val existing = f.toUnicode?.let { ToUnicode.parse(it) } ?: emptyMap()
        val add = HashMap<Int, String>()
        var unknown = 0
        if (f.subtype == "Type0" && f.identityH && f.trueType != null) {
            // Identity-H: 글자 코드 = 글리프 번호. 모양은 있는데 표에 없는 글리프를 찾는다
            val tt = runCatching { TrueTypeGlyphs(f.trueType) }.getOrNull() ?: return FontPlan(null, 0, 0)
            if (!tt.hasTable("glyf")) return FontPlan(null, 0, 0)
            for (gid in 1 until tt.glyphCount) {
                if (gid in existing || !tt.hasOutline(gid)) continue
                val ch = runCatching { tt.hash(gid) }.getOrNull()?.let { tables.charFor(f.baseName, it) }
                if (ch != null) add[gid] = ch else unknown++
            }
        } else if (f.subtype == "Type1" && f.type1Program != null && f.toUnicode == null && tables.hasNameRules(f.baseName)) {
            for ((code, name) in type1Encoding(f.type1Program)) {
                val ch = tables.charForName(f.baseName, name)
                if (ch != null) add[code] = ch else unknown++
            }
        }
        if (add.isEmpty()) return FontPlan(null, 0, unknown)
        return FontPlan(ToUnicode.write(existing + add, twoByte = f.subtype == "Type0"), add.size, unknown)
    }
}
