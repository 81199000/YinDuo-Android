package me.rrmm.yinduo.ui2

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import me.rrmm.yinduo.pond.PondController

// ------------------------------------------------------------------ 封面取色（iOS CoverInkImage）

class CoverInk(val main: Int, private val columns: IntArray) {
    /** 横向 0…1 处的颜色（落字用） */
    fun color(at: Float) = columns[(at * columns.size).toInt().coerceIn(0, columns.size - 1)]

    companion object {
        private var lastKey: String? = null
        private var cached: CoverInk? = null
        fun of(key: String?, bmp: Bitmap?): CoverInk? {
            if (key != lastKey) { lastKey = key; cached = bmp?.let { make(it) } }
            return cached
        }

        fun make(src: Bitmap): CoverInk {
            val n = 24
            val small = Bitmap.createScaledBitmap(src.copy(Bitmap.Config.ARGB_8888, false), n, n, true)
            val cols = Array(n) { FloatArray(3) }
            val binW = FloatArray(12); val binH = FloatArray(12); val binS = FloatArray(12)
            val hsv = FloatArray(3)
            for (y in 0 until n) for (x in 0 until n) {
                val c = small.getPixel(x, y)
                android.graphics.Color.colorToHSV(c, hsv)
                val h = hsv[0] / 360f; val sat = hsv[1]; val b = hsv[2]
                if (sat > 0.2f && b > 0.2f) {
                    val k = min(11, (h * 12).toInt()); val w = sat * b
                    binW[k] += w; binH[k] += h * w; binS[k] += sat * w
                }
                val o = android.graphics.Color.HSVToColor(floatArrayOf(h * 360f, min(1f, sat * 1.25f) * 0.85f, max(0.82f, min(1f, b * 1.35f))))
                cols[x][0] += android.graphics.Color.red(o) / 255f
                cols[x][1] += android.graphics.Color.green(o) / 255f
                cols[x][2] += android.graphics.Color.blue(o) / 255f
            }
            val best = (0 until 12).maxBy { binW[it] }
            val main = if (binW[best] > n * n * 0.02f)
                android.graphics.Color.HSVToColor(floatArrayOf(binH[best] / binW[best] * 360f, min(0.75f, max(0.35f, binS[best] / binW[best])), 1f))
            else argb(0.96f, 0.96f, 0.96f)
            return CoverInk(main, IntArray(n) { argb(cols[it][0] / n, cols[it][1] / n, cols[it][2] / n) })
        }
    }
}

/** 默认辉光（iOS：没封面色时 (1, 0.86, 0.6)） */
internal val DEFAULT_GLOW = argb(1f, 0.86f, 0.6f)

// ------------------------------------------------------------------ 卡拉OK盖板（iOS LyricContext.make + KaraokeLid + KaraokeText）

class LidContext(val current: Int?, val upcoming: Int?, val progress: Double, val rise: Double)

fun lidContext(lines: List<StageLine>, t: Double): LidContext {
    val stage = lines.indexOfFirst { t < it.end }.takeIf { it >= 0 }
    val cur = stage?.takeIf { lines[it].start - 0.25 <= t }
    val next = if (cur == null) stage else null
    val p = cur?.let { lines[it].progress(t) } ?: 0.0
    var rise = 1.0
    if (stage != null) {
        val from = if (stage > 0) lines[stage - 1].end else lines[stage].start - 0.85
        val x = ((t - from) / 0.55).coerceIn(0.0, 1.0)
        rise = 1 - (1 - x).pow(3)
    }
    return LidContext(cur, next, p, rise)
}

