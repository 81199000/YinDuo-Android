package me.rrmm.yinduo.ui2

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.player.PlayerController
import me.rrmm.yinduo.player.SleepTimer
import me.rrmm.yinduo.player.SleepTimerChoice
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** 暖灰：睡眠里的字和图标都用它，蓝通道很低（iOS SleepOverlay.warm）。 */
val SleepWarm = Color(0.78f, 0.62f, 0.44f)

/** 睡眠模式（iOS SleepMode）：床头看鱼池入睡。不息屏、暗暖光、定时淡出。 */
class SleepMode(private val ctx: Context, private val player: PlayerController) {
    var active by mutableStateOf(false); private set
    var choice by mutableStateOf(SleepTimerChoice.M45); private set
    /** 本次睡眠的亮度（面板里调，不改默认值）。 */
    var brightness by mutableDoubleStateOf(DEFAULT_BRIGHTNESS)
    var phase by mutableStateOf(SleepTimer.Phase.RUNNING); private set
    /** 画面亮度系数（到点后 30 秒从 1 落到 0）。 */
    var light by mutableDoubleStateOf(1.0); private set
    var remainingMinutes by mutableStateOf<Int?>(null); private set
    var panelShown by mutableStateOf(false)
    var askShown by mutableStateOf(false)
    /** 屏幕要不要保持常亮：前台默认常亮；睡眠定时到点后交还系统息屏。 */
    var keepAwake by mutableStateOf(true); private set
    /** 面板最后一次有操作的时刻：8 秒不碰自己收起。 */
    var panelTouch by mutableIntStateOf(0); private set
    var clockToken by mutableIntStateOf(0); private set
    val showClock get() = sp.getBoolean("sleepShowClock", true)
    private var timer: SleepTimer? = null
    private val sp get() = ctx.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)

    fun enter() {
        if (active) return
        choice = SleepTimerChoice.of(sp.getInt("sleepDefaultTimer", 45))
        brightness = sp.getFloat("sleepBrightness", DEFAULT_BRIGHTNESS.toFloat()).toDouble().coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        active = true; askShown = false; panelShown = false; light = 1.0; keepAwake = true
        val carried = me.rrmm.yinduo.player.OffTimer.handOff()?.also { choice = it.choice }
        android.util.Log.i("YinDuo", "睡眠 进入 定时=${choice.short} 亮度=${(brightness * 100).roundToInt()}%")
        restart(carried)
    }

    fun exit() {
        if (!active) return
        timer = null; active = false; panelShown = false; phase = SleepTimer.Phase.RUNNING; light = 1.0; remainingMinutes = null
        player.fadeGain = 1f; keepAwake = true
        android.util.Log.i("YinDuo", "睡眠 退出")
    }

    /** 面板里换定时：从现在重新算；已经淡了一半的音量回到原来。 */
    fun pick(c: SleepTimerChoice) {
        choice = c; keepAwake = true; light = 1.0
        android.util.Log.i("YinDuo", "睡眠 定时改为 ${c.short}")
        restart(); touchPanel()
    }

    private fun restart(carried: SleepTimer? = null) {
        timer = carried ?: SleepTimer(choice, now()); phase = SleepTimer.Phase.RUNNING; player.fadeGain = 1f; clockToken++; tick()
    }

    private fun now() = SystemClock.elapsedRealtime() / 1000.0

    /** 4 拍/秒（界面层的循环来调）：淡出时音量一步最多变 ~0.3%，听不出台阶。 */
    fun tick() {
        val t = timer ?: return
        val out = t.tick(now(), player.songRemaining)
        if (player.fadeGain != out.gain && (player.songRemaining != null || out.gain == 1f)) player.fadeGain = out.gain
        if (out.pauseNow) {
            player.pause(); player.fadeGain = 1f      // 停了以后恢复音量：明早手动点播放不会是哑的
            android.util.Log.i("YinDuo", "睡眠 到点 音乐已停，开始渐暗")
        }
        if (out.releaseNow) { keepAwake = false; android.util.Log.i("YinDuo", "睡眠 已全黑，交还系统息屏") }
        if (phase != out.phase) { phase = out.phase; android.util.Log.i("YinDuo", "睡眠 阶段=${out.phase} 音量=${"%.2f".format(out.gain)} 亮度系数=${"%.2f".format(out.light)}") }
        if (kotlin.math.abs(light - out.light) > 0.001 || (out.light == 0.0 && light != 0.0)) light = out.light
        val mins = out.remaining?.let { ceil(it / 60).toInt() }
        if (remainingMinutes != mins) remainingMinutes = mins
    }

    fun showPanel() { panelShown = true; touchPanel() }
    fun touchPanel() { panelTouch++ }

    val statusText: String get() = when (phase) {
        SleepTimer.Phase.DONE -> "已到点 · 晚安"
        SleepTimer.Phase.DIMMING -> "音乐已停 · 渐暗中"
        SleepTimer.Phase.FADING -> "音乐渐弱中 · 还剩 ${remainingMinutes ?: 0} 分钟"
        SleepTimer.Phase.RUNNING -> when (choice) {
            SleepTimerChoice.NONE -> "不定时"
            SleepTimerChoice.END_OF_SONG -> "放完这首就停" + (remainingMinutes?.let { " · 约 $it 分钟" } ?: "")
            else -> "还剩 ${remainingMinutes ?: choice.minutes} 分钟"
        }
    }

    /** 夜晚轻提示：夜里、在充电、正在放歌，一晚只弹一次。 */
    fun checkNightAsk(playing: Boolean) {
        val tonight = SleepTimer.nightKey(System.currentTimeMillis())
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val start = sp.getInt("sleepStartMinute", SleepClock.defaultStartMinute)
        val ok = SleepTimer.shouldAsk(SleepClock.isNight(SleepClock.minuteNow(), start), bm.isCharging, playing,
            sp.getString("sleepAskedNight", "") ?: "", tonight, active)
        if (!ok || askShown) return
        sp.edit().putString("sleepAskedNight", tonight).apply()   // 弹过就算，今晚不再弹
        askShown = true
        android.util.Log.i("YinDuo", "睡眠 夜晚提示 弹出")
    }

    companion object {
        const val DEFAULT_BRIGHTNESS = 0.15
        const val MIN_BRIGHTNESS = 0.04
        const val MAX_BRIGHTNESS = 0.6
    }
}

