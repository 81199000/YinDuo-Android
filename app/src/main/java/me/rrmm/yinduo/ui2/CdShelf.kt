package me.rrmm.yinduo.ui2

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * CD 架的立体排布（iOS CDShelfGeometry，直板机听歌模式）。stack：0 = 展开看得见封面，1 = 拖动中全部竖起来、书脊朝前挤成一排。
 * 纯计算，单位 dp，CdShelfTest 直接测。iOS 直板机听歌模式点中间那张是暂停 / 播放，不翻面，所以没有翻面那套。
 */
class CdShelf(val side: Float, val stack: Float, private val gap: Float = 0.82f) {
    val thickness = max(4f, side * DEPTH)
    /** 收拢态手指走多远 = 挪一张。 */
    val stackPitch = max(16f, side * STACK_STEP)

    fun x(d: Float): Float {
        val near = d.coerceIn(-1f, 1f)
        val open = (near * FIRST_GAP * gap + (d - near) * STEP) * side   // 直板机听歌模式 gap 0.82：两侧专辑往中间靠
        val packed = (d * STACK_STEP + near * 0.24f) * side                // 中间留一道缝，书脊在缝里换边
        return open + (packed - open) * stack
    }
    /** 横向位置一部分放进透视里（收拢时整排共用一个镜头），剩下的由界面偏移。 */
    fun cameraX(d: Float) = x(d) * stack
    fun offsetX(d: Float) = x(d) * (1 - stack)
    fun reach(width: Float, open: Int) = if (stack <= 0.01f) open + 1 else max(open + 1, ceil(width / 2 / stackPitch).toInt() + 1)

    fun angle(d: Float): Float {
        val near = d.coerceIn(-1f, 1f); val t = min(1f, abs(near) / 0.62f); val ease = t * t * (3 - 2 * t); val centered = 1 - abs(near)
        val open = -(if (near < 0) -ease else ease) * SIDE_ANGLE - 15f * centered * centered
        if (stack <= 0f) return open
        val packed = -(if (d < 0) -1f else 1f) * (90 - (90 - STACK_ANGLE) * min(1f, abs(d) / 0.5f))
        return open + (packed - open) * stack
    }

    /** 封面正好侧对时只剩一条线，不画。 */
    fun coverShown(d: Float) = stack <= 0.5f || abs(abs(angle(d)) - 90) >= 1 || abs(cameraX(d)) >= thickness
    /** 书脊朝向屏幕的程度，控制明暗。 */
    fun spineFacing(d: Float) = abs(sin(angle(d) * PI / 180)).toFloat()

    private fun pose(d: Float, edgeSafe: Boolean): FloatArray {
        val s = 1 - 0.06f * stack; val pivot = thickness / 2 * stack
        val a = angle(d).let { if (edgeSafe && stack < 0.5f) avoidEdgeOn(it) else it }
        val persp = move(0f, 0f, 0f).also { it[11] = -PERSPECTIVE / side }
        return move(0f, 0f, 0f).also { it[0] = s; it[5] = s } * move(0f, 0f, pivot) * turn(a) * move(0f, 0f, -pivot) * move(cameraX(d), 0f, 0f) * persp
    }
    /** 封面那一面（side × side，左上角起）投到屏幕上的 3×3 矩阵。 */
    fun cover(d: Float) = flat(move(-side / 2, -side / 2, 0f) * pose(d, true) * move(side / 2, side / 2, 0f))
    /** 书脊那一面（厚度 × side，和封面同一个左上角）：竖在靠外那条边上，往后伸一个厚度。 */
    fun spine(d: Float): FloatArray {
        val outer = if (angle(d) > 0) -1f else 1f
        return flat(move(-thickness / 2, -side / 2, 0f) * turn(outer * 90) * move(outer * side / 2, 0f, -thickness / 2) * pose(d, false) * move(side / 2, side / 2, 0f))
    }