/** 画一句卡拉OK字（dp 坐标，canvas 已经按 density 缩放过）。cx, cy = 这句的中心。 */
fun drawKaraoke(c: Canvas, text: String, font: Typeface, size: Float, cx: Float, cy: Float,
                progress: Double, scale: Float, alpha: Float, ink: CoverInk?) {
    if (alpha <= 0.003f || text.isEmpty()) return
    val color = ink?.main ?: android.graphics.Color.WHITE
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textSize = size }
    val w = p.measureText(text)
    val fm = p.fontMetrics
    val lineH = fm.descent - fm.ascent
    val left = -w / 2; val baseline = -lineH / 2 - fm.ascent
    c.save()
    c.translate(cx, cy); c.scale(scale, scale)
    val bounds = RectF(left - 30, -lineH / 2 - 30, left + w + 30, lineH / 2 + 30)
    c.saveLayerAlpha(bounds, (alpha * 255).roundToInt())
    // 外层：盖板给整块字加的暗影（黑 0.75，r3，y+1）
    val outer = Paint(p).apply { this.color = black(0.75f); maskFilter = BlurMaskFilter(blurR(3f), BlurMaskFilter.Blur.NORMAL) }
    c.drawText(text, left, baseline + 1, outer)
    // 底色：主色 0.62 + 黑 0.7 r4 暗影
    val base = Paint(p).apply { this.color = withAlpha(color, 0.62f); setShadowLayer(blurR(4f), 0f, 0f, black(0.7f)) }
    c.drawText(text, left, baseline, base)
    // 亮色：主色满，遮罩到 progress，再加辉光
    if (progress > 0) {
        val glow = withAlpha(ink?.main ?: DEFAULT_GLOW, 0.7f)
        c.saveLayer(bounds, null)
        val lit = Paint(p).apply { this.color = color; setShadowLayer(blurR(8f), 0f, 0f, glow) }
        c.drawText(text, left, baseline, lit)
        val pr = progress.toFloat()
        val mask = Paint().apply {
            shader = LinearGradient(left, 0f, left + w, 0f, intArrayOf(android.graphics.Color.BLACK, android.graphics.Color.BLACK, 0, 0),
                floatArrayOf(0f, max(0f, pr - 0.02f), min(1f, pr + 0.02f), 1f), Shader.TileMode.CLAMP)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        // 遮罩横向按字宽算，左右外延的辉光跟着两头走
        c.drawRect(RectF(bounds.left, bounds.top, if (pr >= 0.999f) bounds.right else left + w * (pr + 0.02f) + 1, bounds.bottom), mask)
        c.restore()
    }
    c.restore()
    c.restore()
}

// ------------------------------------------------------------------ 落字（iOS LidDropper）

class LidDropper {
    class Item(val ch: String, val size: Float, val x: Float, val y: Float, val scale: Float, val rot: Double, val alpha: Float, val home: Float)
    private class Drop(val key: Int, val ch: String, val size: Float, val hx: Float, val hy: Float, val lx: Float, val ly: Float,
                       val landScale: Float, val rot: Double, val order: Int, val count: Int)

    companion object {
        const val fallDur = 1.0
        fun stagger(n: Int) = min(0.06, 0.45 / max(n, 1))
    }

    private val cache = HashMap<Int, List<Drop>>()
    private var cacheGeo: LidGeometry? = null
    /** 鱼池中间歌词：字从这一行掉（iOS LidDropper.Anchor）。font 变了 size 也会变，一起当缓存钥匙 */
    class Anchor(val x: Float, val y: Float, val size: (String) -> Float)
    var anchor: Anchor? = null
    private var cacheKey: List<Any?> = emptyList()
    private val landed = HashSet<Int>()
    private var lastT = -10.0
    var busy = false; private set

