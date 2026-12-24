package me.rrmm.yinduo.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.net.Http
import me.rrmm.yinduo.pond.PondBedStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

data class WallItem(
    val id: String, val name: String, val w: Int, val h: Int, val likes: Int, val downloads: Int,
    val img: String, val thumb: String, val liked: Boolean,
) {
    companion object {
        fun of(o: JSONObject) = WallItem(o.getString("id"), o.optString("name", "未命名"), o.optInt("w", 3), o.optInt("h", 4), o.optInt("likes"),
            o.optInt("downloads"), o.getString("img"), o.getString("thumb"), o.optBoolean("liked"))

        /** 列表；坏的一条跳过，不连累整页。 */
        fun list(text: String): List<WallItem> {
            val a = JSONObject(text).optJSONArray("items") ?: return emptyList()
            return (0 until a.length()).mapNotNull { runCatching { of(a.getJSONObject(it)) }.getOrNull() }
        }
    }
}

/** 壁纸广场接口（iOS WallAPI，oneduo.app/api/wall）。只带一个本机随机 ID，不带任何账号信息。 */
class WallApi(private val ctx: Context) {
    class Failure(msg: String) : IOException(msg)

    companion object {
        private const val BASE = "https://oneduo.app"
        fun url(path: String) = if (path.startsWith("https://")) path else BASE + path
    }

    /** 不是硬件号，只用来防重复点赞和限制每天上架张数。 */
    private val device: String by lazy {
        val sp = ctx.getSharedPreferences("yd_services", Context.MODE_PRIVATE)
        sp.getString("wallDeviceID", null) ?: UUID.randomUUID().toString().uppercase().also { sp.edit().putString("wallDeviceID", it).apply() }
    }
    private val client = Http.client.newBuilder().callTimeout(180, TimeUnit.SECONDS).build()

    private suspend fun call(path: String, body: RequestBody? = null): ByteArray = withContext(Dispatchers.IO) {
        val r = Request.Builder().url(url(path)).header("User-Agent", YinDuoRemote.UA).header("X-YD-Device", device)
        if (body != null) r.post(body)
        client.newCall(r.build()).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) throw Failure(runCatching { JSONObject(bytes.decodeToString()).getString("error") }.getOrDefault("服务器返回 ${resp.code}"))
            bytes
        }
    }

    private suspend fun json(path: String, body: RequestBody? = null, fail: String): JSONObject {
        val o = runCatching { JSONObject(call(path, body).decodeToString()) }.getOrElse { throw if (it is IOException) it else Failure(fail) }
        if (!o.optBoolean("ok")) throw Failure(o.optString("error").ifEmpty { fail })
        return o
    }

    private val empty get() = ByteArray(0).toRequestBody()

    suspend fun list(sort: String) = WallItem.list(json("/api/wall/list?sort=$sort", fail = "加载失败").toString())
    suspend fun like(id: String): Pair<Boolean, Int> = json("/api/wall/like/$id", empty, "操作失败").let { it.optBoolean("liked") to it.optInt("likes") }
    suspend fun countDownload(id: String): Int? = runCatching { json("/api/wall/download/$id", empty, "").optInt("downloads") }.getOrNull()
    suspend fun report(id: String) { json("/api/wall/report/$id", empty, "举报失败") }
    suspend fun image(path: String): ByteArray = call(path)

    /** 上架：[jpg] 已经过 [PondBedStore.shrink]。 */
    suspend fun upload(name: String, jpg: ByteArray) {
        val body = withContext(Dispatchers.Default) {
            val b = BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: throw Failure("图片读不出来")
            val tw = minOf(600, b.width); val th = (b.height * tw.toFloat() / b.width).toInt().coerceAtLeast(1)
            val thumb = PondBedStore.jpeg(Bitmap.createScaledBitmap(b, tw, th, true), 80)
            val type = "image/jpeg".toMediaType()
            MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("name", name)
                .addFormDataPart("w", "${b.width}").addFormDataPart("h", "${b.height}")
                .addFormDataPart("img", "img.jpg", jpg.toRequestBody(type)).addFormDataPart("thumb", "thumb.jpg", thumb.toRequestBody(type)).build()
        }
        json("/api/wall/upload", body, "上架失败")
    }
}
