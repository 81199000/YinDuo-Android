package me.rrmm.yinduo.ui2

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.Downloads

// 下载界面（iOS AggDownload.swift）：行尾徽标、来源说明、歌单多选下载、「我的 › 已下载」。

/** 行尾小图标：已下载 = 实心箭头（青）；下载中 = 空心（iOS DownloadBadge）。 */
@Composable
fun DownloadBadge(song: Song) {
    @Suppress("UNUSED_VARIABLE") val v = Downloads.version
    when {
        Downloads.isDownloaded(song) -> Icon(Icons.Filled.ArrowCircleDown, "已下载", tint = CyanC.copy(alpha = 0.9f), modifier = Modifier.size(14.dp))
        Downloads.isPending(song) -> Icon(Icons.Filled.Downloading, "下载中", tint = w(0.55f), modifier = Modifier.size(14.dp))
    }
}

/** 列表行下面一行小字：「该平台加密，已改用QQ」/「无可用源」（iOS DownloadNoteLine）。 */
@Composable
fun DownloadNoteLine(song: Song) {
    @Suppress("UNUSED_VARIABLE") val v = Downloads.version
    val done = Downloads.item(song)?.note
    val failed = Downloads.tasks.firstOrNull { it.key == song.key && it.failed }?.error
    val n = done ?: failed ?: return
    if (n.isEmpty()) return
    Text(n, fontSize = pt(11f), color = if (failed != null || n == "无可用源") OrangeC else w(0.5f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

/** 歌单详情「下载」进入的多选模式（iOS AggDownloadSelect）：全选 / 反选、已选 N 首 + 预计大小，确认后批量入队。 */
@Composable
fun DownloadSelect(songs: List<Song>, picked: Set<String>, setPicked: (Set<String>) -> Unit, listId: String, listName: String, done: (Int) -> Unit) {
    val quality = Downloads.quality
    val chosen = songs.filter { it.key in picked }
    val bytes = chosen.sumOf { Downloads.estimatedBytes(it.durationMs, quality) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val all = picked.size == songs.size
            Text(if (all) "全不选" else "全选", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = CyanC,
                modifier = Modifier.semantics { contentDescription = "downloadPickAll" }.tap { setPicked(if (all) emptySet() else songs.map { it.key }.toSet()) })
            Text("反选", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = CyanC,
                modifier = Modifier.semantics { contentDescription = "downloadInvert" }.tap { setPicked(songs.map { it.key }.toSet() - picked) })
            Spacer(Modifier.weight(1f))
            Text("取消", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = w(0.7f), modifier = Modifier.tap { done(0) })
        }
        Box(Modifier.fillMaxWidth().height(44.dp).glassIn(CircleShape, CyanC.copy(alpha = if (chosen.isEmpty()) 0.1f else 0.45f))
            .semantics { contentDescription = "downloadConfirm" }
            .tap { if (chosen.isNotEmpty()) done(Downloads.enqueue(chosen, "list:$listId", listName, quality)) },
            contentAlignment = Alignment.Center) {
            Text(if (chosen.isEmpty()) "选择要下载的歌" else "下载已选 ${chosen.size} 首 · 约 ${Downloads.sizeText(bytes)}",
                fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

/** 多选模式下的一行：勾选圈 + 歌曲行。 */
@Composable
fun DownloadPickRow(song: Song, on: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().tap(toggle).semantics { contentDescription = "pick ${song.name}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(if (on) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (on) CyanC else w(0.4f), modifier = Modifier.size(22.dp))
        Box(Modifier.weight(1f)) { ListSongRow(song, null, false, onTap = toggle) }
    }
}

/** 「我的 › 已下载」（iOS AggDownloadsPage）：进行中（进度、暂停 / 继续 / 取消）、已下载（按歌单分组、删除、占用）、默认下载音质。 */
@Composable
fun AggDownloadsPage(playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = Downloads.version
    var confirmClear by remember { mutableStateOf(false) }
    val tasks = Downloads.tasks.toList()
    val groups = Downloads.groups
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            // 默认下载音质（iOS 设置里的下载音质上限，这里就近放一排）
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("下载音质", fontSize = pt(13f), color = w(0.6f), modifier = Modifier.padding(end = 4.dp))
                for (q in Downloads.qualities) GlassChip(Downloads.qualityName(q), Downloads.quality == q, CyanC.copy(alpha = 0.45f)) { Downloads.setQuality(q) }
            }
        }
        item {
            val running = tasks.any { !it.paused && !it.failed }
            SectionHeader("进行中 ${tasks.size}", if (tasks.isEmpty()) null else if (running) "全部暂停" else "全部继续",
                onAction = { if (running) Downloads.pauseAll() else Downloads.resumeAll() })
        }
        if (tasks.isEmpty()) item { Footnote("没有正在下载的歌", Modifier.padding(vertical = 6.dp)) }
        items(tasks, key = { "t:" + it.key }) { t -> TaskRow(t) }
        item {
            SectionHeader("已下载 ${Downloads.downloadedCount} 首 · ${Downloads.sizeText(Downloads.totalBytes)}",
                if (Downloads.downloadedCount == 0) null else "全部删除", onAction = { confirmClear = true })
        }
        if (Downloads.downloadedCount == 0) item {
            Footnote("还没有下载的歌。在歌单里点「下载」多选，或长按一首歌选「下载」。", Modifier.padding(vertical = 6.dp))
        }
        for (g in groups) {
            item(key = "g:" + g.id) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(g.name, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    Text("${g.items.size} 首 · ${Downloads.sizeText(g.bytes)}", fontSize = pt(12f), color = w(0.5f))
                    Spacer(Modifier.weight(1f))
                    Text("播放", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC,
                        modifier = Modifier.semantics { contentDescription = "downloadGroupPlay ${g.name}" }.tap { onPlay(g.items.map { it.song }, 0, g.name) })
                }
            }
            items(g.items, key = { "d:" + g.id + it.song.key }) { item ->
                val list = g.items.map { it.song }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        ListSongRow(item.song, null, item.song.key == playingKey) { onPlay(list, list.indexOfFirst { it.key == item.song.key }.coerceAtLeast(0), g.name) }
                        Text(listOf(Downloads.qualityName(item.quality), item.format.uppercase(), Downloads.sizeText(item.bytes), item.note)
                            .filter { it.isNotEmpty() && it != "—" }.joinToString(" · "),
                            fontSize = pt(11f), color = w(0.5f), modifier = Modifier.padding(start = 58.dp, bottom = 4.dp))
                    }
                    Icon(Icons.Outlined.Delete, "删除下载 ${item.song.name}", tint = w(0.6f),
                        modifier = Modifier.size(34.dp).padding(9.dp).tap { Downloads.delete(setOf(item.song.key)) })
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("删除全部下载？") },
        confirmButton = { TextButton({ confirmClear = false; Downloads.deleteAll() }) {
            Text("删除 ${Downloads.downloadedCount} 首（${Downloads.sizeText(Downloads.totalBytes)}）", color = RedC) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("取消") } })
}

@Composable
private fun TaskRow(t: Downloads.Task) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(t.song.name, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (t.expected > 0 && !t.failed) LinearProgressIndicator({ (t.received.toFloat() / t.expected).coerceIn(0f, 1f) },
                Modifier.fillMaxWidth().height(3.dp), color = CyanC, trackColor = w(0.15f))
            Text(if (t.expected > 0 && !t.failed) "${t.status} · ${Downloads.sizeText(t.received)} / ${Downloads.sizeText(t.expected)}" else (t.error ?: t.status),
                fontSize = pt(11f), color = if (t.failed) OrangeC else w(0.55f), maxLines = 2)
        }
        Box(Modifier.size(34.dp).glassIn(CircleShape).tap { if (t.canResume) Downloads.resume(t.key) else Downloads.pause(t.key) }, contentAlignment = Alignment.Center) {
            Icon(if (t.canResume) (if (t.failed) Icons.Filled.Refresh else Icons.Filled.PlayArrow) else Icons.Filled.Pause, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        Box(Modifier.size(34.dp).glassIn(CircleShape).tap { Downloads.cancel(t.key) }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Close, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}
