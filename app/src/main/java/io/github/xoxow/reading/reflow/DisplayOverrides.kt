package io.github.xoxow.reading.reflow

import java.util.Locale

/** 사용자가 고른 블록 표시 방식. */
enum class DisplayMode { IMAGE, TEXT }

/**
 * 사용자 보정(블록을 "이미지로 보기 / 글로 보기"로 바꾼 것)의 모음.
 *
 * 블록은 다시 변환하면 새로 만들어지고 번호도 바뀐다. 그래서 보정을 블록 번호가 아니라
 * "원본 쪽 번호 + 그 쪽 안의 한 점"으로 저장하고, 표시할 때 그 점을 품은 블록을 찾아 잇는다.
 * 규칙을 고쳐 문단 경계가 조금 달라져도 점이 들어 있는 블록에 보정이 그대로 따라간다.
 */
class DisplayOverrides(entries: List<Entry> = emptyList()) {
    data class Entry(val page: Int, val x: Float, val y: Float, val mode: DisplayMode)

    private val list = entries.toMutableList()
    val entries: List<Entry> get() = list

    /** 블록이 원본에서 차지한 영역들(쪽마다 하나). */
    fun areas(block: Block): List<PageBox> = when (block) {
        is Paragraph -> block.sources
        is Figure -> listOf(PageBox(block.page, block.box))
        else -> emptyList()
    }

    fun modeFor(block: Block): DisplayMode? {
        val areas = areas(block)
        return list.lastOrNull { e -> areas.any { a -> a.page == e.page && inside(e, a.box) } }?.mode
    }

    /** mode가 null이면 자동(변환 규칙대로)으로 되돌린다. */
    fun set(block: Block, mode: DisplayMode?) {
        val areas = areas(block)
        list.removeAll { e -> areas.any { a -> a.page == e.page && inside(e, a.box) } }
        val a = areas.firstOrNull() ?: return
        if (mode != null) list += Entry(a.page, (a.box.x0 + a.box.x1) / 2f, a.box.cy, mode)
    }

    private fun inside(e: Entry, b: Box) = e.x >= b.x0 && e.x <= b.x1 && e.y >= b.y0 && e.y <= b.y1

    /** 한 줄에 하나: "쪽\tx\ty\t방식". */
    fun serialize(): String = list.joinToString("\n") { e ->
        String.format(Locale.US, "%d\t%.1f\t%.1f\t%s", e.page, e.x, e.y, e.mode.name)
    }

    companion object {
        fun parse(text: String): DisplayOverrides = DisplayOverrides(
            text.lineSequence().mapNotNull { line ->
                val f = line.split('\t')
                if (f.size != 4) return@mapNotNull null
                val mode = runCatching { DisplayMode.valueOf(f[3]) }.getOrNull() ?: return@mapNotNull null
                Entry(f[0].toIntOrNull() ?: return@mapNotNull null, f[1].toFloatOrNull() ?: return@mapNotNull null,
                    f[2].toFloatOrNull() ?: return@mapNotNull null, mode)
            }.toList()
        )
    }
}
