package io.github.xoxow.reading.reflow

import kotlin.math.max
import kotlin.math.min

/** 페이지 좌표계(포인트, 왼쪽 위가 원점)의 사각형. */
data class Box(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0
    val cy: Float get() = (y0 + y1) / 2f

    fun union(o: Box) = Box(min(x0, o.x0), min(y0, o.y0), max(x1, o.x1), max(y1, o.y1))

    /** 세로 방향으로 겹치는 길이. */
    fun vOverlap(o: Box): Float = min(y1, o.y1) - max(y0, o.y0)
}

/**
 * MuPDF가 준 한 줄(또는 줄 조각).
 * baseline: 글자들이 놓인 기준선의 y. size: 글자 높이(글꼴 크기)의 중앙값.
 * 줄 상자(box)는 수식 글꼴 때문에 부풀 수 있어, 줄 묶기·간격·제목 판단은 baseline과 size로 한다.
 */
data class Line(
    val box: Box,
    val text: String,
    val baseline: Float = box.y1 - box.height * 0.2f,
    val size: Float = box.height,
    /**
     * 글자(코드 포인트)마다 왼쪽 끝 x. 없으면 null.
     * MuPDF는 문장 줄 속 수식 글자 자리를 빈칸으로 비우고 수식 글자를 따로 주므로,
     * 그 글자를 문장 속 제자리에 끼워 넣는 데 쓴다.
     */
    val xs: FloatArray? = null,
)

/**
 * 페이지를 그린 그림에서 "잉크(어두운 픽셀)"가 있는 영역을 알려 준다.
 * 스캔본이든 원래 디지털 PDF든, 글자 줄이 덮지 않는데 잉크가 있으면 그림·수식·표다.
 */
fun interface InkProbe {
    /** region 안에서 잉크가 충분하면 잉크를 감싸는 사각형, 아니면 null. */
    fun inkBounds(region: Box): Box?
}

data class PageInput(
    val index: Int,
    val width: Float,
    val height: Float,
    val lines: List<Line>,
    val ink: InkProbe? = null,
    /** 쪽에 그려진 선·면·이미지의 상자(흰색과 쪽 전체를 덮는 배경은 뺀 것). */
    val graphics: List<Box> = emptyList(),
)

sealed interface Block {
    val page: Int
}

data class Heading(override val page: Int, val text: String) : Block

data class Paragraph(
    override val page: Int,
    /** 문장 속 수식 그림 자리는 INLINE_MARK(U+FFFC)로 표시한다. inlines와 차례대로 짝을 이룬다. */
    val text: String,
    /** 들여쓰기 등으로 새 문단이 시작됨이 확실한가. false면 앞 쪽에서 이어질 수 있다. */
    val startsNew: Boolean,
    /** 쪽 끝에서 문장이 끝나지 않아 다음 쪽으로 이어지는가. */
    val continuesToNext: Boolean,
    val inlines: List<InlineMath> = emptyList(),
    /** 원본에서 이 문단이 차지한 영역(쪽마다 하나). 이미지로 보기와 [원본] 위치 찾기에 쓴다. */
    val sources: List<PageBox> = emptyList(),
) : Block

/** 원본 쪽의 한 영역. */
data class PageBox(val page: Int, val box: Box)

/** 문장 속 자리표시 문자. */
const val INLINE_MARK = '￼'

/**
 * 문장 속에 원본 그대로 그려 넣을 수식(이항계수·분수 등).
 * widthEm·heightEm은 책 본문 글자 높이를 1로 친 크기: 화면 글자 크기에 맞춰 함께 커진다.
 */
data class InlineMath(val page: Int, val box: Box, val widthEm: Float, val heightEm: Float)

/**
 * 원본 페이지에서 잘라 이미지로 보여 줄 영역. bodyWidth는 본문 폭(표시 크기 비율 계산용).
 * text는 영역 안에 있던 글자(그림의 라벨, 수식 줄): "글로 보기"로 바꿨을 때 보여 준다.
 */
data class Figure(override val page: Int, val box: Box, val bodyWidth: Float, val text: String = "") : Block

/** 원본 쪽이 바뀌는 지점 표시. */
data class PageMarker(override val page: Int) : Block

/** 한 쪽의 변환 결과. removed는 버린 줄(머리말·쪽번호), 진단 보기용. */
data class PageResult(val index: Int, val blocks: List<Block>, val removed: List<Line>)