    companion object {
        const val FIRST_GAP = 0.84f; const val STEP = 0.25f; const val SIDE_ANGLE = 60f; const val PERSPECTIVE = 0.22f
        const val DEPTH = 0.065f; const val STACK_STEP = 0.23f; const val STACK_ANGLE = 64f
        /** 手指先划这么远把整排竖起来，竖好了才开始挪。 */
        const val RAMP = 56f

        /** 拖动中的收拢进度：从按下时的 base 接着收，不跳。 */
        fun stackAt(dx: Float, base: Float): Float { val p = min(1f, abs(dx) / RAMP); val e = p * p * (3 - 2 * p); return max(base * (1 - e), base + (1 - base) * e) }
        /** 拖动位移 → 挪了几张；越过队头队尾带阻尼。from = 按下时正对第几张。 */
        fun shift(dx: Float, base: Float, pitch: Float, from: Float, count: Int): Float {
            val dead = RAMP * (1 - base); val eff = if (dx < 0) min(0f, dx + dead) else max(0f, dx - dead)
            val s = -eff / pitch; val lo = -from; val hi = count - 1 - from
            return if (s > hi) hi + (s - hi) * 0.2f else if (s < lo) lo + (s - lo) * 0.2f else s
        }

        /** 正好 ±90° 时投影退化，推到 88° / 92°。 */
        private fun avoidEdgeOn(a: Float): Float { val off = abs(a) - 90; return if (abs(off) >= 2) a else a + (if (off >= 0) 2 - off else -2 - off) * (if (a < 0) -1 else 1) }
        // 行向量 4×4（同 CATransform3D）：先乘的先作用
        private fun move(x: Float, y: Float, z: Float) = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f; it[12] = x; it[13] = y; it[14] = z }
        private fun turn(deg: Float): FloatArray { val r = deg * PI / 180; val c = cos(r).toFloat(); val s = sin(r).toFloat(); return move(0f, 0f, 0f).also { it[0] = c; it[2] = -s; it[8] = s; it[10] = c } }
        private operator fun FloatArray.times(b: FloatArray) = FloatArray(16) { i -> var v = 0f; for (k in 0..3) v += this[i / 4 * 4 + k] * b[k * 4 + i % 4]; v }
        private fun flat(m: FloatArray) = floatArrayOf(m[0], m[4], m[12], m[1], m[5], m[13], m[3], m[7], m[15])
    }
}

/** 按 3×3 投影矩阵（dp）画内容。 */
internal fun Modifier.project(h: FloatArray): Modifier = drawWithContent {
    val k = density
    val m = android.graphics.Matrix().apply { setValues(floatArrayOf(h[0], h[1], h[2] * k, h[3], h[4], h[5] * k, h[6] / k, h[7] / k, h[8])) }
    val c = drawContext.canvas.nativeCanvas
    c.save(); c.concat(m); drawContent(); c.restore()
}

/** 书脊：封面平均色压暗当底，顶上一枚小封面，下面竖排「歌名  歌手」，两条棱一亮一暗。 */
@Composable
internal fun CdSpine(cover: String?, label: String, t: Float, side: Float, facing: Float, modifier: Modifier) {
    val ctx = LocalContext.current
    var tone by remember(cover) { mutableStateOf(Color(0.35f, 0.35f, 0.35f)) }
    LaunchedEffect(cover) {
        val r = cover?.let { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(it).size(64).allowHardware(false).build()) }
        ((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { b ->
            val p = Color(Bitmap.createScaledBitmap(b, 1, 1, true).getPixel(0, 0)); tone = Color(p.red * 0.62f + 0.05f, p.green * 0.6f + 0.04f, p.blue * 0.6f + 0.04f) }
    }
    Box(modifier.size(t.dp, side.dp).clipToBounds()) {
        Canvas(Modifier.size(t.dp, side.dp)) {
            drawRect(tone)
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = max(6f, t * 0.46f) * density; color = withAlpha(android.graphics.Color.WHITE, 0.88f); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }
            val c = drawContext.canvas.nativeCanvas; val fm = p.fontMetrics
            c.save(); c.translate(size.width / 2, t * 1.23f * density); c.rotate(90f)
            c.drawText(TextUtils.ellipsize(label, p, (side - t * 1.4f) * density, TextUtils.TruncateAt.END).toString(), 0f, -(fm.ascent + fm.descent) / 2, p)
            c.restore()
            val e = 0.7f * density
            drawRect(Color.White.copy(alpha = 0.16f), Offset.Zero, Size(e, size.height)); drawRect(Color.Black.copy(alpha = 0.35f), Offset(size.width - e, 0f), Size(e, size.height))
        }
        Box(Modifier.offset((t * 0.14f).dp, (t * 0.16f).dp)) { CoverThumb(cover, t * 0.72f, round = false, corner = 1f) }
        Canvas(Modifier.size(t.dp, side.dp)) { drawRect(Color.Black.copy(alpha = 0.32f * (1 - facing))) }
    }
}

