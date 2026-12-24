package me.rrmm.yinduo.ui2

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 首次进入的操作介绍（iOS OpsTour）：逐个圈出胶囊上的控件；屏幕上没有的那步自动跳过。 */
enum class TourStop(val title: String, val lines: List<Pair<String, String>>) {
    GRIP("拉条", listOf("上滑" to "拉开面板：今天 / 搜索 / 歌手 / 我的 / 设置", "胶囊任意位置上滑" to "同样能拉开", "下滑 / 点空白" to "收回")),
    COVER("黑胶封面", listOf("点" to "进 / 出听歌模式（整屏歌词 + 两边专辑）", "长按" to "打开专辑卡")),
    POND_COVER("水里的专辑", listOf("点" to "从水里捞出专辑架，左右翻、点一张直接换着听", "点水别处" to "只泛起涟漪")),
    LIKE("收藏", listOf("点" to "收藏 / 取消（各家一起）", "长按" to "只在某一家收藏")),
    COMMENT("评论", listOf("点" to "打开评论，默认这首歌所属平台；顶上可切换别家", "再点一次" to "收回")),
    DOWNLOAD("下载", listOf("点" to "下载正在放的这首（已经缓存完的直接存，不重下）", "长按" to "打开当前列表：单首下载或勾选批量下载")),
    SCRUBBER("进度条", listOf("拖动" to "跳到任意位置", "小白点" to "副歌起点，点一下跳过去（汽水的歌才有）")),
    QUALITY("音质 / 音效", listOf("点" to "选音质档位、均衡器")),
    ROLLER("滚筒", listOf("点" to "播放 / 暂停", "上下滑" to "切上一首 / 下一首", "长按" to "菜单：单曲循环 / 随机 / 顺序、加入歌单、去歌手 / 专辑")),
    PAGER("今天卡片", listOf("上下滑" to "翻卡片（推荐 / 日推 / 榜单 / 歌单）", "点封面" to "铺开 / 收回全部卡片", "上滑拉条" to "铺开全部卡片")),
}

object OpsTour {
    private const val SEEN = "opsTourSeen"
    val frames = mutableStateMapOf<TourStop, Rect>()
    private val counts = HashMap<TourStop, Int>()
    var stop by mutableStateOf<TourStop?>(null); private set
    var replay by mutableIntStateOf(0); private set

    fun attach(s: TourStop) { counts[s] = (counts[s] ?: 0) + 1 }
    /** 同一控件重绘时新旧两份会先后出现、消失，全没了才删。 */
    fun detach(s: TourStop) { val n = (counts[s] ?: 1) - 1; counts[s] = n; if (n <= 0) frames.remove(s) }

    fun seen(c: Context) = YDPrefs.bool(c, SEEN, false)
    val visible: List<TourStop> get() = TourStop.entries.filter { s -> frames[s]?.let { it.width > 4 && it.height > 4 } == true }
    fun start() { stop = visible.firstOrNull() }
    fun advance(c: Context) { val s = stop ?: return; stop = visible.firstOrNull { it > s }; if (stop == null) YDPrefs.setBool(c, SEEN, true) }
    fun skip(c: Context) { stop = null; YDPrefs.setBool(c, SEEN, true) }
    fun requestReplay() { replay++ }
}

fun Modifier.tourTarget(s: TourStop): Modifier = composed {
    DisposableEffect(s) { OpsTour.attach(s); onDispose { OpsTour.detach(s) } }
    onGloballyPositioned { val r = it.boundsInRoot(); if (OpsTour.frames[s] != r) OpsTour.frames[s] = r }
}

@Composable
fun OpsTourOverlay(ctx: Context) {
    val s = OpsTour.stop ?: return
    val f = OpsTour.frames[s] ?: return
    val stops = OpsTour.visible; val idx = stops.indexOf(s) + 1
    androidx.activity.compose.BackHandler { OpsTour.skip(ctx) }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { OpsTour.advance(ctx) } }) {
        val d = androidx.compose.ui.platform.LocalDensity.current.density
        val hole = Rect(f.left - 8 * d, f.top - 6 * d, f.right + 8 * d, f.bottom + 6 * d)
        Canvas(Modifier.fillMaxSize()) {
            val rr = RoundRect(hole, CornerRadius(14 * d))
            drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(0f, 0f, size.width, size.height)); addRoundRect(rr) }, Color.Black.copy(alpha = 0.62f))
            drawPath(Path().apply { addRoundRect(rr) }, CyanC, style = Stroke(2 * d))
        }
        val bw = minOf(330f, maxWidth.value - 32)
        val x = (hole.center.x / d).coerceIn(bw / 2 + 16, maxWidth.value - bw / 2 - 16) - bw / 2
        val above = hole.top / d > 260
        val place = if (above) Modifier.align(Alignment.BottomStart).offset(x.dp, (hole.top / d - 14 - maxHeight.value).dp) else Modifier.offset(x.dp, (hole.bottom / d + 14).dp)
        Column(place.width(bw.dp).background(Color(0xF21B2730), RoundedCornerShape(22.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.title, fontSize = pt(18f), fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                Text("$idx / ${stops.size}", fontSize = pt(12f), fontWeight = FontWeight.SemiBold, color = w(0.5f))
            }
            s.lines.forEach { (k, v) -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(k, fontSize = pt(13f), fontWeight = FontWeight.Bold, color = CyanC); Text(v, fontSize = pt(14f), color = w(0.9f))
            } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("跳过", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = w(0.6f), modifier = Modifier.tap { OpsTour.skip(ctx) }.padding(8.dp))
                Spacer(Modifier.weight(1f))
                Text(if (idx >= stops.size) "完成" else "下一步", fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.background(CyanC.copy(alpha = 0.4f), CircleShape).tap { OpsTour.advance(ctx) }.padding(horizontal = 20.dp, vertical = 8.dp))
            }
        }
    }
}
