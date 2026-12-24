package me.rrmm.yinduo.ui2

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.max

/** 鱼池中间那行歌词（iOS LineLyrics.karaoke + PondCenterLyric + LyricBackdrop.mist）。单位 dp。 */
object CenterLyric {
    fun fontSize(text: String, font: Typeface, band: RectF) = LyricMetrics.fit(text, font, 54f, band.width() * 0.88f)
    fun centerY(band: RectF, size: Float) = band.centerY() - (14 + size * 0.52f * 1.3f) / 2

    /** 衬底：上下羽化的深色薄雾，压住池底花纹。 */
    fun backdrop(c: Canvas, band: RectF) {
        val pad = band.height() * 0.45f
        val r = RectF(band.left, band.top - pad, band.right, band.bottom + pad)
        val mist = android.graphics.Color.argb(158, 5, 18, 23); val clear = android.graphics.Color.argb(0, 5, 18, 23)
        c.drawRect(r, Paint().apply {
            shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(clear, mist, mist, clear), floatArrayOf(0f, 0.32f, 0.68f, 1f), Shader.TileMode.CLAMP)
        })
    }

    fun draw(c: Canvas, lines: List<StageLine>, t: Double, font: Typeface, band: RectF, showTrans: Boolean, ink: CoverInk?) {
        val i = lines.indexOfFirst { t < it.end }
        if (i < 0 || lines[i].start - 0.25 > t) return
        val l = lines[i]
        val fs = fontSize(l.text, font, band)
        val x = ((t - (l.start - 0.25)) / 0.35).coerceIn(0.0, 1.0)
        val e = (1 - (1 - x) * (1 - x)).toFloat()
        val y = centerY(band, fs) + 16 * (1 - e)
        drawKaraoke(c, l.text, font, fs, band.centerX(), y, sing(lines, i, t), 1f, e, ink)
        var below = y + fs * 0.65f
        val tr = l.translation
        if (showTrans && !tr.isNullOrBlank()) {
            val ts = max(13f, fs * 0.42f)
            trans(c, tr, ts, band.centerX(), below + 6 + ts * 0.6f, band.width() * 0.88f, 0.82f * e)
            below += 6 + ts * 1.2f
        }
        lines.getOrNull(i + 1)?.let { n ->
            val ns = LyricMetrics.fit(n.text, font, fs * 0.52f, band.width() * 0.92f)
            line(c, n.text, font, ns, band.centerX(), below + 14 + fs * 0.52f * 0.65f, 0.42f * e, 0.6f)
        }
    }

    /** 唱到哪（iOS singProgress）：没有逐字时间轴时，按到下一句开唱前 0.3 秒匀速点亮。 */
    private fun sing(lines: List<StageLine>, i: Int, t: Double): Double {
        val l = lines[i]
        if (l.words.isNotEmpty()) return l.progress(t)
        val next = lines.getOrNull(i + 1)?.start ?: (l.end + 2)
        return ((t - l.start) / max(0.6, next - l.start - 0.3)).coerceIn(0.0, 1.0)
    }

    /** 翻译小字：系统字体（毛笔字写外文不好看），太长就缩、最多缩到六成。 */
    fun trans(c: Canvas, text: String, size: Float, cx: Float, cy: Float, maxW: Float, alpha: Float) {
        val face = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val full = LyricMetrics.widths(text, face, size).sum()
        line(c, text, face, if (full > maxW) max(size * 0.6f, size * maxW / full) else size, cx, cy, alpha, 0.7f)
    }

    private fun line(c: Canvas, text: String, font: Typeface, size: Float, cx: Float, cy: Float, alpha: Float, shade: Float) {
        if (alpha <= 0.003f) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font; textSize = size; textAlign = Paint.Align.CENTER
            color = android.graphics.Color.argb((alpha * 255).toInt(), 255, 255, 255)
            setShadowLayer(3f, 0f, 0f, android.graphics.Color.argb((shade * alpha * 255).toInt(), 0, 0, 0))
        }
        val fm = p.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2, p)
    }
}
