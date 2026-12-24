package me.rrmm.yinduo.pond

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 鱼池主题（照搬 iOS PondKit/Catalog/PondTheme.swift 的字段和默认值）。素材在 assets/pond/Themes/<id>/。 */
data class PondTheme(
    val id: String,
    val name: String,
    val dir: String,
    val bed: String = "bed.jpg",
    val bedScale: Float = 1f,
    val bedAlign: String = "center",
    val sky: String = "sky.jpg",
    val reflection: Float = 2.2f,
    val feedRatio: Float = 0.45f,
    val waterTint: FloatArray = floatArrayOf(0.86f, 0.95f, 0.93f),
    val deepColor: FloatArray = floatArrayOf(0.03f, 0.12f, 0.14f),
    val skyTop: FloatArray = floatArrayOf(0.62f, 0.72f, 0.78f),
    val skyBottom: FloatArray = floatArrayOf(0.10f, 0.16f, 0.20f),
    val lightColor: FloatArray = floatArrayOf(1.0f, 0.97f, 0.90f),
    val lightDirection: FloatArray = floatArrayOf(0.3f, -0.75f, 0.6f),
    val refraction: Float = 14f,
    val caustics: Float = 0.55f,
    val causticScale: Float = 80f,
    val specular: Float = 1.2f,
    val edgeShadow: Float = 0.55f,
    val brightness: Float = 1f,
    val damping: Float = 0.995f,
    val waveSpeed: Float = 110f,
    val ambientRipples: Float = 1.2f,
    val breeze: Float = 0.4f,
    val fishDepth: Float = 1f,
    val defaultFish: List<String> = emptyList(),
    val night: Float = 0f,
) {
    /** 自定义壁纸的 bed 是手机里的绝对路径，其余在 assets。 */
    val bedPath get() = if (bed.startsWith("/")) bed else "$dir/$bed"
    val skyPath get() = "$dir/$sky"
}

/** 鱼种（照搬 FishSpecies.swift）。 */
data class FishSpecies(
    val id: String,
    val name: String,
    val dir: String,
    val sprite: String = "sprite.png",
    val headRight: Boolean = true,
    val length: Float = 0.17f,
    val speedLo: Float = 0.045f,
    val speedHi: Float = 0.11f,
    val tailAmplitude: Float = 0.09f,
    val tailFrequency: Float = 1.4f,
    val depth: Float = 0.6f,
    val eatsWords: Boolean = true,
) {
    val spritePath get() = "$dir/$sprite"
}

class PondCatalog(val themes: List<PondTheme>, val fish: List<FishSpecies>) {
    fun theme(id: String) = themes.firstOrNull { it.id == id }
    fun species(id: String) = fish.firstOrNull { it.id == id }

    companion object {
        private const val ROOT = "pond"

        fun load(ctx: Context): PondCatalog {
            val am = ctx.assets
            val themes = (am.list("$ROOT/Themes") ?: emptyArray()).sorted().mapNotNull { d ->
                val dir = "$ROOT/Themes/$d"
                runCatching { parseTheme(JSONObject(am.open("$dir/theme.json").bufferedReader().readText()), dir) }.getOrNull()
            }
            val fish = (am.list("$ROOT/Fish") ?: emptyArray()).sorted().mapNotNull { d ->
                val dir = "$ROOT/Fish/$d"
                runCatching { parseFish(JSONObject(am.open("$dir/fish.json").bufferedReader().readText()), dir) }.getOrNull()
            }
            return PondCatalog(themes, fish)
        }

        private fun JSONObject.f(k: String, d: Float) = if (has(k)) getDouble(k).toFloat() else d
        private fun JSONObject.v3(k: String, d: FloatArray): FloatArray {
            val a = optJSONArray(k) ?: return d
            return FloatArray(3) { a.getDouble(it).toFloat() }
        }
        private fun JSONArray.strings() = (0 until length()).map { getString(it) }

        fun parseTheme(o: JSONObject, dir: String): PondTheme {
            val t = PondTheme(id = o.getString("id"), name = o.optString("name", o.getString("id")), dir = dir)
            return t.copy(
                bed = o.optString("bed", t.bed),
                bedScale = o.f("bedScale", t.bedScale),
                bedAlign = o.optString("bedAlign", t.bedAlign),
                sky = o.optString("sky", t.sky),
                reflection = o.f("reflection", t.reflection),
                feedRatio = o.f("feedRatio", t.feedRatio),
                waterTint = o.v3("waterTint", t.waterTint),
                deepColor = o.v3("deepColor", t.deepColor),
                skyTop = o.v3("skyTop", t.skyTop),
                skyBottom = o.v3("skyBottom", t.skyBottom),
                lightColor = o.v3("lightColor", t.lightColor),
                lightDirection = o.v3("lightDirection", t.lightDirection),
                refraction = o.f("refraction", t.refraction),
                caustics = o.f("caustics", t.caustics),
                causticScale = o.f("causticScale", t.causticScale),
                specular = o.f("specular", t.specular),
                edgeShadow = o.f("edgeShadow", t.edgeShadow),
                brightness = o.f("brightness", t.brightness),
                damping = o.f("damping", t.damping),
                waveSpeed = o.f("waveSpeed", t.waveSpeed),
                ambientRipples = o.f("ambientRipples", t.ambientRipples),
                breeze = o.f("breeze", t.breeze),
                fishDepth = o.f("fishDepth", t.fishDepth),
                defaultFish = o.optJSONArray("defaultFish")?.strings() ?: t.defaultFish,
            )
        }

        fun parseFish(o: JSONObject, dir: String): FishSpecies {
            val f = FishSpecies(id = o.getString("id"), name = o.optString("name", o.getString("id")), dir = dir)
            val sp = o.optJSONArray("speed")
            return f.copy(
                sprite = o.optString("sprite", f.sprite),
                headRight = o.optBoolean("headRight", f.headRight),
                length = o.f("length", f.length),
                speedLo = sp?.getDouble(0)?.toFloat() ?: f.speedLo,
                speedHi = sp?.getDouble(1)?.toFloat() ?: f.speedHi,
                tailAmplitude = o.f("tailAmplitude", f.tailAmplitude),
                tailFrequency = o.f("tailFrequency", f.tailFrequency),
                depth = o.f("depth", f.depth),
                eatsWords = o.optBoolean("eatsWords", f.eatsWords),
            )
        }
    }
}