/** 盖在封面上的印刷纸面（iOS SleeveFinish）和卡片软影（iOS GPUBake.cardShadow），各画一次，所有封面共用。 */
internal object CdFinish {
    val paper: Bitmap by lazy {
        val s = 600f; val b = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var seed = 0x9E3779B97F4A7C15uL.toLong()
        fun rnd(): Float { seed = seed * 6364136223846793005L + 1442695040888963407L; return (seed ushr 33) / 2147483648f }
        fun ink(white: Boolean, a: Float) = android.graphics.Color.argb((a * 255 + 0.5f).toInt(), if (white) 255 else 0, if (white) 255 else 0, if (white) 255 else 0)
        // 纸纹颗粒
        repeat(5200) { p.color = ink(rnd() > 0.5f, 0.018f + rnd() * 0.02f); val w = 0.8f + rnd() * 1.2f; val x = rnd() * s; val y = rnd() * s; c.drawRect(x, y, x + w, y + w, p) }
        fun glow(x: Float, y: Float, r: Float, colors: IntArray, at: FloatArray) { c.drawRect(0f, 0f, s, s, Paint().apply { shader = RadialGradient(x, y, r, colors, at, Shader.TileMode.CLAMP) }) }
        glow(s / 2, s / 2, s * 0.72f, intArrayOf(0, 0, ink(false, 0.16f)), floatArrayOf(0f, 0.72f, 1f))                                  // 边缘压暗
        glow(s * 0.18f, s * 0.12f, s * 0.75f, intArrayOf(ink(true, 0.14f), ink(true, 0f)), floatArrayOf(0f, 1f))                        // 覆膜反光
        p.color = ink(true, 0.2f); c.drawRect(0f, 0f, s, 1.5f, p); c.drawRect(0f, 0f, 1.2f, s, p)                                        // 纸边
        p.color = ink(false, 0.28f); c.drawRect(0f, s - 1.5f, s, s, p); c.drawRect(s - 1.2f, 0f, s, s, p)
        for (x in listOf(0f, s)) for (y in listOf(0f, s)) glow(x, y, 7f, intArrayOf(ink(true, 0.16f), ink(true, 0f)), floatArrayOf(0f, 1f))
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = 0.6f                                                // 细擦痕
        repeat(10) { val x = rnd() * s; val y = rnd() * s; val len = 15 + rnd() * 50; val a = -0.5f + rnd(); p.color = ink(true, 0.035f + rnd() * 0.03f); c.drawLine(x, y, x + cos(a) * len, y + sin(a) * len, p) }
        b
    }
    /** 四周各多出边长的 0.24。 */
    val shadow: Bitmap by lazy {
        Bitmap.createBitmap(296, 296, Bitmap.Config.ARGB_8888).also { b ->
            android.graphics.Canvas(b).drawRoundRect(48f, 58f, 248f, 258f, 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(89, 0, 0, 0); maskFilter = BlurMaskFilter(26f, BlurMaskFilter.Blur.NORMAL) })
        }
    }
}
