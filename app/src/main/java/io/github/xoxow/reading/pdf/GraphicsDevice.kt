package io.github.xoxow.reading.pdf

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.DefaultColorSpaces
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.Shade
import com.artifex.mupdf.fitz.StrokeState
import com.artifex.mupdf.fitz.Text
import io.github.xoxow.reading.reflow.Box

/**
 * 쪽을 "그리는 척"하면서 선·면·이미지가 놓인 상자만 모은다(그림·표 찾기의 재료).
 * 글자(Text)는 이미 구조 정보로 따로 받으므로 무시한다. 흰색 도형은 보이지 않으니 뺀다.
 */
class GraphicsDevice(private val ox: Float, private val oy: Float) : Device() {
    val boxes = ArrayList<Box>()

    private fun add(r: Rect) {
        if (boxes.size >= MAX_BOXES) return
        if (!r.x0.isFinite() || !r.y0.isFinite() || !r.x1.isFinite() || !r.y1.isFinite()) return
        boxes += Box(r.x0 - ox, r.y0 - oy, r.x1 - ox, r.y1 - oy)
    }

    private fun invisible(cs: ColorSpace?, color: FloatArray?, alpha: Float): Boolean {
        if (alpha <= 0.05f) return true
        if (cs == null || color == null || color.isEmpty()) return false
        return when {
            cs.isSubtractive -> color.all { it < 0.05f }      // CMYK: 잉크 없음 = 흰색
            cs.isGray || cs.isRGB -> color.all { it > 0.95f }
            else -> false
        }
    }

    override fun fillPath(path: Path, evenOdd: Boolean, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!invisible(cs, color, alpha)) add(path.getBounds(null, ctm))
    }

    override fun strokePath(path: Path, stroke: StrokeState?, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!invisible(cs, color, alpha)) add(path.getBounds(stroke, ctm))
    }

    override fun fillImage(img: Image, ctm: Matrix, alpha: Float, cp: Int) {
        if (alpha > 0.05f) add(Rect(0f, 0f, 1f, 1f).transform(ctm))
    }

    override fun fillImageMask(img: Image, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {
        if (!invisible(cs, color, alpha)) add(Rect(0f, 0f, 1f, 1f).transform(ctm))
    }

    override fun fillShade(shd: Shade, ctm: Matrix, alpha: Float, cp: Int) {}
    override fun close() {}
    override fun clipPath(path: Path, evenOdd: Boolean, ctm: Matrix) {}
    override fun clipStrokePath(path: Path, stroke: StrokeState?, ctm: Matrix) {}
    override fun fillText(text: Text, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {}
    override fun strokeText(text: Text, stroke: StrokeState?, ctm: Matrix, cs: ColorSpace?, color: FloatArray?, alpha: Float, cp: Int) {}
    override fun clipText(text: Text, ctm: Matrix) {}
    override fun clipStrokeText(text: Text, stroke: StrokeState?, ctm: Matrix) {}
    override fun ignoreText(text: Text, ctm: Matrix) {}
    override fun clipImageMask(img: Image, ctm: Matrix) {}
    override fun popClip() {}
    override fun beginMask(area: Rect, luminosity: Boolean, cs: ColorSpace?, bc: FloatArray?, cp: Int) {}
    override fun endMask() {}
    override fun beginGroup(area: Rect, cs: ColorSpace?, isolated: Boolean, knockout: Boolean, blendmode: Int, alpha: Float) {}
    override fun endGroup() {}
    override fun beginTile(area: Rect, view: Rect, xstep: Float, ystep: Float, ctm: Matrix, id: Int, docId: Int): Int = 0
    override fun endTile() {}
    override fun renderFlags(set: Int, clear: Int) {}
    override fun setDefaultColorSpaces(dcs: DefaultColorSpaces?) {}
    override fun beginLayer(name: String?) {}
    override fun endLayer() {}
    override fun beginStructure(standard: Int, raw: String?, idx: Int) {}
    override fun endStructure() {}
    override fun beginMetatext(meta: Int, text: String?) {}
    override fun endMetatext() {}

    companion object {
        /** 점 그림 수만 개짜리 쪽에서 메모리를 아끼기 위한 상한. */
        private const val MAX_BOXES = 20000
    }
}
