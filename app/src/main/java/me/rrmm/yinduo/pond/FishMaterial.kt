package me.rrmm.yinduo.pond

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 鱼体质感贴图 —— 逐行移植 iOS PondKit/Rendering/FishMaterial.swift。
 * r g = 背部法线 xy（0…1 编码），b = 鳍膜薄度，a = 高度。首行 = 图像顶行。
 */
object FishMaterial {
    class Result(val width: Int, val height: Int, val pixels: ByteArray)

    /** bmp 必须是非预乘的 ARGB_8888（直通 alpha） */
    fun build(bmp: Bitmap, headRightHint: Boolean?): Result? {
        val W = bmp.width; val H = bmp.height
        if (W <= 8 || H <= 8) return null
        val argb = IntArray(W * H)
        bmp.getPixels(argb, 0, W, 0, 0, W, H)
        val N = W * H
        val alpha = FloatArray(N)
        val lum = FloatArray(N)
        for (i in 0 until N) {
            val p = argb[i]
            val a = ((p ushr 24) and 0xFF) / 255f
            alpha[i] = a
            if (a > 0.01f) {
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                lum[i] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }
        // 1. 中线 + 每列半宽
        var sy = 0f; var sa = 0f
        for (y in 0 until H) for (x in 0 until W) { val a = alpha[y * W + x]; sy += y * a; sa += a }
        val cy = (sy / max(sa, 1f)).toInt().coerceIn(0, H - 1)
        val hw = FloatArray(W)
        for (x in 0 until W) {
            if (alpha[cy * W + x] <= 0.5f) continue
            var t = cy; var b = cy
            while (t > 0 && alpha[(t - 1) * W + x] > 0.5f) t--
            while (b < H - 1 && alpha[(b + 1) * W + x] > 0.5f) b++
            hw[x] = max(cy - t, b - cy).toFloat()
        }
        // 2. 形态学开运算
        val win = max(8, W * 16 / 100)
        val env0 = slideMax(slideMin(hw, win), win)
        // 3. 尾柄
        var front = 0f; var back = 0f
        for (x in 0 until W / 2) front += hw[x]
        for (x in W / 2 until W) back += hw[x]
        val headRight = headRightHint ?: (front < back)
        val lo = W * 5 / 100; val hi = W * 45 / 100
        var xp = if (headRight) lo else W - 1 - lo
        var best = Float.MAX_VALUE
        for (k in lo until hi) {
            val x = if (headRight) k else W - 1 - k
            if (hw[x] > 1 && hw[x] < best) { best = hw[x]; xp = x }
        }
        val blend = W * 0.035f
        var env = env0.copyOf()
        for (x in 0 until W) {
            val toward = if (headRight) (x - xp).toFloat() else (xp - x).toFloat()
            env[x] *= smooth(-blend * 0.4f, blend, toward)
        }
        val r1 = max(2, W / 80)
        env = smooth1D(smooth1D(env, r1), r1)
        // 4. 鳍 + 高度
        var fin = FloatArray(N)
        var hgt = FloatArray(N)
        val lumBlur = boxBlur(lum, W, H, 1)
        for (y in 0 until H) {
            val dy = abs(y - cy).toFloat()
            for (x in 0 until W) {
                val i = y * W + x
                if (alpha[i] <= 0.02f) continue
                val e = env[x]
                fin[i] = if (e < 2) 1f else smooth(e - 2, e + 8, dy)
                val s = if (e > 1) min(dy / e, 1f) else 1f
                val dome = sqrt(max(0f, 1 - s * s)) * e * 1.6f
                hgt[i] = dome * (1 - fin[i]) + lumBlur[i] * 2.4f
            }
        }
        fin = boxBlur(fin, W, H, 3)
        hgt = boxBlur(hgt, W, H, 2)
        val reach = max(H / 2 - 1, 1).toFloat()
        for (y in 0 until H) {
            val dy = abs(y - cy).toFloat()
            for (x in 0 until W) {
                val i = y * W + x
                if (fin[i] <= 0.001f) continue
                val along = if (headRight) (xp - x).toFloat() else (x - xp).toFloat()
                val side = dy - env[x]
                val d = max(max(along, 0f) / (W * 0.30f), max(side, 0f) / (reach * 0.55f))
                fin[i] *= 0.3f + 0.7f * d.coerceIn(0f, 1f)
            }
        }
        // 5. 法线
        val out = ByteArray(N * 4)
        var hmax = 1f
        for (v in hgt) if (v > hmax) hmax = v
        for (y in 0 until H) {
            for (x in 0 until W) {
                val i = y * W + x
                val xl = max(x - 1, 0); val xr = min(x + 1, W - 1); val yu = max(y - 1, 0); val yd = min(y + 1, H - 1)
                val gx = (hgt[y * W + xr] - hgt[y * W + xl]) * 0.5f
                val gy = (hgt[yd * W + x] - hgt[yu * W + x]) * 0.5f
                var nx = -gx; var ny = -gy
                val l = sqrt(nx * nx + ny * ny + 1f)
                nx /= l; ny /= l
                out[i * 4] = enc((nx * 0.5f + 0.5f) * 255 + 0.5f)
                out[i * 4 + 1] = enc((ny * 0.5f + 0.5f) * 255 + 0.5f)
                out[i * 4 + 2] = enc(fin[i] * 255 + 0.5f)
                out[i * 4 + 3] = enc(hgt[i] / hmax * 255 + 0.5f)
            }
        }
        dilateOutside(out, alpha, W, H, 6)
        return Result(W, H, out)
    }

    private fun enc(v: Float): Byte = v.coerceIn(0f, 255f).toInt().toByte()

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun smooth1D(a: FloatArray, r: Int): FloatArray = FloatArray(a.size) { i ->
        val lo = max(0, i - r); val hi = min(a.size - 1, i + r)
        var s = 0f
        for (k in lo..hi) s += a[k]
        s / (hi - lo + 1)
    }

    private fun slideMin(a: FloatArray, win: Int): FloatArray {
        val r = win / 2
        return FloatArray(a.size) { i ->
            var m = Float.MAX_VALUE
            for (k in max(0, i - r)..min(a.size - 1, i + r)) if (a[k] < m) m = a[k]
            m
        }
    }

    private fun slideMax(a: FloatArray, win: Int): FloatArray {
        val r = win / 2
        return FloatArray(a.size) { i ->
            var m = -Float.MAX_VALUE
            for (k in max(0, i - r)..min(a.size - 1, i + r)) if (a[k] > m) m = a[k]
            m
        }
    }

    private fun boxBlur(a: FloatArray, W: Int, H: Int, r: Int): FloatArray {
        if (r <= 0) return a
        val tmp = FloatArray(a.size)
        val out = FloatArray(a.size)
        val k = 1f / (2 * r + 1)
        for (y in 0 until H) {
            var s = 0f
            for (x in -r..r) s += a[y * W + x.coerceIn(0, W - 1)]
            for (x in 0 until W) {
                tmp[y * W + x] = s * k
                s += a[y * W + min(W - 1, x + r + 1)] - a[y * W + max(0, x - r)]
            }
        }
        for (x in 0 until W) {
            var s = 0f
            for (y in -r..r) s += tmp[y.coerceIn(0, H - 1) * W + x]
            for (y in 0 until H) {
                out[y * W + x] = s * k
                s += tmp[min(H - 1, y + r + 1) * W + x] - tmp[max(0, y - r) * W + x]
            }
        }
        return out
    }

    private fun dilateOutside(px: ByteArray, alpha: FloatArray, W: Int, H: Int, passes: Int) {
        var filled = BooleanArray(alpha.size) { alpha[it] > 0.02f }
        val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        repeat(passes) {
            val next = filled.copyOf()
            for (y in 0 until H) for (x in 0 until W) {
                if (filled[y * W + x]) continue
                for (d in dirs) {
                    val xx = x + d[0]; val yy = y + d[1]
                    if (xx < 0 || xx >= W || yy < 0 || yy >= H || !filled[yy * W + xx]) continue
                    val s = (yy * W + xx) * 4; val t = (y * W + x) * 4
                    px[t] = px[s]; px[t + 1] = px[s + 1]; px[t + 2] = px[s + 2]; px[t + 3] = px[s + 3]
                    next[y * W + x] = true
                    break
                }
            }
            filled = next
        }
    }
}
