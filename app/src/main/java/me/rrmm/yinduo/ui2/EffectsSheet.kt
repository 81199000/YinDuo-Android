package me.rrmm.yinduo.ui2

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.player.EqPreset
import me.rrmm.yinduo.player.EqState
import me.rrmm.yinduo.player.FxState
import me.rrmm.yinduo.player.FxUi
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.player.QishuiTuner
import me.rrmm.yinduo.ui.AppViewModel
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val CyanE = Color(0xFF64D2FF)

/**
 * 音质 / 音效面板（iOS App/EffectsSheet.swift）。
 * 音质 = 全局档位（各家按这个档取，取不到自动降）；音效 = 汽水 9 个音效 + 外放增强 + 10 段均衡器。
 */
@Composable
fun EffectsSheet(vm: AppViewModel, ui: PlayerUi, close: () -> Unit) {
    BackHandler(onBack = close)
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(YDPrefs.sp(ctx).getInt("fxTab", 1)) }
    var quality by remember { mutableStateOf(vm.player.quality) }
    var gains by remember { mutableStateOf(EqState.gains.copyOf()) }
    var preset by remember { mutableStateOf(EqState.preset) }
    val fx by FxState.ui.collectAsState()
    val speaker = fx.onSpeaker
    val core = QishuiTuner.available
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).tap(close), contentAlignment = Alignment.BottomCenter) {
        val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.78f).background(Color(0xFB1C1C1E), shape).border(0.6.dp, w(0.16f), shape).tap {}
            .semantics { contentDescription = "effectsSheet" }) {
            Box(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 12.dp)) {
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(34.dp)) {
                    for ((i, t) in listOf("音质", "音效").withIndex()) Column(Modifier.tap { tab = i; YDPrefs.sp(ctx).edit().putInt("fxTab", i).apply() }
                        .padding(horizontal = 14.dp, vertical = 6.dp).semantics { contentDescription = "fxTab.$i" + if (tab == i) "_on" else "" },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(t, fontSize = pt(17f), fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal, color = if (tab == i) Color.White else w(0.6f))
                        Box(Modifier.size(16.dp, 3.dp).background(if (tab == i) CyanE else Color.Transparent, CircleShape))
                    }
                }
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).size(30.dp).background(w(0.12f), CircleShape).tap(close)
                    .semantics { contentDescription = "fxClose" }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Close, null, tint = Color.White, modifier = Modifier.size(15.dp))
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // 外放增强：没选音效、手机喇叭在放时生效
                Row(Modifier.fillMaxWidth().alpha(if (core) 1f else 0.45f).background(w(0.08f), RoundedCornerShape(14.dp))
                    .tap { if (core) FxState.setSpeaker(ctx, !fx.speakerBoost) }.padding(14.dp)
                    .semantics { contentDescription = "fxSpeaker" + if (fx.speakerBoost) "_on" else "" },
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(if (speaker) "当前为扬声器播放" else "当前为耳机播放", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(if (speaker) "外放听感增强：切掉手机喇叭放不出的超低频" else "外放增强只在扬声器播放时生效", fontSize = pt(12f), color = w(0.6f))
                    }
                    Box(Modifier.size(51.dp, 31.dp).background(if (fx.speakerBoost) CyanE else w(0.16f), CircleShape).padding(2.dp),
                        contentAlignment = if (fx.speakerBoost) Alignment.CenterEnd else Alignment.CenterStart) {
                        Box(Modifier.size(27.dp).background(Color.White, CircleShape))
                    }
                }
                if (tab == 0) {
                    Column {
                        val subs = mapOf(Quality.HIRES to "最高到 24bit / 96kHz，要平台会员", Quality.LOSSLESS to "CD 音质 FLAC，要平台会员", Quality.EXHIGH to "320k，起播快",
                            Quality.HIGHER to "192k", Quality.STANDARD to "128k，省流量")
                        for (q in Quality.entries.reversed()) {
                            val gold = q == Quality.HIRES || q == Quality.LOSSLESS
                            Row(Modifier.fillMaxWidth().tap {
                                if (quality != q) {
                                    quality = q; vm.player.quality = q; YDPrefs.setStr(ctx, YDPrefs.QUALITY, q.name)
                                    android.util.Log.i("YinDuo", "音质档 改为 ${q.value}")
                                    if (ui.current != null) vm.player.reloadCurrent()
                                }
                            }.padding(vertical = 11.dp).semantics { contentDescription = "fxQuality.${q.value}" + if (quality == q) "_on" else "" },
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(q.label, fontSize = pt(16f), fontWeight = if (gold) FontWeight.SemiBold else FontWeight.Normal, color = if (gold) Color(0xFFFFD60A) else Color.White)
                                    Text(subs[q].orEmpty(), fontSize = pt(12f), color = w(0.6f))
                                }
                                if (quality == q) Icon(Icons.Filled.CheckCircle, null, tint = CyanE, modifier = Modifier.size(22.dp))
                            }
                        }
                        Text("按选的档位去取，平台给不到自动降一档；本家只给试听时自动换到别家的完整版。改了会接着当前进度重新取这首。" +
                            (ui.quality?.let { "这首现在实际是：${Quality.entries.firstOrNull { q -> q.value == it }?.label ?: it}。" } ?: ""),
                            fontSize = pt(11f), color = w(0.6f), modifier = Modifier.padding(top = 10.dp).semantics { contentDescription = "fxQualityNote" })
                    }
                } else {
                    EffectGrid(fx, vm.repo.qishui.isLoggedIn, ui.current != null) { FxState.select(ctx, it) }
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("均衡器", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
                        Text(preset, fontSize = pt(13f), color = w(0.6f), modifier = Modifier.semantics { contentDescription = "fxPresetName" })
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (p in EqPreset.entries) Text(p.title, fontSize = pt(13f), fontWeight = FontWeight.Medium, color = Color.White,
                            modifier = Modifier.background(if (preset == p.title) CyanE.copy(alpha = 0.35f) else w(0.08f), CircleShape)
                                .tap { gains = p.gains.copyOf(); preset = p.title; EqState.set(ctx, gains, preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp).semantics { contentDescription = "fxPreset.${p.title}" })
                    }
                    Row(Modifier.fillMaxWidth().background(w(0.06f), RoundedCornerShape(18.dp)).padding(vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                        for (i in EqPreset.frequencies.indices) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("%+.0f".format(gains[i]), fontSize = pt(10f), color = w(0.6f), modifier = Modifier.semantics { contentDescription = "fxGain.$i" })
                            BandSlider(gains[i], Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = "fxBand.$i" }) { v ->
                                if (v != gains[i]) { gains = gains.copyOf().also { it[i] = v }; preset = "自定义"; EqState.set(ctx, gains, preset) }
                            }
                            Text(EqPreset.labels[i], fontSize = pt(10f), color = w(0.6f))
                        }
                    }
                }
            }
        }
    }
}