@Composable
private fun MoonGlyph(size: Float, color: Color) = Canvas(Modifier.size(size.dp)) {
    val s = this.size.width
    val outer = Path().apply { addOval(Rect(0f, 0f, s, s)) }
    val cut = Path().apply { addOval(Rect(s * 0.32f, -s * 0.22f, s * 1.32f, s * 0.78f)) }
    drawPath(Path().apply { op(outer, cut, PathOperation.Difference) }, color)
}

/**
 * 睡眠画面（iOS SleepOverlay）：整屏暗池，顶上一行极淡的时钟 / 剩余时间。
 * 轻点出暗色小面板（剩余时间、定时、亮度、退出）；双击或点「退出睡眠」才恢复。
 * iOS 是在鱼池着色器里压暗变暖，安卓用一层近黑的暖色罩在鱼池上，亮度 = 睡眠亮度 × 到点渐暗系数。
 */
@Composable
fun SleepOverlay(sleep: SleepMode, minute: Int, area: Area) {
    val dim = (1 - sleep.brightness * sleep.light).toFloat().coerceIn(0f, 1f)
    val ink = (min(0.85, 0.18 + sleep.brightness * 1.2) * sleep.light).toFloat()
    Box(Modifier.fillMaxSize().background(Color(0.035f, 0.02f, 0.008f, dim)).semantics { contentDescription = "sleepOverlay" }
        .pointerInput(Unit) {
            // 吃掉所有触摸：碰池子不溅水、不出声、不点亮
            detectTapGestures(onDoubleTap = { sleep.exit() }, onTap = { if (sleep.panelShown) sleep.panelShown = false else sleep.showPanel() })
        }) {
        // 半折叠：时钟和小面板放歌词那半屏，不骑在折痕上
        Box(Modifier.offset(area.left.dp, area.top.dp).size(area.width.dp, area.height.dp)) {
        if (sleep.showClock) Row(Modifier.fillMaxWidth().padding(top = 62.dp).semantics { contentDescription = "sleepClock" },
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            val c = SleepWarm.copy(alpha = ink)
            MoonGlyph(11f, c)
            Text("%02d:%02d".format(minute / 60, minute % 60), fontSize = pt(13f), color = c)
            Text("·", fontSize = pt(13f), color = c)
            Text(sleep.statusText, fontSize = pt(13f), color = c)
        }
        if (sleep.panelShown) Box(Modifier.align(Alignment.Center).padding(horizontal = 16.dp).widthIn(max = min(area.width - 32f, 440f).dp)) { SleepPanel(sleep) }
        }
    }
}

