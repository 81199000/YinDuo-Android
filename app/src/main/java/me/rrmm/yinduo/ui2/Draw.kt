package me.rrmm.yinduo.ui2

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** iOS pt → 安卓：1pt = 1dp；字号也按 dp 算（不跟系统字体缩放走，iOS 这里是固定字号）。 */
@Composable
fun pt(v: Float): TextUnit = with(LocalDensity.current) { v.dp.toSp() }

internal fun argb(r: Float, g: Float, b: Float, a: Float = 1f): Int =
    android.graphics.Color.argb((a.coerceIn(0f, 1f) * 255).roundToInt(), (r * 255).roundToInt().coerceIn(0, 255),
        (g * 255).roundToInt().coerceIn(0, 255), (b * 255).roundToInt().coerceIn(0, 255))
internal fun white(a: Float) = argb(1f, 1f, 1f, a)
internal fun black(a: Float) = argb(0f, 0f, 0f, a)
internal fun gray(v: Float, a: Float = 1f) = argb(v, v, v, a)
internal fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * ((c ushr 24) and 0xFF)).roundToInt() shl 24)

/** SwiftUI blur/shadow radius ≈ 高斯 σ 的两倍；Android BlurMaskFilter/ShadowLayer 的 radius ≈ σ / 0.57。 */
internal fun blurR(swiftR: Float) = max(0.01f, swiftR * 0.87f)

internal fun rr(r: RectF, rad: Float) = Path().apply { addRoundRect(r, rad, rad, Path.Direction.CW) }
internal fun minus(a: Path, b: Path) = Path().apply { op(a, b, Path.Op.DIFFERENCE) }
internal fun shifted(p: Path, dx: Float, dy: Float) = Path(p).apply { offset(dx, dy) }

