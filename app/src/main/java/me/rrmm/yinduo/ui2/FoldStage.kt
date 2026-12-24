package me.rrmm.yinduo.ui2

import android.app.Activity
import android.content.Context
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlin.math.max
import kotlin.math.min

/** 一块矩形（dp）。不用 RectF：单测里 android.graphics 是空壳。 */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun rectF() = RectF(left, top, right, bottom)
}

/** 机型形态（iOS DeviceForm）：折叠屏不管外屏内屏都走 Duo 排法，直板机走镜像排法。 */
object DeviceForm {
    /** 有铰链 = 折叠屏；没报铰链但屏幕短宽（长宽比 0.6 以上，直板机都在 0.57 以下）也按折叠屏排，不然专辑会压到歌词。 */
    fun candybar(hasHinge: Boolean, w: Float, h: Float) = !hasHinge && min(w, h) / max(1f, max(w, h)) < 0.6f
}

/**
 * 折痕分屏（iOS StageLayout）。折痕横着：上半屏歌词 + 专辑架，下半屏鱼池；折痕竖着：左鱼池、右听歌页。
 * 平放 / 合上：整屏鱼池。单位 dp，StageLayoutTest 直接测。
 */
data class StageLayout(val w: Float, val h: Float, val hinge: Area?) {
    val fold = hinge != null
    val horizontalFold = hinge != null && hinge.width > hinge.height
    val sideFold = fold && !horizontalFold
    val pond = when { hinge == null -> Area(0f, 0f, w, h); horizontalFold -> Area(0f, hinge.bottom, w, h); else -> Area(0f, 0f, hinge.left, h) }
    val lyrics = when { hinge == null -> Area(0f, 0f, w, h); horizontalFold -> Area(0f, 0f, w, hinge.top); else -> Area(hinge.right, 0f, w, h) }

    companion object {
        /** 铰链在这个角度区间算半折叠（iOS：160° 以上算平放）。 */
        fun halfAngle(deg: Float) = deg >= 30f && deg < 160f

        /**
         * 半折叠时的折痕。feature = 系统报的折痕；half = 是不是半折叠。
         * 系统没报折痕但铰链是半开的：内屏折痕总在长边正中，照这个补（外屏短边不到 560dp，不分）。
         */
        fun hinge(w: Float, h: Float, feature: Area?, half: Boolean): Area? {
            if (!half) return null
            val f = feature ?: if (min(w, h) < 560f) return null else if (w > h) Area(w / 2, 0f, w / 2, h) else Area(0f, h / 2, w, h / 2)
            // 折痕太靠边（分屏小窗里只剩一条边）就不分
            val at = if (f.width > f.height) f.top / h else f.left / w
            return f.takeIf { at in 0.25f..0.75f }
        }
    }
}

/** 系统报的折痕（dp）和是否半折叠。 */
class HingeInfo(val has: Boolean, val feature: Area?, val half: Boolean)

/** 半折叠上半屏的专辑架在不在翻（翻的时候歌词藏起来）。 */
class FoldFlow { var browsing by mutableStateOf(false) }

/** 读折痕和铰链角度（iOS HingeReader）。姿态和角度任意一个说半开就算：有的系统只报其中一个。 */
@Composable
fun rememberHinge(density: Float): HingeInfo {
    val ctx = LocalContext.current
    val sensors = remember { ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    val sensor = remember { sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) }
    var feature by remember { mutableStateOf<FoldingFeature?>(null) }
    var halfAngle by remember { mutableStateOf(false) }
    val act = ctx as? Activity
    if (act != null) LaunchedEffect(act) {
        WindowInfoTracker.getOrCreate(act).windowLayoutInfo(act).collect { info ->
            feature = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            android.util.Log.i("YinDuo", "折痕 ${feature?.bounds} 姿态 ${feature?.state}")
        }
    }
    DisposableEffect(sensor) {
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { halfAngle = StageLayout.halfAngle(e.values[0]) }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) sensors.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { sensors.unregisterListener(l) }
    }
    val f = feature
    return HingeInfo(sensor != null || f != null,
        f?.bounds?.let { Area(it.left / density, it.top / density, it.right / density, it.bottom / density) },
        halfAngle || f?.state == FoldingFeature.State.HALF_OPENED)
}
