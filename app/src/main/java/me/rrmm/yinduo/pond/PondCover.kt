package me.rrmm.yinduo.pond

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 水底封面一帧（dp，池子坐标）。移植 iOS PondCoverFrame。 */
class PondCoverFrame(
    val image: Bitmap, val key: String,
    val rect: FloatArray, val alpha: Float, val radius: Float, val blur: Float, val lift: Float,
    val shadowX: Float, val shadowY: Float, val bright: Float,
    val caption: Bitmap?, val captionKey: String, val captionRect: FloatArray, val captionAlpha: Float,
)

/** 当前歌封面沉进池底：沉 → 落定 → 换歌先浮起再沉。逐行移植 iOS PondCoverAnimator。 */
class PondCoverAnimator {
    var rect = RectF()
    var cornerRadius = 14f
    var wantShown = false
    var captionShown = true

    companion object {
        const val SINK = 0.8f; const val RISE = 0.55f; const val SWAP = 0.32f; const val CAP_FADE = 0.3f
    }

    var progress = 0f; private set
    var image: Bitmap? = null; private set
    var key = ""; private set
    var caption: Bitmap? = null; private set
    var captionKey = ""; private set
    var captionRect = RectF(); private set
    private var captionFade = 1f
    private var shownRect = RectF()

    private class Content(val image: Bitmap?, val key: String, val caption: Bitmap?, val captionKey: String, var captionRect: RectF)
    private var pending: Content? = null
    private var landed = false

    fun setContent(img: Bitmap?, key: String, caption: Bitmap?, captionKey: String, captionRect: RectF) {
        if (key == this.key && captionKey == this.captionKey && key.isNotEmpty()) {
            pending = null; this.captionRect = captionRect; return
        }
        pending?.let { if (it.key == key && it.captionKey == captionKey) { it.captionRect = captionRect; return } }
        val c = Content(img, key, caption, captionKey, captionRect)
        if (progress <= 0.001f) { apply(c); pending = null } else pending = c
    }

    private fun apply(c: Content) {
        image = c.image; key = c.key; caption = c.caption; captionKey = c.captionKey; captionRect = c.captionRect
    }

    private val gliding get() = progress > 0.001f && (abs(shownRect.left - rect.left) > 0.25f ||
        abs(shownRect.top - rect.top) > 0.25f || abs(shownRect.width() - rect.width()) > 0.25f)
    private val captionTarget get() = if (captionShown) 1f else 0f

    val animating get() = pending != null || (wantShown && image != null && progress < 1) || (!wantShown && progress > 0) ||
        gliding || (progress > 0 && captionFade != captionTarget)

    /** 返回 true = 这一帧刚落底（要激起涟漪） */
    fun step(dt: Float): Boolean {
        var hit = false
        val p = pending
        if (p != null) {
            progress = max(0f, progress - dt / SWAP)
            if (progress <= 0) { apply(p); pending = null; landed = false }
        } else if (wantShown && image != null) {
            progress = min(1f, progress + dt / SINK)
            if (progress >= 1 && !landed) { landed = true; hit = true }
        } else progress = max(0f, progress - dt / RISE)
        if (progress < 0.6f) landed = false
        if (progress <= 0.001f || shownRect.width() < 1) shownRect.set(rect)
        else {
            val k = 1 - exp(-dt * 11)
            val l = shownRect.left + (rect.left - shownRect.left) * k
            val t = shownRect.top + (rect.top - shownRect.top) * k
            val w = shownRect.width() + (rect.width() - shownRect.width()) * k
            val h = shownRect.height() + (rect.height() - shownRect.height()) * k
            shownRect.set(l, t, l + w, t + h)
            if (!gliding) shownRect.set(rect)
        }
        val ct = captionTarget
        captionFade = when {
            progress <= 0.001f -> ct
            captionFade < ct -> min(ct, captionFade + dt / CAP_FADE)
            captionFade > ct -> max(ct, captionFade - dt / CAP_FADE)
            else -> captionFade
        }
        return hit
    }

    fun frame(lightDir: FloatArray): PondCoverFrame? {
        val r = if (shownRect.width() > 4) shownRect else rect
        val img = image ?: return null
        if (progress <= 0.001f || r.width() <= 4) return null
        val s = progress
        val lift = (1 - s) * (1 - s)
        val scale = 1 + 0.24f * lift
        val al = min(1f, s / 0.32f)
        val a = al * al * (3 - 2 * al)
        val ll = max(hypot(hypot(lightDir[0], lightDir[1]), lightDir[2]), 1e-5f)
        val dx = -lightDir[0] / ll; val dy = -lightDir[1] / ll
        val shX = dx * (2.5f + 36 * lift); val shY = dy * (2.5f + 36 * lift) + 2.5f + 8 * lift
        val hx = r.width() * 0.5f * scale; val hy = r.height() * 0.5f * scale
        val cx = r.centerX(); val cy = r.centerY() - 14 * lift
        var cap = FloatArray(4)
        var capAlpha = 0f
        if (caption != null && captionRect.width() > 4 && captionFade > 0.001f) {
            val k = r.width() / max(rect.width(), 1f)
            val relX = (captionRect.centerX() - rect.centerX()) * k
            val relY = (captionRect.centerY() - rect.centerY()) * k
            cap = floatArrayOf(cx + relX * scale, cy + relY * scale, captionRect.width() * 0.5f * scale, captionRect.height() * 0.5f * scale)
            val f = captionFade * captionFade * (3 - 2 * captionFade)
            capAlpha = a * f
        }
        return PondCoverFrame(img, key, floatArrayOf(cx, cy, hx, hy), a, cornerRadius * scale, 4.2f * lift, lift,
            shX, shY, 0.16f * lift, if (capAlpha > 0) caption else null, captionKey, cap, capAlpha)
    }
}
