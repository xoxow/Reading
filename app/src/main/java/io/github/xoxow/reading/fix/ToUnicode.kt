package io.github.xoxow.reading.fix

/** PDF의 ToUnicode CMap: 글자 코드(글리프 번호) → 유니코드 문자열. */
object ToUnicode {
    private val BFCHAR = Regex("""beginbfchar(.*?)endbfchar""", RegexOption.DOT_MATCHES_ALL)
    private val BFRANGE = Regex("""beginbfrange(.*?)endbfrange""", RegexOption.DOT_MATCHES_ALL)
    private val PAIR = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f ]+)>""")
    private val RANGE = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*(\[[^\]]*]|<[0-9A-Fa-f ]+>)""")
    private val HEX = Regex("""<([0-9A-Fa-f ]+)>""")

    private fun utf16(hex: String): String {
        val h = hex.replace(" ", "")
        val b = ByteArray(h.length / 2) { h.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        return String(b, Charsets.UTF_16BE)
    }

    fun parse(text: String): Map<Int, String> {
        val m = HashMap<Int, String>()
        for (blk in BFCHAR.findAll(text)) {
            for (p in PAIR.findAll(blk.groupValues[1])) m[p.groupValues[1].toInt(16)] = utf16(p.groupValues[2])
        }
        for (blk in BFRANGE.findAll(text)) {
            for (r in RANGE.findAll(blk.groupValues[1])) {
                val lo = r.groupValues[1].toInt(16)
                val hi = r.groupValues[2].toInt(16)
                val rest = r.groupValues[3]
                if (rest.startsWith("[")) {
                    HEX.findAll(rest).forEachIndexed { i, h -> m[lo + i] = utf16(h.groupValues[1]) }
                } else {
                    val base = utf16(rest.substring(1, rest.length - 1))
                    if (base.isEmpty()) continue
                    for (i in 0..hi - lo) m[lo + i] = base.dropLast(1) + (base.last() + i)
                }
            }
        }
        return m
    }

    fun write(m: Map<Int, String>, twoByte: Boolean): String {
        val w = if (twoByte) 4 else 2
        val sb = StringBuilder()
        sb.append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
        sb.append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n")
        sb.append("/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
        sb.append("1 begincodespacerange\n<${"0".repeat(w)}><${"F".repeat(w)}>\nendcodespacerange\n")
        m.entries.sortedBy { it.key }.chunked(100).forEach { chunk ->
            sb.append("${chunk.size} beginbfchar\n")
            for ((code, s) in chunk) {
                val hex = s.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(it) }
                sb.append("<${"%0${w}X".format(code)}><$hex>\n")
            }
            sb.append("endbfchar\n")
        }
        sb.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        return sb.toString()
    }
}