    fun frame(t: Double, lines: List<StageLine>, geo: LidGeometry, pond: RectF, font: Typeface,
              controller: PondController, ink: CoverInk?): List<Item> {
        val key = listOf(anchor?.x, anchor?.y, font)
        if (cacheGeo != geo || cacheKey != key) { cache.clear(); cacheGeo = geo; cacheKey = key }
        if (abs(t - lastT) > 1.0) {
            landed.clear()
            for (l in lines) if (l.end + fallDur + l.text.length * stagger(l.text.length) < t)
                for (i in l.text.indices) landed.add(l.id * 1000 + i)
        }
        lastT = t
        val out = ArrayList<Item>()
        for (l in lines) {
            if (!(t >= l.end && t < l.end + fallDur + l.text.length * stagger(l.text.length) + 0.1)) continue
            val drops = cache.getOrPut(l.id) { layout(l, geo, pond, font) }
            for (d in drops) {
                if (d.key in landed) continue
                val f = (t - l.end - d.order * stagger(d.count)) / fallDur
                if (f <= 0) { out.add(Item(d.ch, d.size, d.hx, d.hy, 1f, 0.0, 1f, d.hx)); continue }
                if (f >= 1) {
                    landed.add(d.key)
                    val col = ink?.color(((d.hx - pond.left) / max(1f, pond.width())).coerceIn(0f, 1f)) ?: android.graphics.Color.WHITE
                    controller.land(d.ch, d.lx - pond.left, d.ly - pond.top, d.size * d.landScale, col, d.rot.toFloat())
                    continue
                }
                val fy = (f * f).toFloat()
                val fx = (f * f * (3 - 2 * f)).toFloat()
                out.add(Item(d.ch, d.size, d.hx + (d.lx - d.hx) * fx, d.hy + (d.ly - d.hy) * fy,
                    1 + (d.landScale - 1) * fx, d.rot * f, (1 - 0.25 * f).toFloat(), d.hx))
            }
        }
        busy = out.isNotEmpty()
        return out
    }

    private fun layout(l: StageLine, geo: LidGeometry, pond: RectF, font: Typeface): List<Drop> {
        val a = anchor
        val size = a?.size?.invoke(l.text) ?: geo.fontSize(l.text, font)
        val floorY = if (a != null) a.y + size else geo.height
        val ws = LyricMetrics.widths(l.text, font, size)
        var x = (a?.x ?: geo.focusX) - ws.sum() / 2
        val visible = l.text.count { it != ' ' }
        var order = 0
        val out = ArrayList<Drop>()
        for (i in l.text.indices) {
            val c = l.text[i].toString()
            if (c != " ") {
                val hx = x + ws[i] / 2; val hy = a?.y ?: geo.focusY
                var lx = hx + (hash01(l.id, i, 1).toFloat() - 0.5f) * 40
                var ly = floorY + 50 + hash01(l.id, i, 2).toFloat() * pond.height() * 0.28f
                lx = min(max(lx, pond.left + 24), pond.right - 24)
                ly = min(max(ly, pond.top + 24), pond.bottom - 120)
                out.add(Drop(l.id * 1000 + i, c, size, hx, hy, lx, ly, min(0.8f, 30f / size), (hash01(l.id, i, 3) - 0.5) * 1.2, order, visible))
                order++
            }
            x += ws[i]
        }
        return out
    }
}

/** 落字画布（iOS LidDropCanvas）：暗影层 blur4 黑 ×0.7，字层 封面色 + 辉光 r8。 */
fun drawDrops(c: Canvas, items: List<LidDropper.Item>, font: Typeface, ink: CoverInk?) {
    if (items.isEmpty()) return
    val glow = withAlpha(ink?.main ?: DEFAULT_GLOW, 0.7f)
    val col = ink?.main ?: android.graphics.Color.WHITE
    for (pass in 0..1) for (it in items) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = font; textSize = it.size; textAlign = Paint.Align.LEFT
            if (pass == 0) { color = black(it.alpha * 0.7f); maskFilter = BlurMaskFilter(blurR(4f), BlurMaskFilter.Blur.NORMAL) }
            else { color = withAlpha(col, it.alpha); setShadowLayer(blurR(8f), 0f, 0f, glow) }
        }
        // SwiftUI context.draw(text, at: .zero) 以字形中心为锚点
        val w = p.measureText(it.ch); val fm = p.fontMetrics
        c.save()
        c.translate(it.x, it.y); c.rotate((it.rot * 180 / PI).toFloat()); c.scale(it.scale, it.scale)
        c.drawText(it.ch, -w / 2, -(fm.ascent + fm.descent) / 2, p)
        c.restore()
    }
}

// ------------------------------------------------------------------ 水底歌名（iOS CoverCaption：立体字）

