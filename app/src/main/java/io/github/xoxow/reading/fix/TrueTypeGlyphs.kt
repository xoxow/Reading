package io.github.xoxow.reading.fix

import java.security.MessageDigest

/**
 * PDF에 내장된 TrueType 글꼴(대개 부분집합)에서 글리프 윤곽선을 읽는다.
 * 쓰는 곳은 두 가지뿐이다: 어떤 글리프에 모양이 있는가(= 문서에서 쓰였는가), 그 모양의 지문.
 */
class TrueTypeGlyphs(private val data: ByteArray) {
    private val tables = HashMap<String, Pair<Int, Int>>()
    val glyphCount: Int
    private val loca: IntArray

    init {
        val numTables = u16(4)
        for (i in 0 until numTables) {
            val e = 12 + 16 * i
            val tag = String(data, e, 4, Charsets.ISO_8859_1)
            tables[tag] = s32(e + 8) to s32(e + 12)
        }
        val head = table("head")
        val longLoca = s16(head + 50) != 0
        glyphCount = u16(table("maxp") + 4)
        val locaAt = table("loca")
        loca = IntArray(glyphCount + 1) { i -> if (longLoca) s32(locaAt + 4 * i) else u16(locaAt + 2 * i) * 2 }
    }

    private fun table(tag: String) = tables[tag]?.first ?: throw IllegalArgumentException("no $tag table")

    fun hasTable(tag: String) = tag in tables

    private val glyf by lazy { table("glyf") }

    /** 이 글리프에 윤곽선이 있는가. 부분집합 글꼴에서는 '문서에서 쓰인 글리프'와 같다. */
    fun hasOutline(gid: Int): Boolean {
        if (gid <= 0 || gid >= glyphCount || loca[gid + 1] <= loca[gid]) return false
        return s16(glyf + loca[gid]) != 0
    }

    private val hashCache = HashMap<Int, String>()

    /**
     * 글리프 모양의 지문. 바이트를 그대로 해시하지 않고 점 좌표를 풀어서 만든 정규 문자열을 해시하므로,
     * 부분집합을 만든 프로그램이 플래그를 다르게 압축하거나 힌팅 명령을 지워도 같은 값이 나온다.
     * tools/pdffix/pdffix.py의 glyph_hash와 같은 규칙이어야 한다.
     */
    fun hash(gid: Int): String? = hashCache[gid] ?: canonical(gid, 0)?.let { sha(it) }?.also { hashCache[gid] = it }

    private fun canonical(gid: Int, depth: Int): String? {
        if (depth > 8 || !hasOutline(gid)) return null
        val at = glyf + loca[gid]
        val contours = s16(at)
        return if (contours > 0) simple(at, contours) else composite(at, depth)
    }

    private fun simple(at: Int, contours: Int): String {
        var p = at + 10
        val ends = IntArray(contours) { u16(p + 2 * it) }
        p += 2 * contours
        p += 2 + u16(p) // 힌팅 명령은 건너뛴다
        val n = ends.last() + 1
        val flags = IntArray(n)
        var i = 0
        while (i < n) {
            val f = data[p++].toInt() and 0xFF
            flags[i++] = f
            if (f and 0x08 != 0) {
                var r = data[p++].toInt() and 0xFF
                while (r-- > 0 && i < n) flags[i++] = f
            }
        }
        val xs = IntArray(n)
        val ys = IntArray(n)
        var v = 0
        for (k in 0 until n) {
            val f = flags[k]
            v += when {
                f and 0x02 != 0 -> (data[p++].toInt() and 0xFF).let { if (f and 0x10 != 0) it else -it }
                f and 0x10 != 0 -> 0
                else -> s16(p).also { p += 2 }
            }
            xs[k] = v
        }
        v = 0
        for (k in 0 until n) {
            val f = flags[k]
            v += when {
                f and 0x04 != 0 -> (data[p++].toInt() and 0xFF).let { if (f and 0x20 != 0) it else -it }
                f and 0x20 != 0 -> 0
                else -> s16(p).also { p += 2 }
            }
            ys[k] = v
        }
        val on = flags.joinToString("") { if (it and 1 != 0) "1" else "0" }
        return "S:${ends.joinToString(",")}:$on:${xs.joinToString(",")}:${ys.joinToString(",")}"
    }

    private fun composite(at: Int, depth: Int): String? {
        var p = at + 10
        val parts = ArrayList<String>()
        while (true) {
            val flags = u16(p)
            val child = u16(p + 2)
            p += 4
            val a1: Int
            val a2: Int
            val xy = flags and 0x02 != 0
            if (flags and 0x01 != 0) {
                a1 = if (xy) s16(p) else u16(p); a2 = if (xy) s16(p + 2) else u16(p + 2); p += 4
            } else {
                a1 = if (xy) data[p].toInt() else data[p].toInt() and 0xFF
                a2 = if (xy) data[p + 1].toInt() else data[p + 1].toInt() and 0xFF
                p += 2
            }
            var t = intArrayOf(16384, 0, 0, 16384)
            when {
                flags and 0x08 != 0 -> { val s = s16(p); t = intArrayOf(s, 0, 0, s); p += 2 }
                flags and 0x40 != 0 -> { t = intArrayOf(s16(p), 0, 0, s16(p + 2)); p += 4 }
                flags and 0x80 != 0 -> { t = intArrayOf(s16(p), s16(p + 2), s16(p + 4), s16(p + 6)); p += 8 }
            }
            val ch = canonical(child, depth + 1)?.let { sha(it) } ?: "-"
            parts += "$ch,${if (xy) 1 else 0},$a1,$a2,${t.joinToString(",")}"
            if (flags and 0x20 == 0) break
        }
        return "C:" + parts.joinToString(";")
    }

    private fun u16(o: Int) = ((data[o].toInt() and 0xFF) shl 8) or (data[o + 1].toInt() and 0xFF)
    private fun s16(o: Int) = u16(o).toShort().toInt()
    private fun s32(o: Int) = (u16(o) shl 16) or u16(o + 2)

    companion object {
        fun sha(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.US_ASCII))
                .joinToString("") { "%02x".format(it) }.substring(0, 16)
    }
}
