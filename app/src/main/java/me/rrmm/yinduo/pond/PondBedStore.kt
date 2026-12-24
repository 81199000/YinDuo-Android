package me.rrmm.yinduo.pond

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 自定义池底（iOS PondBedStore）：照片缩到长边 2048 存进 filesDir/CustomBed，水色光照沿用「山涧卵石」。
 * 选中的存 `pondTheme`（内置主题 id 或 [CUSTOM]）。读写文件的函数在 IO 线程调。
 */
object PondBedStore {
    const val CUSTOM = "custom"
    private const val BASE = "pebbles"
    private const val MAX_SIDE = 2048

    private fun dir(c: Context) = File(c.filesDir, "CustomBed")

    /** 每张照片一个新文件名：渲染器按路径判断要不要重读贴图，同名覆盖会以为没换。 */
    fun bed(c: Context): File? = dir(c).listFiles { f -> f.name.startsWith("bed-") && f.name.endsWith(".jpg") }?.maxByOrNull { it.name }

    /** 启动 / 设置里选中时调用。 */
    fun apply(c: Context, id: String, controller: PondController) {
        if (id != CUSTOM) { controller.setTheme(id); return }
        val f = bed(c) ?: return
        val base = controller.catalog.theme(BASE) ?: controller.catalog.themes.firstOrNull() ?: return
        controller.setTheme(base.copy(id = "$CUSTOM-${f.nameWithoutExtension}", name = "自定义壁纸", bed = f.absolutePath, bedScale = 1f, bedAlign = "center"))
    }

    /** 缩放后的尺寸：长边不超过 2048，不放大。 */
    fun fit(w: Int, h: Int, side: Int = MAX_SIDE): Pair<Int, Int> {
        val k = min(1f, side.toFloat() / max(w, h).coerceAtLeast(1))
        return (w * k).roundToInt().coerceAtLeast(1) to (h * k).roundToInt().coerceAtLeast(1)
    }

    /** 任意图片 → 摆正方向、长边 ≤2048 的 jpg（池底和上架共用）；读不出来 = null。重新编码后原图的定位等信息不会带出去。 */
    fun shrink(data: ByteArray): ByteArray? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val src = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val (w, h) = fit(src.width, src.height)
        val m = Matrix().apply { postScale(w.toFloat() / src.width, h.toFloat() / src.height); orient(this, data) }
        jpeg(Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true), 88)
    }.getOrNull()

    private fun orient(m: Matrix, data: ByteArray) {
        val tag = runCatching { ExifInterface(ByteArrayInputStream(data)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        when (tag) {
            2 -> m.postScale(-1f, 1f)
            3 -> m.postRotate(180f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.postRotate(90f)
            7 -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            8 -> m.postRotate(270f)
        }
    }

    fun jpeg(b: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    /** 存成新的池底，成功后才删旧的。 */
    fun save(c: Context, data: ByteArray): Boolean {
        val jpg = shrink(data) ?: return false
        val d = dir(c).apply { mkdirs() }
        val new = File(d, "bed-%013d.jpg".format(System.currentTimeMillis())); val tmp = File(d, "new.part")
        val ok = runCatching { tmp.writeBytes(jpg); tmp.renameTo(new) }.getOrDefault(false)
        if (!ok) { tmp.delete(); return false }
        d.listFiles()?.filter { it != new }?.forEach { it.delete() }
        return true
    }
}