object CoverCaption {
    private val face = argb(1f, 0.93f, 0.78f)
    private val faceLow = argb(0.96f, 0.82f, 0.56f)
    private val side = argb(0.13f, 0.09f, 0.05f)
    const val titleMax = 40f; const val titleMin = 26f; const val artistSize = 19f

    class Rendered(val bitmap: Bitmap, val key: String, val w: Float, val h: Float)
    private val cache = LinkedHashMap<String, Rendered>()

    fun render(title: String, artist: String, font: Typeface, width: Float, density: Float, center: Boolean = false): Rendered? {
        if (title.isEmpty()) return null
        val key = "$title|$artist|${width.toInt()}|${if (center) "center" else "left"}"
        cache[key]?.let { return it }
        val fit = LyricMetrics.fit(title, font, titleMax, width - 8)
        val titleSize = max(titleMin, fit)
        val twoLines = fit < titleMin
        val inner = width - 8
        val tl = layout(title, font, titleSize, inner - 3f, if (twoLines) 2 else 1, center)
        val al = if (artist.isNotEmpty()) layout(artist, font, artistSize, inner - 2f, 1, center) else null
        val tH = tl.height + 3f
        val aH = al?.let { it.height + 2f } ?: 0f
        val h = 4 + tH + (if (al != null) 4 + aH else 0f) + 4
        val bmp = Bitmap.createBitmap((width * density).roundToInt().coerceAtLeast(1), (h * density).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.scale(density, density)
        c.save(); c.translate(4f, 4f); carved(c, tl, 2f, 1f, true); c.restore()
        if (al != null) {
            c.save(); c.translate(4f, 4 + tH + 4)
            c.saveLayerAlpha(RectF(-4f, -4f, width, aH + 4), (0.92f * 255).roundToInt())
            carved(c, al, 1.2f, 0.8f, false)
            c.restore(); c.restore()
        }
        val r = Rendered(bmp, key, width, h)
        if (cache.size > 16) cache.clear()
        cache[key] = r
        return r
    }

    private fun layout(text: String, font: Typeface, size: Float, width: Float, maxLines: Int, center: Boolean = false): StaticLayout {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textSize = size }
        return StaticLayout.Builder.obtain(text, 0, text.length, tp, max(1, width.toInt()))
            .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).setMaxLines(maxLines)
            .setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
    }

    private fun carved(c: Canvas, l: StaticLayout, depth: Float, stroke: Float, gradient: Boolean) {
        val tp = l.paint
        fun draw(dx: Float, dy: Float, color: Int, shader: Shader? = null) {
            tp.color = color; tp.shader = shader
            c.save(); c.translate(dx, dy); l.draw(c); c.restore()
            tp.shader = null
        }
        for (i in 0 until 8) { val a = i * PI / 4; draw((cos(a) * stroke).toFloat(), (sin(a) * stroke).toFloat(), withAlpha(side, 0.7f)) }
        for (i in 1..4) { val d = depth * i / 4; draw(d, d, withAlpha(side, 0.92f)) }
        val sh = if (gradient) LinearGradient(0f, 0f, 0f, l.height.toFloat(), face, faceLow, Shader.TileMode.CLAMP) else null
        for ((dx, dy) in listOf(0.5f to 0f, 0f to 0.5f, 0f to 0f)) draw(dx, dy, android.graphics.Color.BLACK.takeIf { sh != null } ?: face, sh)
    }
}

/** iOS CoverSink.apply：把封面 + 歌名交给鱼池（在 GL 线程里改） */
fun pushCover(controller: PondController, cover: Bitmap?, coverKey: String, rect: RectF, shown: Boolean,
              caption: CoverCaption.Rendered?, captionRect: RectF, captionShown: Boolean) {
    val radius = max(10f, rect.width() * 14f / 170f)
    controller.post {
        controller.cover.rect = RectF(rect)
        controller.cover.cornerRadius = radius
        controller.cover.wantShown = shown && cover != null
        controller.cover.captionShown = captionShown
        controller.cover.setContent(cover, coverKey, caption?.bitmap, caption?.key ?: "", RectF(captionRect))
    }
}
