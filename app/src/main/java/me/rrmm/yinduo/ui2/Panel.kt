package me.rrmm.yinduo.ui2

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.tv.LocalTv
import me.rrmm.yinduo.tv.tvRing
import me.rrmm.yinduo.model.Song

/** iOS PanelTab（顺序与文字照抄） */
enum class PanelTab(val title: String) { TODAY("今天"), SEARCH("搜索"), ARTIST("歌手"), MINE("我的"), SETTINGS("设置") }

private val Cyan = Color(0xFF64D2FF)   // SwiftUI .cyan（深色模式 systemCyan）

/** iOS LiquidGlassMod 在玻璃里面（insideGlass）时的降级：白 0.10 填充 + 白 0.22 描边 0.6 */
private fun Modifier.insideGlass(shape: androidx.compose.ui.graphics.Shape) =
    this.background(Color.White.copy(alpha = 0.10f), shape).border(0.6.dp, Color.White.copy(alpha = 0.22f), shape)

internal fun Modifier.tap(onTap: () -> Unit) = composed {
    // 电视上用遥控器选，选中要看得见
    val base = if (LocalTv.current) tvRing() else this
    base.clickable(remember { MutableInteractionSource() }, null, onClick = onTap)
}

/** 聚合版面板（iOS YinDuoPanelContent.aggregate）：页面主体 → 分隔线 → 底部 TabStrip */
@Composable
fun MusicPanelAggregate(
    tab: PanelTab, onTab: (PanelTab) -> Unit,
    today: @Composable () -> Unit,
    mine: @Composable () -> Unit, search: @Composable () -> Unit,
    artist: @Composable () -> Unit = {}, settings: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (tab) {
                PanelTab.TODAY -> today()
                PanelTab.SEARCH -> search()
                PanelTab.MINE -> mine()
                PanelTab.ARTIST -> artist()
                PanelTab.SETTINGS -> settings()
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(0.5.dp).background(Color.White.copy(alpha = 0.12f + 0.08f)))
        // 设置分类页、歌单广场 / 排行榜盖住底部 tab（iOS 整层推进来，只留分隔线）
        val pushed = (tab == PanelTab.SETTINGS && SettingsNav.category != null) || (tab == PanelTab.TODAY && ExploreNav.stack.isNotEmpty())
        if (!pushed) Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
            TabStrip(tab, onTab, Modifier.widthIn(max = 440.dp).fillMaxWidth())
        }
    }
}