internal fun vGrad(top: Float, bottom: Float, vararg s: Pair<Float, Int>) =
    LinearGradient(0f, top, 0f, bottom, s.map { it.second }.toIntArray(), s.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
internal fun hGrad(left: Float, right: Float, vararg s: Pair<Float, Int>) =
    LinearGradient(left, 0f, right, 0f, s.map { it.second }.toIntArray(), s.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)

internal fun fill(color: Int = 0, shader: Shader? = null, blur: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL; this.color = if (shader != null) android.graphics.Color.BLACK else color; this.shader = shader
    if (blur > 0) maskFilter = BlurMaskFilter(blurR(blur), BlurMaskFilter.Blur.NORMAL)
}
internal fun stroke(w: Float, color: Int = 0, shader: Shader? = null, round: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeWidth = w; this.color = if (shader != null) android.graphics.Color.BLACK else color; this.shader = shader
    if (round) { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
}

// ------------------------------------------------------------------ 滚轮（逐行移植 iOS MechanicalRoller.swift）

object RollerHole {
    const val bleed = 9f
    fun rim(rowHeight: Float) = (rowHeight * 0.145f).roundToInt().toFloat()
    fun inset(rowHeight: Float, controlHeight: Float) = max(0f, rim(rowHeight) - (rowHeight - controlHeight) / 2)
    fun hole(control: RectF, inset: Float) = RectF(control).apply { inset(min(inset, control.width() / 4), min(inset, control.height() / 4)) }
    fun path(hole: RectF) = rr(hole, min(hole.height(), hole.width()) / 2)
    fun drum(hole: RectF): RectF {
        val h = (hole.height() * 0.82f).roundToInt().toFloat()
        val w = max(h * 0.8f, (hole.width() - hole.height() * 0.7f).roundToInt().toFloat())
        return RectF(hole.centerX() - w / 2, hole.centerY() - h / 2, hole.centerX() + w / 2, hole.centerY() + h / 2)
    }
    fun dockHole(dock: RectF, rowHeight: Float, pad: Float, rollerWidth: Float): RectF {
        val control = RectF(dock.right - pad - rollerWidth, dock.bottom - rowHeight + pad, dock.right - pad, dock.bottom - pad)
        return hole(control, inset(rowHeight, control.height()))
    }
    fun drumRadius(d: RectF) = min(d.height() * 0.42f, d.width() * 0.25f)
}

private fun sliceC(a: Float) = argb(0.66f, 0.78f, 0.71f, a)
private fun deepC(a: Float) = argb(0.16f, 0.23f, 0.20f, a)
private fun causticC(a: Float) = argb(0.86f, 1f, 0.95f, a)
private fun titanium(v: Float, a: Float = 1f) = argb(v, v * 0.98f, v * 0.94f, a)

/** 滚轮投影：θ 在 ±90° 内才看得见 */
private fun proj(theta: Float): Pair<Float, Float>? = if (abs(theta) < PI / 2) sin(theta) to cos(theta) else null

class RollerLayout(val hole: RectF, val drum: RectF, val radius: Float, val pinD: Float)

/** w,h = 含左右 bleed 的整块（dp） */
fun rollerLayout(w: Float, h: Float, holeInset: Float, depressed: Boolean): RollerLayout? {
    if (w <= 12 + RollerHole.bleed * 2 || h <= 12) return null
    val control = RectF(RollerHole.bleed, 0f, w - RollerHole.bleed, h)
    val hole = RollerHole.hole(control, holeInset)
    val drum = RollerHole.drum(hole).apply { offset(0f, if (depressed) 1f else 0f) }
    return RollerLayout(hole, drum, RollerHole.drumRadius(drum), max(2.6f, min(4f, drum.height() * 0.075f)))
}

fun drawRoller(c: Canvas, w: Float, h: Float, angle: Float, playing: Boolean, depressed: Boolean, holeInset: Float) {
    val l = rollerLayout(w, h, holeInset, depressed) ?: return
    val holePath = RollerHole.path(l.hole)
    buriedPins(c, l, holePath, holeInset)
    c.save()
    c.clipPath(holePath)
    castShadow(c, l, depressed)
    cutFaces(c, holePath, l.hole)
    for (side in floatArrayOf(-1f, 1f)) drawPin(c, side, l)
    c.restore()
    drawGlassRoller(c, l.drum, angle, playing, depressed)
}

private fun castShadow(c: Canvas, l: RollerLayout, depressed: Boolean) {
    val drop = if (depressed) 1.6f else 3f
    val blur = if (depressed) 1.3f else 2.2f
    val body = RectF(l.drum).apply { inset(if (depressed) 2f else 1f, if (depressed) 0.8f else 0f); offset(0f, drop) }
    c.drawPath(rr(body, l.radius), fill(black((if (depressed) 0.82f else 0.7f) * 0.5f), blur = blur))
    val axle = RectF(l.hole.left, l.drum.centerY() - l.pinD / 2 + drop + 1, l.hole.right, l.drum.centerY() + l.pinD / 2 + drop + 1)
    c.drawPath(rr(axle, l.pinD / 2), fill(black(0.5f), blur = blur))
}

private fun cutFaces(c: Canvas, holePath: Path, hole: RectF) {
    val top = minus(holePath, shifted(holePath, 0f, 2.4f))
    val bottom = minus(holePath, shifted(holePath, 0f, -1.8f))
    val left = minus(holePath, shifted(holePath, 1.6f, 0f))
    val right = minus(holePath, shifted(holePath, -1.6f, 0f))
    val side = { vGrad(hole.top, hole.bottom, 0f to sliceC(0.55f), 0.5f to sliceC(0.22f), 1f to deepC(0.45f)) }
    c.drawPath(left, fill(shader = side()))
    c.drawPath(right, fill(shader = side()))
    c.drawPath(top, fill(sliceC(0.62f)))
    c.drawPath(shifted(holePath, 0f, 0.3f), stroke(1.4f, shader = vGrad(hole.top, hole.bottom,
        0f to white(0.9f), 0.22f to white(0.25f), 0.4f to 0)))
    c.drawPath(bottom, fill(deepC(0.78f)))
    c.drawPath(holePath, stroke(1.6f, shader = vGrad(hole.top, hole.bottom, 0.6f to 0, 1f to black(0.55f))))
}

private fun pinShader(top: Float, bottom: Float) = vGrad(top, bottom,
    0f to titanium(0.18f), 0.32f to titanium(0.78f), 0.58f to titanium(0.50f), 1f to titanium(0.15f))

private fun drawPin(c: Canvas, side: Float, l: RollerLayout) {
    val d = l.pinD; val y = l.drum.centerY()
    val wallX = if (side < 0) l.hole.left else l.hole.right
    val reach = 7f
    val tipX = if (side < 0) l.drum.left + reach else l.drum.right - reach
    val pin = RectF(min(wallX, tipX), y - d / 2, max(wallX, tipX), y + d / 2)
    c.drawPath(rr(pin, d / 2), fill(shader = pinShader(pin.top, pin.bottom)))
    c.drawRect(RectF(pin.left, pin.top + d * 0.26f, pin.right, pin.top + d * 0.26f + max(0.5f, d * 0.16f)), fill(white(0.7f)))
    c.drawOval(RectF(wallX - 1.6f, y - d * 1.2f, wallX + 1.6f, y + d * 1.2f), fill(black(0.55f), blur = 1.1f))
}

private fun buriedPins(c: Canvas, l: RollerLayout, holePath: Path, holeInset: Float) {
    val d = l.pinD * 1.12f; val y = l.drum.centerY() + 0.7f
    val depth = min(RollerHole.bleed - 1.5f, holeInset + RollerHole.bleed - 2)
    if (depth <= 1) return
    c.save()
    c.clipOutPath(holePath)
    for (side in floatArrayOf(-1f, 1f)) {
        val wallX = if (side < 0) l.hole.left else l.hole.right
        val seg = RectF(if (side < 0) wallX - depth else wallX - 0.5f, y - d / 2, 0f, y + d / 2).apply { right = left + depth + 0.5f }
        val bounds = RectF(seg).apply { inset(-2f, -2f) }
        c.saveLayer(bounds, null)
        c.drawPath(rr(seg, d / 2), fill(shader = vGrad(seg.top, seg.bottom,
            0f to deepC(0.55f), 0.34f to sliceC(0.75f), 0.6f to titanium(0.52f, 0.6f), 1f to deepC(0.5f))))
        c.drawRect(RectF(seg.left, seg.top + d * 0.28f, seg.right, seg.top + d * 0.28f + 0.5f), fill(white(0.45f)))
        val mask = fill(shader = LinearGradient(wallX, y, wallX - side * depth, y, black(0.85f), black(0.08f), Shader.TileMode.CLAMP))
        mask.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        c.drawRect(RectF(seg).apply { inset(-1f, -1f) }, mask)
        c.restore()
    }
    c.restore()
}

private fun drawGlassRoller(c: Canvas, face: RectF, angle: Float, playing: Boolean, depressed: Boolean) {
    val r = RollerHole.drumRadius(face)
    val outline = rr(face, r)
    c.save()
    c.clipPath(outline)
    c.drawPath(outline, fill(shader = vGrad(face.top, face.bottom, 0f to white(0.30f), 0.22f to white(0.06f), 0.45f to 0,
        0.72f to deepC(0.18f), 1f to deepC(0.62f))))
    for (i in -30..30) {
        val row = proj(i * 0.105f + angle) ?: continue
        val y = face.centerY() + row.first * face.height() / 2
        val variation = (((i + 30) * 37) % 17) / 17f
        c.drawRect(RectF(face.left, y, face.right, y + 0.4f * row.second), fill(white((0.03f + 0.07f * variation) * row.second)))
    }
    c.drawPath(outline, fill(shader = hGrad(face.left, face.right, 0f to deepC(0.42f), 0.12f to 0, 0.88f to 0, 1f to deepC(0.42f))))
    glassGrooves(c, face)
    val markWidth = min(16f, face.width() * 0.31f)
    frost(c, if (playing) Mark.PAUSE else Mark.PLAY, face, markWidth, angle)
    frost(c, Mark.UP, face, markWidth * 0.62f, angle - 0.72f)
    frost(c, Mark.DOWN, face, markWidth * 0.62f, angle + 0.72f)
    val hx = face.width() * 0.08f
    val topLine = RectF(face.left + hx, face.top + face.height() * 0.1f, face.right - hx, face.top + face.height() * 0.1f + 1.3f)
    c.drawPath(rr(topLine, 0.65f), fill(shader = hGrad(face.left + hx, face.right - hx, 0f to 0, 0.2f to white(0.9f), 0.8f to white(0.9f), 1f to 0)))
    val botLine = RectF(face.left + hx * 1.4f, face.bottom - face.height() * 0.17f, face.right - hx * 1.4f, face.bottom - face.height() * 0.17f + 0.9f)
    c.drawPath(rr(botLine, 0.45f), fill(shader = hGrad(face.left + hx, face.right - hx, 0f to 0, 0.3f to causticC(0.6f), 0.7f to causticC(0.6f), 1f to 0)))
    c.drawPath(outline, stroke(1.2f, shader = vGrad(face.top, face.bottom, 0f to white(0.55f), 0.4f to white(0.12f), 1f to black(0.5f))))
    if (depressed) c.drawPath(outline, fill(black(0.08f)))
    c.restore()
}

private fun glassGrooves(c: Canvas, r: RectF) {
    val count = max(4, min(11, (r.width() * 0.08f).toInt()))
    for (side in floatArrayOf(-1f, 1f)) for (i in 0 until count) {
        val position = 0.245f + i.toFloat() / (count - 1) * 0.15f
        val x = r.centerX() + side * r.width() * position
        val edge = x - side * min(r.width() * 0.021f, 2.8f)
        val g = Path().apply { moveTo(edge, r.top); quadTo(x + (x - edge), r.centerY(), edge, r.bottom) }
        c.drawPath(shifted(g, 0.6f, 0f), stroke(0.55f, white(0.42f)))
        c.drawPath(g, stroke(0.6f, deepC(0.42f)))
    }
}

private enum class Mark { PLAY, PAUSE, UP, DOWN }

private fun frost(c: Canvas, mark: Mark, r: RectF, width: Float, theta: Float) {
    val row = proj(theta) ?: return
    val f = row.second
    val shape = markPath(mark, r, width, row)
    val shadow = shifted(shape, 0f, 0.6f * f)
    if (mark == Mark.UP || mark == Mark.DOWN) {
        c.drawPath(shadow, stroke(1.3f, deepC(0.4f * f), round = true))
        c.drawPath(shape, stroke(1.3f, white(0.55f * f), round = true))
    } else {
        c.drawPath(shadow, fill(deepC(0.45f * f)))
        c.drawPath(shape, fill(white(0.5f * f)))
        c.drawPath(shape, stroke(0.5f, white(0.7f * f)))
    }
}

private fun markPath(mark: Mark, r: RectF, width: Float, row: Pair<Float, Float>): Path {
    val x = r.centerX(); val y = r.centerY() + r.height() / 2 * row.first
    val half = width / 2; val tall = half * row.second
    return Path().apply {
        when (mark) {
            Mark.PAUSE -> for (o in floatArrayOf(-0.74f, 0.25f)) {
                val rc = RectF(x + half * o, y - tall, x + half * o + half * 0.49f, y + tall)
                addRoundRect(rc, 0.55f, min(0.55f, tall), Path.Direction.CW)
            }
            Mark.PLAY -> { moveTo(x - half * 0.64f, y - tall); lineTo(x + half * 0.86f, y); lineTo(x - half * 0.64f, y + tall); close() }
            Mark.UP, Mark.DOWN -> {
                val tip = (if (mark == Mark.UP) -1f else 1f) * tall * 0.57f
                moveTo(x - half, y - tip); lineTo(x, y + tip); lineTo(x + half, y - tip)
            }
        }
    }
}

// ------------------------------------------------------------------ 黑胶（iOS DockVinyl.swift VinylDisc / Tonearm）

/** 盘面（不含封面），size = 边长 dp，spin = 转角（度） */
fun drawVinylDisc(c: Canvas, s: Float) {
    val cx = s / 2; val cy = s / 2; val R = s / 2
    c.drawCircle(cx, cy, R, fill(shader = RadialGradient(cx, cy, R,
        intArrayOf(gray(0.16f), gray(0.16f), gray(0.05f), gray(0.11f), gray(0.03f)),
        floatArrayOf(0f, 0.4f, 0.6f, 0.8f, 1f), Shader.TileMode.CLAMP)))
    for (i in 0 until 5) c.drawCircle(cx, cy, R - s * (0.05f + i * 0.04f), stroke(0.5f, white(0.07f)))
    c.drawCircle(cx, cy, R, fill(shader = android.graphics.SweepGradient(cx, cy,
        intArrayOf(0, white(0.13f), 0, 0, white(0.09f), 0), floatArrayOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f))))
}

fun drawVinylTop(c: Canvas, s: Float) {
    c.drawCircle(s / 2, s / 2, s * 0.03f, fill(black(0.85f)))
    c.drawCircle(s / 2, s / 2, s / 2, stroke(0.8f, white(0.18f)))
}

fun drawTonearm(c: Canvas, s: Float) {
    val px = s * 0.9f; val py = s * 0.06f; val len = s * 0.6f
    val arm = Path().apply { moveTo(px, py); lineTo(px, py + len * 0.78f); lineTo(px - len * 0.09f, py + len) }
    val shadow = stroke(2.2f, black(0.5f), round = true).apply { maskFilter = BlurMaskFilter(blurR(1.5f), BlurMaskFilter.Blur.NORMAL) }
    c.drawPath(shifted(arm, 0f, 1f), shadow)
    c.drawPath(arm, stroke(2.2f, shader = vGrad(py, py + len, 0f to gray(0.95f), 1f to gray(0.6f)), round = true))
    c.save()
    c.translate(px - len * 0.1f, py + len)
    c.rotate(28f)
    val hw = s * 0.07f; val hh = s * 0.13f
    c.drawRoundRect(RectF(-hw / 2, -hh / 2, hw / 2, hh / 2), 1.5f, 1.5f, fill(gray(0.85f)))
    c.restore()
    val pr = s * 0.075f
    c.drawCircle(px, py + 1f, pr, fill(black(0.5f), blur = 1.5f))
    c.drawCircle(px, py, pr, fill(shader = RadialGradient(px - pr, py - pr, max(0.1f, s * 0.1f), gray(0.95f), gray(0.45f), Shader.TileMode.CLAMP)))
}

internal fun degToRad(d: Float) = d * PI.toFloat() / 180f
