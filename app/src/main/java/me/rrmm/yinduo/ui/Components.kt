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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerUi

@Composable
fun Cover(url: String?, size: Int, corner: Int = 8) {
    AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp)).background(Pond.surface))
}

@Composable
fun PlatformChips(vm: AppViewModel) {
    val current by vm.platform.collectAsState()
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Platform.entries.filter { it != Platform.QISHUI }.forEach { p ->
            FilterChip(selected = current == p, onClick = { vm.switchPlatform(p) }, label = { Text(p.label) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pond.koi, selectedLabelColor = androidx.compose.ui.graphics.Color.Black))
        }
    }
}

@Composable
fun Header(text: String, sub: String? = null) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)) {
        Text(text, fontFamily = Pond.title, fontSize = 30.sp, color = Pond.ink)
        if (sub != null) Text(sub, color = Pond.mist, fontSize = 13.sp)
    }
}

@Composable
fun SongList(state: ListState, vm: AppViewModel, empty: String, header: @Composable () -> Unit = {}) {
    val ui by vm.player.ui.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { header() }
        when {
            state.loading -> item { Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator(color = Pond.koi) } }
            state.error != null -> item { Text(state.error, color = Pond.koi, modifier = Modifier.padding(20.dp)) }
            state.songs.isEmpty() -> item { Text(empty, color = Pond.mist, modifier = Modifier.padding(20.dp)) }
        }
        itemsIndexed(state.songs, key = { i, s -> "$i-${s.key}" }) { i, s ->
            SongRow(i, s, playing = ui.current?.key == s.key) { vm.player.playQueue(state.songs, i) }
        }
    }
}

@Composable
fun SongRow(index: Int, song: Song, playing: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Cover(song.cover, 48)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.name, color = if (playing) Pond.koi else Pond.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (song.vip) Text("VIP ", color = Pond.koi, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(listOf(song.artistText, song.album).filter { it.isNotEmpty() }.joinToString(" · "),
                    color = Pond.mist, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(fmt(song.durationMs), color = Pond.mist, fontSize = 12.sp)
    }
}

@Composable
fun MiniPlayer(ui: PlayerUi, onOpen: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit) {
    val s = ui.current ?: return
    Column(Modifier.fillMaxWidth().background(Pond.surface).clickable(onClick = onOpen)) {
        LinearProgressIndicator(
            progress = { if (ui.durationMs > 0) (ui.positionMs.toFloat() / ui.durationMs).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(2.dp), color = Pond.koi, trackColor = Pond.water)
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s.cover, 40, 6)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, color = Pond.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.artistText, color = Pond.mist, fontSize = 12.sp, maxLines = 1)
            }
            IconButton(onClick = onToggle) {
                Icon(if (ui.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "播放/暂停", tint = Pond.ink)
            }
            IconButton(onClick = onNext) { Icon(Icons.Filled.SkipNext, "下一首", tint = Pond.ink) }
        }
    }
}

fun fmt(ms: Long): String {
    if (ms <= 0) return "--:--"
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
