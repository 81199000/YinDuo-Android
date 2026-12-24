package me.rrmm.yinduo.ui2

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** iOS AggTodayModule：今天页的七个模块。 */
enum class TodayModule(val title: String, val icon: ImageVector, val tint: Color) {
    DAILY("融合日推", Icons.Filled.WbSunny, Color(0xFF30B0C7)),
    LISTENING("听歌模式", Icons.Filled.GraphicEq, Color(0xFF00C7BE)),
    PLAYLISTS("为你推荐歌单", Icons.Filled.Layers, Color(0xFF5856D6)),
    MODES("模式探索", Icons.Filled.Sensors, Color(0xFFAF52DE)),
    HOT("热歌合榜", Icons.Filled.LocalFireDepartment, Color(0xFFFF9500)),
    CHARTS("各家榜单", Icons.Filled.FormatListNumbered, Color(0xFFFF2D55)),
    SONGS("新歌热播", Icons.Filled.AutoAwesome, Color(0xFF32ADE6)),
}

/** iOS AggTodayTiles：内屏把各模块收成三列同高卡片，点一张在那一行下面整宽展开，再点收起。 */
@Composable
fun AggTodayTiles(modules: List<TodayModule>, subtitle: (TodayModule) -> String, covers: (TodayModule) -> List<String>, content: @Composable (TodayModule) -> Unit) {
    var openName by rememberSaveable { mutableStateOf<String?>(null) }
    val open = modules.firstOrNull { it.name == openName }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for (row in modules.chunked(3)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (m in row) TodayTile(m, open == m, subtitle(m), covers(m), Modifier.weight(1f)) { openName = if (open == m) null else m.name }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            val here = open?.takeIf { it in row }
            // 收起动画期间还得画着刚才那块
            var last by remember(row) { mutableStateOf(here) }
            SideEffect { if (here != null) last = here }
            AnimatedVisibility(here != null,
                enter = expandVertically(spring(0.86f, 224f), Alignment.Top) + fadeIn(initialAlpha = 0.35f),
                exit = shrinkVertically(spring(0.86f, 224f), Alignment.Top) + fadeOut()) {
                (here ?: last)?.let { m ->
                    Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().background(w(0.05f), RoundedCornerShape(22.dp)).padding(16.dp)
                        .semantics { contentDescription = "todayOpen_${m.name.lowercase()}" }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(m.icon, null, tint = m.tint, modifier = Modifier.size(18.dp))
                            Text(m.title, fontSize = pt(16f), fontWeight = FontWeight.ExtraBold, color = Color.White, modifier = Modifier.weight(1f))
                            Row(Modifier.tap { openName = null }, verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.ExpandLess, null, tint = CyanC, modifier = Modifier.size(16.dp))
                                Text("收起", fontSize = pt(12.5f), fontWeight = FontWeight.SemiBold, color = CyanC)
                            }
                        }
                        content(m)
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayTile(m: TodayModule, on: Boolean, subtitle: String, covers: List<String>, modifier: Modifier, onTap: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(modifier.height(150.dp).clip(shape).glassIn(shape, m.tint.copy(alpha = if (on) 0.40f else 0.24f)).tap(onTap)
        .semantics { contentDescription = "todayTile_${m.name.lowercase()}" }) {
        if (covers.isEmpty()) Icon(m.icon, null, tint = m.tint.copy(alpha = 0.35f), modifier = Modifier.align(Alignment.TopEnd).padding(18.dp).size(56.dp))
        else Row(Modifier.align(Alignment.TopEnd).wrapContentWidth(Alignment.End, unbounded = true)
            .graphicsLayer { rotationZ = -10f; translationX = 26.dp.toPx(); translationY = 4.dp.toPx(); alpha = 0.85f },
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (u in covers.take(5)) CoverThumb(u, 62f, round = false, corner = 12f)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(m.icon, null, tint = m.tint, modifier = Modifier.size(16.dp))
                Text(m.title, fontSize = pt(17f), fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Icon(if (on) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = w(0.6f), modifier = Modifier.size(15.dp))
            }
            Text(subtitle, fontSize = pt(11.5f), color = w(0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (on) Box(Modifier.fillMaxSize().border(1.5.dp, m.tint.copy(alpha = 0.7f), shape))
    }
}
