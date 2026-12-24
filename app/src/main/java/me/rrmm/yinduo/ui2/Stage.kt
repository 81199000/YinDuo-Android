package me.rrmm.yinduo.ui2

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import me.rrmm.yinduo.lyric.LyricLine
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** iOS LyricLine 语义：end = 这一句「唱完、开始落水」的时刻（秒）。 */
class StageLine(val id: Int, val start: Double, val end: Double, val text: String,
                val words: List<Triple<Double, Double, String>>, val translation: String?) {
    /** 唱到哪 0…1（照 iOS LyricLine.progress） */
    fun progress(t: Double): Double {
        if (words.isEmpty()) return ((t - start) / max(0.6, (end - start) * 0.92)).coerceIn(0.0, 1.0)
        var sung = 0.0; var total = 0.0
        for ((ws, wd, wt) in words) {
            val n = wt.length.toDouble()
            total += n
            if (t >= ws + wd) sung += n else if (t > ws) sung += n * (t - ws) / max(wd, 0.01)
        }
        return if (total > 0) min(1.0, sung / total) else 0.0
    }

    companion object {
        /** 把解析器给的行换成 iOS 的时间轴规则（YRC：唱完 +0.12s；LRC：下一句开唱前 1.2s 让位）。 */
        fun from(lines: List<LyricLine>, durationSec: Double): List<StageLine> {
            val src = lines.filter { it.text.isNotBlank() }.sortedBy { it.startMs }
            return src.mapIndexed { i, l ->
                val s = l.startMs / 1000.0
                val next = src.getOrNull(i + 1)?.startMs?.div(1000.0)
                val end = if (l.words.isNotEmpty()) {
                    val sungOut = max(l.endMs / 1000.0, l.words.last().let { (it.startMs + it.durMs) / 1000.0 })
                    var e = sungOut + 0.12
                    if (next != null) e = min(e, max(s + 0.3, next))
                    e
                } else {
                    var e = next ?: min(durationSec.takeIf { it > 0 } ?: (s + 6), s + 6)
                    if (next != null) e = min(e, max(s + 0.8, next - 1.2))
                    e
                }
                StageLine(i, s, end, l.text.trim(),
                    l.words.map { Triple(it.startMs / 1000.0, it.durMs / 1000.0, it.text) }, l.translation)
            }
        }
    }
}

/** 量字宽（照 iOS LyricMetrics），按 文本+字号 缓存。 */
object LyricMetrics {
    private val cache = HashMap<String, FloatArray>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun widths(text: String, font: Typeface, size: Float): FloatArray {
        val key = "${System.identityHashCode(font)}|$size|$text"
        cache[key]?.let { return it }
        paint.typeface = font; paint.textSize = size
        val w = FloatArray(text.length) { paint.measureText(text, it, it + 1) }
        if (cache.size > 4000) cache.clear()
        cache[key] = w
        return w
    }

    fun fit(text: String, font: Typeface, maxSize: Float, width: Float): Float {
        val w = widths(text, font, maxSize).sum()
        return if (w <= width) maxSize else max(14f, floor(maxSize * width / max(w, 1f)))
    }
}

/** 盖板几何（照 iOS LidGeometry，竖屏直板机那一支；单位 dp）。 */
data class LidGeometry(val w: Float, val h: Float, val open: Boolean, val drag: Float,
                       val topInset: Float, val screenRadius: Float, val fold: ListenGeo? = null) {
    val cornerR get() = screenRadius
    val lyricY get() = if (topInset > ISLAND_TOP) topInset + 18 else screenRadius
    val peekH get() = if (topInset > ISLAND_TOP) lyricY + 30 else lyricY * 2
    val detailTop get() = lyricY + 30
    val detailH get() = min(170f, w * 0.34f)
    val openH get() = detailTop + detailH + 18
    val restH get() = if (open) openH else peekH
    /** fold：上下半折叠，盖板一直到折痕，字从专辑让开的空档掉过折痕 */
    val height get() = fold?.h ?: min(h * 0.62f, max(peekH - 20, restH + drag))
    val openness get() = ((height - peekH) / (openH - peekH)).coerceIn(0f, 1f)
    val peekLo get() = cornerR * 0.7f
    val peekHi get() = max(peekLo + 80, w - cornerR * 0.7f)
    val lyricWidth get() = peekHi - peekLo
    val focusX get() = fold?.focusX ?: ((peekLo + peekHi) / 2)
    val focusY get() = fold?.focusY ?: lyricY
    fun fontSize(text: String, font: Typeface) = fold?.fontSize(text, font) ?: LyricMetrics.fit(text, font, MAX_FONT, lyricWidth)

    companion object {
        const val ISLAND_TOP = 40f
        const val MAX_FONT = 30f
        const val DETAIL_PAD_X = 24f
    }
}