/** 暗色小面板：不用玻璃（玻璃会透出亮光），用近黑底 + 暖灰字。 */
@Composable
private fun SleepPanel(sleep: SleepMode) {
    val ink = SleepWarm.copy(alpha = 0.78f)
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().background(Color(0.05f, 0.04f, 0.03f), shape).border(0.8.dp, SleepWarm.copy(alpha = 0.12f), shape)
        .pointerInput(Unit) { detectTapGestures { sleep.touchPanel() } }   // 面板上点空白不关面板
        .padding(16.dp).semantics { contentDescription = "sleepPanel" }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MoonGlyph(14f, ink)
            Text("睡眠模式", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = ink)
            Spacer(Modifier.weight(1f))
            Text(sleep.statusText, fontSize = pt(13f), color = ink.copy(alpha = 0.78f * 0.75f), modifier = Modifier.semantics { contentDescription = "sleepStatus" })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (c in SleepTimerChoice.entries) {
                val on = c == sleep.choice
                Text(c.short, fontSize = pt(13f), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = ink, maxLines = 1, softWrap = false,
                    modifier = Modifier.background(if (on) SleepWarm.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f), CircleShape)
                        .tap { sleep.pick(c) }.padding(horizontal = 10.dp, vertical = 6.dp)
                        .semantics { contentDescription = "sleepChip.${c.minutes}" + if (on) "_on" else "" })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("☼", fontSize = pt(11f), color = ink)
            SleepDimSlider(sleep.brightness, Modifier.weight(1f)) { sleep.brightness = it; sleep.touchPanel() }
            Text("☀", fontSize = pt(14f), color = ink)
            Text("${(sleep.brightness * 100).roundToInt()}%", fontSize = pt(12f), color = ink, textAlign = TextAlign.End,
                modifier = Modifier.width(34.dp).semantics { contentDescription = "sleepBrightness" })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("收起", fontSize = pt(14f), color = ink, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)
                .background(Color.White.copy(alpha = 0.05f), CircleShape).tap { sleep.panelShown = false }.padding(vertical = 9.dp).semantics { contentDescription = "sleepFold" })
            Text("退出睡眠", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)
                .background(SleepWarm.copy(alpha = 0.2f), CircleShape).tap { sleep.exit() }.padding(vertical = 9.dp).semantics { contentDescription = "sleepExit" })
        }
        Text("双击屏幕也可退出", fontSize = pt(11f), color = ink.copy(alpha = 0.39f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/** 暗色滑条：白色圆钮在黑屏里太亮，这里画一个暖灰小圆钮。 */
@Composable
private fun SleepDimSlider(value: Double, modifier: Modifier, set: (Double) -> Unit) {
    val onSet by androidx.compose.runtime.rememberUpdatedState(set)
    val lo = SleepMode.MIN_BRIGHTNESS; val hi = SleepMode.MAX_BRIGHTNESS
    Canvas(modifier.height(30.dp).semantics { contentDescription = "sleepSlider" }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(); down.consume()
            val knob = 18.dp.toPx()
            fun at(x: Float) = lo + ((x - knob / 2) / (size.width - knob)).coerceIn(0f, 1f) * (hi - lo)
            onSet(at(down.position.x))
            while (true) {
                val e = awaitPointerEvent(); val c = e.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) break
                c.consume(); onSet(at(c.position.x))
            }
        }
    }) {
        val knob = 18.dp.toPx(); val t = 4.dp.toPx(); val cy = size.height / 2
        val x = knob / 2 + ((value - lo) / (hi - lo)).toFloat() * (size.width - knob)
        drawRoundRect(Color.White.copy(alpha = 0.08f), Offset(0f, cy - t / 2), Size(size.width, t), CornerRadius(t / 2))
        drawRoundRect(SleepWarm.copy(alpha = 0.45f), Offset(0f, cy - t / 2), Size(x, t), CornerRadius(t / 2))
        drawCircle(Color(0.05f, 0.04f, 0.03f), knob / 2, Offset(x, cy))
        drawCircle(SleepWarm.copy(alpha = 0.55f), knob / 2, Offset(x, cy))
    }
}

/** 夜深、充电、放歌时的轻提示。一晚只弹一次，点「不要」或不理它（20 秒）都不再弹。 */
@Composable
fun SleepAskToast(sleep: SleepMode) {
    Box(Modifier.fillMaxWidth().padding(top = 70.dp), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.glassIn(CircleShape).background(Color.Black.copy(alpha = 0.35f), CircleShape).padding(horizontal = 16.dp, vertical = 11.dp)
            .semantics { contentDescription = "sleepAsk" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MoonGlyph(14f, SleepWarm)
            Text("夜深了，要进睡眠模式吗", fontSize = pt(14f), color = Color.White)
            Text("不要", fontSize = pt(14f), color = Color.White.copy(alpha = 0.6f), modifier = Modifier.tap { sleep.askShown = false }.semantics { contentDescription = "sleepAskNo" })
            Text("进入", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = SleepWarm, modifier = Modifier.tap { sleep.enter() }.semantics { contentDescription = "sleepAskYes" })
        }
    }
}