@Composable
fun TabStrip(tab: PanelTab, onTab: (PanelTab) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.insideGlass(CircleShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (t in PanelTab.entries) {
            val sel = t == tab
            Box(Modifier.weight(1f).height(36.dp)
                .then(if (sel) Modifier.background(Color.White.copy(alpha = 0.18f), CircleShape) else Modifier)
                .tap { onTab(t) }, contentAlignment = Alignment.Center) {
                Text(t.title, fontSize = pt(15f), fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                    color = if (sel) Color.White else Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

/** iOS AggScopeTabs */
@Composable
fun AggScopeTabs(scope: String, platforms: List<String>, select: (String) -> Unit) {
    Row(Modifier.padding(bottom = 6.dp).fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        ScopeButton(scope.isEmpty(), Color.White, { select("") }) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                StackIcon(if (scope.isEmpty()) Color.White else Color.White.copy(alpha = 0.6f))
                Text("音多", fontSize = pt(14f), fontWeight = if (scope.isEmpty()) FontWeight.Bold else FontWeight.Medium,
                    color = if (scope.isEmpty()) Color.White else Color.White.copy(alpha = 0.6f))
            }
        }
        for (p in platforms) ScopeButton(scope == p, PlatformBrand.color(p), { select(p) }) {
            // iOS AggPlatformLabel：8×8 品牌色圆点 + 14pt 名字
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(PlatformBrand.color(p), CircleShape))
                Text(PlatformBrand.short(p), fontSize = pt(14f), fontWeight = if (scope == p) FontWeight.Bold else FontWeight.Medium,
                    color = if (scope == p) Color.White else Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun ScopeButton(selected: Boolean, line: Color, onTap: () -> Unit, label: @Composable () -> Unit) {
    // iOS：label.padding(.vertical, 6).overlay(alignment: .bottom) { Capsule 高 2.5，offset y 4 }
    Box(Modifier.tap(onTap).padding(vertical = 6.dp).drawWithContent {
        drawContent()
        if (selected) {
            val h = 2.5.dp.toPx()
            val y = size.height + 6.dp.toPx() + 4.dp.toPx() - h
            drawRoundRect(line, Offset(0f, y), Size(size.width, h), androidx.compose.ui.geometry.CornerRadius(h / 2))
        }
    }) { label() }
}

/** 下划线跟标签同宽：Box 里 matchParentSize 的等价写法 */
@Composable private fun Modifier.fillMaxWidthOf(): Modifier = this.then(Modifier.fillMaxWidth())

/** SF square.stack.3d.up.fill（11pt bold）：三层叠起的菱形 */
@Composable
private fun StackIcon(color: Color) {
    Canvas(Modifier.size(12.dp, 12.dp)) {
        val w = size.width; val h = size.height
        fun layer(y: Float, fill: Boolean) {
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(w / 2, y); lineTo(w, y + h * 0.22f); lineTo(w / 2, y + h * 0.44f); lineTo(0f, y + h * 0.22f); close()
            }
            if (fill) drawPath(p, color) else drawPath(p, color, style = Stroke(h * 0.11f))
        }
        layer(h * 0.50f, false); layer(h * 0.30f, false); layer(h * 0.05f, true)
    }
}

/** iOS AggLoginHint */
@Composable
fun AggLoginHint(go: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        QrViewfinder(Modifier.size(40.dp))
        Text("先登录任一音乐平台", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White)
        Text("汽水 / 网易云 / QQ / 酷狗 / 波点，登录哪家聚合哪家", fontSize = pt(13f), color = Color.White.copy(alpha = 0.6f))
        // .borderedProminent + .tint(.cyan)：胶囊、白字 17pt（regular）
        Box(Modifier.background(Cyan, CircleShape).tap(go).padding(horizontal = 14.dp, vertical = 7.dp)) {
            Text("去「我的」登录", fontSize = pt(17f), color = Color.White)
        }
    }
}

/** SF qrcode.viewfinder：四角取景框 + 中间二维码 */
@Composable
private fun QrViewfinder(modifier: Modifier) {
    Canvas(modifier) {
        val s = size.width; val sw = s * 0.075f; val c = Cyan
        val L = s * 0.27f; val r = s * 0.1f
        for ((x, y, dx, dy) in listOf(Quad(sw, sw, 1f, 1f), Quad(s - sw, sw, -1f, 1f), Quad(sw, s - sw, 1f, -1f), Quad(s - sw, s - sw, -1f, -1f))) {
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(x, y + dy * L); lineTo(x, y + dy * r); quadraticTo(x, y, x + dx * r, y); lineTo(x + dx * L, y)
            }
            drawPath(p, c, style = Stroke(sw, cap = StrokeCap.Round))
        }
        val q = s * 0.3f; val cell = (s - 2 * q) / 7f
        fun finder(cx: Float, cy: Float) {
            drawRect(c, Offset(cx, cy), Size(cell * 3, cell * 3), style = Stroke(cell * 0.7f))
            drawRect(c, Offset(cx + cell, cy + cell), Size(cell, cell))
        }
        finder(q, q); finder(q + cell * 4, q); finder(q, q + cell * 4)
        for ((i, j) in listOf(5 to 5, 6 to 6, 4 to 6, 6 to 4)) drawRect(c, Offset(q + cell * i, q + cell * j), Size(cell * 0.9f, cell * 0.9f))
    }
}
private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)