/** 汽水音效，两列（iOS effectGrid）；再点一次关掉。 */
@Composable
private fun EffectGrid(fx: FxUi, loggedIn: Boolean, hasSong: Boolean, pick: (String) -> Unit) {
    val list = fx.catalog?.visible.orEmpty()
    if (!QishuiTuner.available || list.isEmpty()) {
        Text(when { !QishuiTuner.available -> "此版本未包含汽水音效内核"; !loggedIn -> "登录汽水音乐后可用"; hasSong -> "正在读取汽水音效…"; else -> "开始播放后可用" },
            fontSize = pt(13f), color = w(0.6f), modifier = Modifier.semantics { contentDescription = "fxNote" })
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in list.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (p in row) {
                val on = fx.key == p.key; val shape = RoundedCornerShape(12.dp)
                Column(Modifier.weight(1f).background(if (on) CyanE.copy(alpha = 0.28f) else w(0.07f), shape)
                    .border(1.dp, if (on) CyanE.copy(alpha = 0.8f) else Color.Transparent, shape).tap { pick(p.key) }.padding(12.dp)
                    .semantics { contentDescription = "fx.${p.key}" + if (on) "_on" else "" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(p.title, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                        Text("SVIP", fontSize = pt(9f), fontWeight = FontWeight.Black, color = w(0.85f), maxLines = 1,
                            modifier = Modifier.background(w(0.15f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp))
                    }
                    Text(if (p.key == "intelligent" && fx.smart != null) "已拿到这首歌的专属调校" else p.subtitle, fontSize = pt(11f), color = w(0.6f), maxLines = 1)
                }
            }
            if (row.size == 1) Box(Modifier.weight(1f))
        }
    }
}

/** 竖向均衡器推子（-12…+12 dB，按 1 dB 取整）。 */
@Composable
private fun BandSlider(value: Float, modifier: Modifier, set: (Float) -> Unit) {
    val onSet by androidx.compose.runtime.rememberUpdatedState(set)
    Canvas(modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(); down.consume()
            fun at(y: Float) = (((1 - (y / size.height).coerceIn(0f, 1f)) * 24 - 12).roundToInt()).toFloat()
            onSet(at(down.position.y))
            while (true) {
                val e = awaitPointerEvent(); val c = e.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) break
                c.consume(); onSet(at(c.position.y))
            }
        }
    }) {
        val h = size.height; val cx = size.width / 2
        val y = (1 - (value + 12) / 24) * h
        val t = 3.dp.toPx()
        drawRoundRect(Color.White.copy(alpha = 0.15f), Offset(cx - t / 2, 0f), Size(t, h), CornerRadius(t / 2))
        drawRect(Color.White.copy(alpha = 0.25f), Offset(cx - 5.dp.toPx(), h / 2), Size(10.dp.toPx(), 1.dp.toPx()))
        drawRoundRect(CyanE.copy(alpha = 0.8f), Offset(cx - t / 2, min(y, h / 2)), Size(t, abs(y - h / 2)), CornerRadius(t / 2))
        drawCircle(Color.Black.copy(alpha = 0.25f), 9.dp.toPx(), Offset(cx, y + 1.dp.toPx()))
        drawCircle(Color.White, 8.dp.toPx(), Offset(cx, y))
    }
}
