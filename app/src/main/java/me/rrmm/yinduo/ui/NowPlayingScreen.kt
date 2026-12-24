package me.rrmm.yinduo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.lyric.LyricParser

@Composable
fun NowPlayingScreen(vm: AppViewModel, onClose: () -> Unit) {
    val ui by vm.player.ui.collectAsState()
    val song = ui.current ?: return
    var showLyrics by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(Pond.deep).clickable(enabled = false) {}) {
        // 封面模糊铺底（安卓 12+ 才有真模糊，低版本只是放大的封面加暗层）
        AsyncImage(song.cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(60.dp))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Pond.deep.copy(.55f), Pond.deep.copy(.92f)))))
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, "收起", tint = Pond.ink) }
                Spacer(Modifier.weight(1f))
                Text(if (showLyrics) "封面" else "歌词", color = Pond.mist, modifier = Modifier.clickable { showLyrics = !showLyrics }.padding(16.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (showLyrics && ui.lyrics.isNotEmpty()) LyricsView(ui.lyrics, ui.positionMs) { vm.player.seekTo(it) }
                else Box(Modifier.fillMaxSize(), Alignment.Center) { Cover(song.cover, 300, 16) }
            }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(song.name, color = Pond.ink, fontSize = 22.sp, fontFamily = Pond.title, maxLines = 1)
                Text(song.artistText + (ui.quality?.let { "  ·  $it" } ?: "") + (if (ui.trial) "  ·  试听" else ""),
                    color = Pond.mist, fontSize = 13.sp, maxLines = 1)
                var drag by remember { mutableStateOf<Float?>(null) }
                val frac = if (ui.durationMs > 0) ui.positionMs.toFloat() / ui.durationMs else 0f
                Slider(value = drag ?: frac.coerceIn(0f, 1f), onValueChange = { drag = it },
                    onValueChangeFinished = { drag?.let { vm.player.seekTo((it * ui.durationMs).toLong()) }; drag = null },
                    colors = SliderDefaults.colors(thumbColor = Pond.koi, activeTrackColor = Pond.koi, inactiveTrackColor = Pond.surface))
                Row { Text(fmt(ui.positionMs), color = Pond.mist, fontSize = 11.sp); Spacer(Modifier.weight(1f)); Text(fmt(ui.durationMs), color = Pond.mist, fontSize = 11.sp) }
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = vm.player::previous) { Icon(Icons.Filled.SkipPrevious, "上一首", tint = Pond.ink, modifier = Modifier.size(36.dp)) }
                    IconButton(onClick = vm.player::toggle, modifier = Modifier.size(72.dp).background(Pond.koi, androidx.compose.foundation.shape.CircleShape)) {
                        Icon(if (ui.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "播放/暂停", tint = Color.Black, modifier = Modifier.size(40.dp))
                    }
                    IconButton(onClick = vm.player::next) { Icon(Icons.Filled.SkipNext, "下一首", tint = Pond.ink, modifier = Modifier.size(36.dp)) }
                }
            }
        }
    }
}

/** 歌词：当前行居中放大；有逐字时间的行按字染色（金鱼橙 → 白）。点任一行跳过去。 */
@Composable
private fun LyricsView(lines: List<LyricLine>, posMs: Long, onSeek: (Long) -> Unit) {
    val state = rememberLazyListState()
    val cur = LyricParser.indexAt(lines, posMs)
    LaunchedEffect(cur) { if (cur >= 0) state.animateScrollToItem(cur, scrollOffset = -320) }
    LazyColumn(state = state, contentPadding = PaddingValues(vertical = 200.dp), modifier = Modifier.fillMaxSize()) {
        itemsIndexed(lines) { i, line ->
            val active = i == cur
            Column(Modifier.fillMaxWidth().clickable { onSeek(line.startMs) }.padding(horizontal = 28.dp, vertical = 10.dp)) {
                val size = if (active) 24.sp else 18.sp
                if (active && line.words.isNotEmpty()) {
                    Text(buildAnnotatedString {
                        for (w in line.words) {
                            val done = posMs >= w.startMs + w.durMs
                            val on = posMs >= w.startMs
                            withStyle(SpanStyle(color = when { done -> Pond.koi; on -> Pond.koi.copy(alpha = .75f); else -> Pond.ink.copy(.55f) })) { append(w.text) }
                        }
                    }, fontSize = size, fontFamily = Pond.brush, textAlign = TextAlign.Start)
                } else {
                    Text(line.text, fontSize = size, fontFamily = Pond.brush,
                        color = if (active) Pond.koi else Pond.ink.copy(alpha = .45f))
                }
                line.translation?.let { Text(it, fontSize = 13.sp, color = Pond.mist.copy(if (active) 1f else .5f)) }
            }
        }
        item { Spacer(Modifier.height(1.dp)) }
    }
}