/** 水底封面落点（照 iOS CoverResidentLayout 竖屏）。 */
object CoverResidentLayout {
    const val padX = 24f; const val enlarge = 1.6f; const val maxSide = 270f; const val minSide = 96f
    const val gap = 18f; const val captionGap = 12f
    fun captionWidth(screenW: Float) = max(80f, screenW - padX * 2)

    class Result(val cover: RectF, val caption: RectF, val shown: Boolean, val captionShown: Boolean)

    fun make(hasSong: Boolean, enabled: Boolean, lidOpen: Boolean, screenW: Float, detailSide: Float,
             peekBottom: Float, openBottom: Float, dockTop: Float, captionH: Float, center: Boolean = false): Result {
        val top = (if (lidOpen) openBottom else peekBottom) + gap
        val capBlock = if (!lidOpen && captionH > 0) captionGap + captionH else 0f
        val room = dockTop - gap - top - capBlock
        var side = min(min(maxSide, detailSide * enlarge), screenW - padX * 2)
        side = max(minSide, min(side, room))
        val x = if (center) (screenW - side) / 2 else padX
        val cover = RectF(x, top, x + side, top + side)
        val cw = captionWidth(screenW)
        val caption = RectF(padX, cover.bottom + captionGap, padX + cw, cover.bottom + captionGap + captionH)
        val shown = enabled && hasSong
        return Result(cover, caption, shown, shown && !lidOpen && captionH > 0)
    }

    /** 上下半折叠：当前歌的封面沉在下半屏水池（iOS foldPond）。返回鱼池自己的坐标；dockTop 也是。 */
    fun foldPond(hasSong: Boolean, enabled: Boolean, pondW: Float, pondH: Float, dockTop: Float, captionH: Float): Result {
        val room = min(dockTop, pondH) - gap * 2 - if (captionH > 0) captionGap + captionH else 0f
        val side = max(minSide, min(min(maxSide, pondW - padX * 2), room))
        val cover = RectF(padX, gap, padX + side, gap + side); val top = cover.bottom + captionGap
        val shown = enabled && hasSong
        return Result(cover, RectF(padX, top, padX + max(80f, pondW - padX * 2), top + captionH), shown, shown && captionH > 0)
    }
}

/** 胶囊几何（照 iOS MusicDock：直板机竖屏）。 */
object DockGeo {
    const val collapsedH = 82f
    const val pad = 8f
    const val liftUp = 18f
    fun inset(screenRadius: Float) = max(6f, screenRadius - collapsedH / 2)
    fun cornerR(screenRadius: Float) = screenRadius - inset(screenRadius)
    fun rollerWidth(dockWidth: Float, controlHeight: Float, coverWidth: Float): Float {
        val budget = dockWidth - coverWidth - 40 - 112
        return max(controlHeight, min(min(controlHeight * 2.7f, dockWidth * 0.36f), budget))
    }
    fun dockTop(h: Float, screenRadius: Float) = h - max(6f, screenRadius - 41) - 82 - liftUp
}

object TrackLayout {
    const val lineRow = 22f; const val spacing = 2f; const val scrubberHeight = 16f
    const val track = 5f; const val knob = 11f
    const val trackDragging = 12f; const val knobDragging = 16f
    const val stackHeight = lineRow * 2 + spacing * 2 + scrubberHeight
}

/** 稳定伪随机 0…1（照 iOS hash01，用 64 位溢出乘法） */
fun hash01(a: Int, b: Int, c: Int): Double {
    var x = ((a.toLong() * 73856093L) xor (b.toLong() * 19349663L) xor (c.toLong() * 83492791L)) + -0x61c8864680b583ebL
    x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
    x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
    x = x xor (x ushr 31)
    return java.lang.Long.remainderUnsigned(x, 10_000L) / 10_000.0
}
