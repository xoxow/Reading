package io.github.xoxow.reading.reflow

import kotlin.math.abs

/**
 * 머리말·꼬리말·쪽번호(여러 쪽에 반복되는 요소) 찾기.
 *
 * 규칙: 쪽의 맨 위 또는 맨 아래 두 줄 안에 있으면서
 *  (1) 숫자(또는 로마 숫자)만 있는 줄이거나
 *  (2) 숫자를 뺀 글자 모양이 여러 쪽에서 반복되는 줄
 * 이면 버린다.
 *
 * 반복 여부는 여러 쪽을 봐야 알 수 있으므로, 변환할 쪽만이 아니라 표본 쪽들의
 * 맨 위·맨 아래 줄을 먼저 훑어 만든다(설계 문서: 가져올 때 빠른 사전 단계).
 */
class RunningElements private constructor(
    /** 반복되는 글자 모양 → 그것이 놓이는 높이(쪽 높이에 대한 비율, 중앙값). */
    private val repeated: Map<String, Float>,
) {

    fun isRunning(page: PageInput, line: Line): Boolean {
        if (!isEdgeLine(page, line)) return false
        if (looksLikePageNumber(line.text)) return true
        val k = key(line.text)
        val y = repeated[k] ?: return false
        return k.length >= MIN_KEY_LETTERS && abs(line.box.cy / page.height - y) < SAME_PLACE
    }

    companion object {
        /** 위·아래 각각 몇 번째 줄까지 후보로 볼지. */
        private const val EDGE_ROWS = 2
        /** 후보는 쪽 높이의 위·아래 이 비율 안에 있어야 한다. */
        private const val EDGE_ZONE = 0.15f
        private const val MAX_LEN = 90
        private const val MIN_KEY_LETTERS = 3

        /** 머리말은 쪽마다 같은 높이에 놓인다(쪽 높이의 이 비율 이내). 본문의 "Solution" 같은 반복 단어와 구분한다. */
        private const val SAME_PLACE = 0.02f

        /** "12", "xii", "- 12 -", "12 of 848", "Page 12", "12 / 848" */
        private val PAGE_NUMBER = Regex(
            """^[\s\-–—\[(]*(page\s*)?(\d{1,4}|[ivxlcdm]{1,7})(\s*(of|/)\s*\d{1,4})?[\s\-–—\])]*$""",
            RegexOption.IGNORE_CASE,
        )

        fun looksLikePageNumber(text: String) = PAGE_NUMBER.matches(text.trim())

        /** 숫자·기호·공백을 빼고 소문자 글자만 남긴 비교용 열쇠. "12 CHAPTER 1. SETS" → "chaptersets" */
        fun key(text: String): String =
            text.lowercase().filter { it.isLetter() }

        fun isEdgeLine(page: PageInput, line: Line): Boolean {
            if (line.text.length > MAX_LEN) return false
            val zone = page.height * EDGE_ZONE
            val nearTop = line.box.cy < zone
            val nearBottom = line.box.cy > page.height - zone
            if (!nearTop && !nearBottom) return false
            // 위(또는 아래)에서 몇 번째 줄인지: 같은 높이의 조각은 한 줄로 친다
            val above = Rows.group(page.lines.filter { it.box.y1 <= line.box.y0 }).size
            val below = Rows.group(page.lines.filter { it.box.y0 >= line.box.y1 }).size
            return (nearTop && above < EDGE_ROWS) || (nearBottom && below < EDGE_ROWS)
        }

        /** 표본 쪽들로 반복 요소 목록을 만든다. */
        fun learn(sample: List<PageInput>): RunningElements {
            // 글자 모양별로 (쪽, 높이) 기록
            val seen = HashMap<String, MutableMap<Int, Float>>()
            for (p in sample) {
                for (l in p.lines) {
                    if (!isEdgeLine(p, l)) continue
                    val k = key(l.text)
                    if (k.length < MIN_KEY_LETTERS) continue
                    seen.getOrPut(k) { HashMap() }[p.index] = l.box.cy / p.height
                }
            }
            // 짝수·홀수 쪽 머리말이 다르면 각각 절반 정도에만 나온다. 최소 3쪽(표본이 작으면 2쪽).
            // 같은 높이(중앙값 근처)에 놓인 쪽만 센다.
            val minPages = if (sample.size < 6) 2 else 3
            val repeated = HashMap<String, Float>()
            for ((k, ys) in seen) {
                val y = median(ys.values.toList())
                if (ys.values.count { abs(it - y) < SAME_PLACE } >= minPages) repeated[k] = y
            }
            return RunningElements(repeated)
        }
    }
}
