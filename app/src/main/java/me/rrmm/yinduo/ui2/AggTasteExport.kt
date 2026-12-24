package me.rrmm.yinduo.ui2

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.TasteSync
import me.rrmm.yinduo.model.Song
import java.io.File
import java.util.Date

/** 能导出的一项（iOS TasteExportItem）：扫描时只记名字和数量，勾上了才拉歌。count = 0 表示点开才知道。 */
class TasteExportItem(val id: String, val group: String, val platform: String, val name: String, val count: Int, val fetch: suspend () -> List<Song>)

sealed interface TasteExportPhase {
    data object Idle : TasteExportPhase
    data object Scanning : TasteExportPhase
    data object Choosing : TasteExportPhase
    data class Working(val name: String, val i: Int, val n: Int) : TasteExportPhase
    data class Ready(val lists: Int, val songs: Int) : TasteExportPhase
    data class Saved(val lists: Int, val songs: Int, val place: String) : TasteExportPhase
    data class Failed(val message: String) : TasteExportPhase
}

/**
 * iOS AggTasteExporter：扫描「我的 / 融合 / 各平台推荐 / 排行榜」→ 勾选 → 逐项取歌 → 写 JSON。
 * 文件只含歌名、歌手、专辑，不含任何登录凭据。自动存一份到「下载/音多」（iOS 是「文件 › 我的 iPhone › 音多」），
 * 想放别处走系统「另存为」（iOS fileExporter），也能直接分享。
 */
class TasteExporter(
    private val ctx: Context, private val repo: MusicRepository, private val agg: AggState,
    private val today: TodayState, private val shelves: TodayShelves, private val explore: ExploreState,
    private val scope: CoroutineScope, private val nickname: (String) -> String?,
) {
    var phase by mutableStateOf<TasteExportPhase>(TasteExportPhase.Idle); private set
    var items by mutableStateOf<List<TasteExportItem>>(emptyList()); private set
    var picked by mutableStateOf<Set<String>>(emptySet())
    var fileName by mutableStateOf<String?>(null); private set
    /** 自动存的那份：位置描述 + 可分享的 content:// 地址（老系统没有就只在 App 目录里） */
    var autoPlace by mutableStateOf(""); private set
    var autoUri by mutableStateOf<Uri?>(null); private set
    var saveError by mutableStateOf<String?>(null)
    private var bytes: ByteArray? = null
    private var job: Job? = null

    suspend fun scan() {
        phase = TasteExportPhase.Scanning
        val ps = agg.platforms
        shelves.sync(ps); explore.sync(ps)
        today.load(false); shelves.load(false)
        val lists = coroutineScope {
            ps.map { p -> p to async { withTimeoutOrNull(20_000) { runCatching { repo.playlists(agg.platformOf(p)) }.getOrNull() }.orEmpty() } }
                .associate { (p, d) -> p to d.await() }
        }
        withTimeoutOrNull(25_000) { snapshotFlow { ps.none { today.loading[it] == true || shelves.loading[it] == true } }.first { it } }
        explore.loadHot()
        withTimeoutOrNull(25_000) { snapshotFlow { !explore.hotLoading }.first { it } }
        runCatching { withTimeoutOrNull(20_000) { agg.refreshCollections(false) } }

        val out = ArrayList<TasteExportItem>(); val seen = HashSet<String>()
        fun add(id: String, group: String, platform: String, name: String, count: Int, fetch: suspend () -> List<Song>) {
            if (seen.add(id)) out += TasteExportItem(id, group, platform, name, count, fetch)
        }
        // 我的：喜欢 / 自建歌单 / 收藏的歌单 / 收藏专辑
        for (p in ps) {
            val pn = PlatformBrand.coreName(p); val l = lists[p].orEmpty(); if (l.isEmpty()) continue
            val liked = l.first()
            add("liked:${liked.id}", "我的喜欢", p, "$pn · 我喜欢的音乐", liked.trackCount) { repo.playlistSongs(liked) }
            val me = nickname(p)
            for (x in l.drop(1)) {
                if (x.creator == null || me == null || x.creator == me) add("created:${x.id}", "我的歌单", p, "$pn · ${x.name}", x.trackCount) { repo.playlistSongs(x) }
                else add("collected:${x.id}", "我的歌单", p, "$pn · ${x.name}（收藏）", x.trackCount) { repo.playlistSongs(x) }
            }
        }
        for (c in agg.albums) { val a = c.shown; add("album:${a.id}", "收藏专辑", a.platform.tag, "${a.name} - ${a.artist}", a.size) { repo.albumSongs(a) } }
        // 融合推荐：融合日推、热歌合榜
        today.merged.takeIf { it.isNotEmpty() }?.let { s -> add("fusion:daily", "融合推荐", "", "融合日推（各家每日推荐合并）", s.size) { s } }
        explore.hot.map { it.song }.takeIf { it.isNotEmpty() }?.let { s -> add("fusion:hot", "融合推荐", "", "热歌合榜（各家热歌榜去重）", s.size) { s } }
        // 各平台推荐：每家日推、私人雷达、货架里的歌曲和歌单
        for (p in ps) {
            val pn = PlatformBrand.coreName(p)
            today.daily[p]?.takeIf { it.isNotEmpty() }?.let { s -> add("daily:$p", "各平台推荐", p, "$pn · ${PlatformBrand.dailyTitle(p)}", s.size) { s } }
            val b = shelves.blocks[p] ?: continue
            for (l in b.radars) add("radar:${l.id}", "各平台推荐", p, "$pn · ${l.name}", 0) { shelves.songs(l) }
            for (sh in b.shelves) {
                if (sh.songs.isNotEmpty()) { val s = sh.songs; add("shelf:$p:${sh.title}", "各平台推荐", p, "$pn · ${sh.title}", s.size) { s } }
                for (l in sh.lists) add("pl:${l.id}", "各平台推荐", p, "$pn · ${l.name}", 0) { shelves.songs(l) }
            }
        }
        // 排行榜：各家官方榜
        for (p in ps.sorted()) for (ch in shelves.blocks[p]?.charts.orEmpty())
            add("chart:${ch.id}", "排行榜", p, "${PlatformBrand.coreName(p)} · ${ch.name}", 0) { shelves.songs(ch, 200) }
        items = out; picked = emptySet()
        android.util.Log.i("YinDuo", "导出扫描 共${out.size}项 " + out.groupBy { it.group }.map { "${it.key}=${it.value.size}" }.joinToString(" "))
        phase = if (out.isEmpty()) TasteExportPhase.Failed("没读到可导的内容：先登录至少一个平台") else TasteExportPhase.Choosing
    }

    fun run() {
        val chosen = items.filter { it.id in picked }
        if (chosen.isEmpty()) return
        job?.cancel()
        job = scope.launch {
            val lists = ArrayList<TasteSync.TasteList>(); var total = 0
            for ((i, it) in chosen.withIndex()) {
                if (!isActive) return@launch
                phase = TasteExportPhase.Working(it.name, i, chosen.size)
                val songs = withTimeoutOrNull(45_000) { runCatching { it.fetch() }.getOrNull() }
                if (!isActive) return@launch
                if (songs.isNullOrEmpty()) { android.util.Log.i("YinDuo", "导出 ${it.id} 没取到歌"); continue }
                val rows = songs.map { s -> TasteSync.TasteSong(s.name, s.artistText, s.album) }
                lists += TasteSync.TasteList(it.id, it.name, rows, it.group, it.platform); total += rows.size
            }
            if (lists.isEmpty()) { phase = TasteExportPhase.Failed("勾的这些都没取到歌，可能是平台暂时没响应，稍后再试"); return@launch }
            val now = Date()
            val name = TasteSync.fileName(TasteSync.sourceLabel(chosen.map { c -> if (c.platform.isEmpty()) "融合" else PlatformBrand.coreName(c.platform) }), now)
            val data = TasteSync.encode(lists, "音多", now).toByteArray()
            try {
                autoSave(name, data)
            } catch (e: Exception) { phase = TasteExportPhase.Failed(e.message ?: "写文件失败"); return@launch }
            bytes = data; fileName = name; saveError = null
            android.util.Log.i("YinDuo", "导出歌单 份=${lists.size} 首=$total 文件=$name 大小=${data.size} 自动存=$autoPlace")
            phase = TasteExportPhase.Ready(lists.size, total)
        }
    }

    /** 自动存一份：Android 10+ 进公共「下载/音多」（不用权限），老系统放 App 自己的外部目录。 */
    private fun autoSave(name: String, data: ByteArray) {
        File(ctx.cacheDir, "taste").apply { mkdirs() }.resolve(name).writeBytes(data)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cr = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/音多")
            }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("下载目录写不进去")
            cr.openOutputStream(uri)?.use { it.write(data) } ?: throw IllegalStateException("下载目录写不进去")
            autoUri = uri; autoPlace = "下载 › 音多"
        } else {
            val dir = File(ctx.getExternalFilesDir(null), "音多").apply { mkdirs() }
            dir.resolve(name).writeBytes(data)
            autoUri = null; autoPlace = "Android › data › 音多"
        }
    }

    /** 系统「另存为」选好了位置：写进去，真的写成功才标成已保存（iOS markSaved）。 */
    fun saveTo(uri: Uri) {
        val data = bytes ?: return
        val ok = runCatching { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data) } != null }.getOrDefault(false)
        if (!ok) { saveError = "没存成功：写不进这个位置"; return }
        saveError = null
        val place = describe(uri)
        android.util.Log.i("YinDuo", "导出另存 位置=$place")
        when (val p = phase) {
            is TasteExportPhase.Ready -> phase = TasteExportPhase.Saved(p.lists, p.songs, place)
            is TasteExportPhase.Saved -> phase = TasteExportPhase.Saved(p.lists, p.songs, place)
            else -> {}
        }
    }

    /** 把系统返回的地址翻成人能看懂的位置（iOS describe）。 */
    private fun describe(uri: Uri): String {
        val shown = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: fileName.orEmpty()
        val seg = uri.lastPathSegment.orEmpty()
        val path = seg.substringAfter(':', "")
        val dir = when {
            path.contains('/') -> path.substringBeforeLast('/').replace("/", " › ").replace("Download", "下载")
            uri.authority == "com.android.providers.downloads.documents" -> "下载"
            uri.authority == "com.android.externalstorage.documents" -> "手机存储"
            uri.authority.orEmpty().contains("google") -> "Google 云端硬盘"
            else -> runCatching { ctx.packageManager.resolveContentProvider(uri.authority ?: "", 0)?.loadLabel(ctx.packageManager)?.toString() }.getOrNull()
        }
        return if (dir.isNullOrEmpty()) shown else "$dir › $shown"
    }

    fun share() {
        val u = autoUri ?: return
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "发送歌单文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun cancel() { job?.cancel(); if (phase is TasteExportPhase.Working) phase = TasteExportPhase.Choosing }
    fun backToChoose() { phase = TasteExportPhase.Choosing }
    /** iOS 每次开 sheet 都是新的 exporter：这里留着扫描结果，但上次失败 / 已导完的回到重扫。 */
    fun resetIfDone() { if (phase is TasteExportPhase.Failed || phase is TasteExportPhase.Saved || phase is TasteExportPhase.Ready) { phase = TasteExportPhase.Idle; picked = emptySet() } }
}

/** 我的页入口行（iOS AggTasteExportRow）。 */
@Composable
fun AggTasteExportRow(onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).glassIn(RoundedCornerShape(20.dp)).tap(onOpen).semantics { contentDescription = "tasteSyncButton" }
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.UploadFile, null, tint = CyanC, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("导出歌单给池音", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("勾选要带走的：我的歌单、融合推荐、各平台推荐、排行榜（只有歌名歌手）", fontSize = pt(12f), color = w(0.55f), maxLines = 2)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = w(0.35f), modifier = Modifier.size(16.dp))
    }
}

private class ExportBucket(val id: String, val title: String, val subtitle: String, val icon: ImageVector, val tint: Color, val items: List<TasteExportItem>)

private val BucketTints = listOf(CyanC, PinkC, OrangeC, Color(0xFF30D158), PurpleC, Color(0xFFFFD60A), Color(0xFF63E6E2), Color(0xFF5E5CE6))

/** iOS AggTasteExportSheet：顶栏（标题 / 返回 + 关闭）→ ①选内容 ②取歌 ③保存文件 → 按阶段换内容。 */
@Composable
fun AggTasteExportPage(ex: TasteExporter, onClose: () -> Unit) {
    var open by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u -> if (u != null) ex.saveTo(u) }
    LaunchedEffect(Unit) { if (ex.phase == TasteExportPhase.Idle) ex.scan() }
    BackHandler {
        if (open != null && ex.phase == TasteExportPhase.Choosing) open = null else { ex.cancel(); onClose() }
    }
    val phase = ex.phase
    val buckets = run {
        val out = ArrayList<ExportBucket>()
        val fusion = ex.items.filter { it.platform.isEmpty() }
        if (fusion.isNotEmpty()) out += ExportBucket("fusion", "融合", "各家合并：融合日推、热歌合榜", Icons.Filled.AutoAwesome, CyanC, fusion)
        ex.items.map { it.platform }.filter { it.isNotEmpty() }.distinct().forEachIndexed { i, p ->
            val rows = ex.items.filter { it.platform == p }
            out += ExportBucket(p, PlatformBrand.coreName(p), "${rows.size} 项可选", Icons.Filled.LibraryMusic, BucketTints[(i + 1) % BucketTints.size], rows)
        }
        out
    }
    Column(Modifier.fillMaxSize()) {
        // 顶栏
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (open != null && phase == TasteExportPhase.Choosing) {
                    Row(Modifier.tap { open = null }.semantics { contentDescription = "exportBack" }, verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = CyanC, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(4.dp))
                        Text("返回", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = CyanC)
                    }
                } else Text("导出歌单给池音", fontSize = pt(18f), fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.weight(1f))
                Text(if (phase is TasteExportPhase.Saved) "完成" else "关闭", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = w(0.7f),
                    modifier = Modifier.tap { ex.cancel(); onClose() }.semantics { contentDescription = "exportClose" })
            }
            val cur = when (phase) { is TasteExportPhase.Working -> 2; is TasteExportPhase.Ready, is TasteExportPhase.Saved -> 3; else -> 1 }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("选内容", "取歌", "保存文件").forEachIndexed { i, t ->
                    val on = i + 1 <= cur
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(18.dp).background(if (on) CyanC else w(0.12f), CircleShape), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", fontSize = pt(11f), fontWeight = FontWeight.Bold, color = if (on) Color.Black else w(0.5f))
                        }
                        Text(t, fontSize = pt(12f), fontWeight = if (i + 1 == cur) FontWeight.Bold else FontWeight.Normal, color = if (on) Color.White else w(0.4f))
                    }
                    if (i < 2) Box(Modifier.weight(1f).height(2.dp).background(w(if (i + 1 < cur) 0.5f else 0.12f), RoundedCornerShape(1.dp)))
                }
            }
        }
        when (phase) {
            TasteExportPhase.Idle, TasteExportPhase.Scanning -> Center {
                CircularProgressIndicator(Modifier.size(34.dp), color = Color.White, strokeWidth = 2.5.dp)
                Text("正在整理能导出的内容…", fontSize = pt(14f), color = w(0.6f))
            }
            TasteExportPhase.Choosing -> {
                val b = buckets.firstOrNull { it.id == open }
                Box(Modifier.weight(1f)) { if (b != null) BucketDetail(ex, b) else BucketHome(ex, buckets) { open = it } }
                Footer(ex)
            }
            is TasteExportPhase.Working -> Center {
                LinearProgressIndicator(progress = { phase.i.toFloat() / maxOf(phase.n, 1) }, modifier = Modifier.width(220.dp), color = CyanC, trackColor = w(0.15f))
                Text("正在取歌 ${phase.i + 1} / ${phase.n}", fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
                Text(phase.name, fontSize = pt(13f), color = w(0.55f), maxLines = 2, textAlign = TextAlign.Center)
                BigButton("取消", Icons.Filled.Close, false, "exportCancel") { ex.cancel() }
            }
            is TasteExportPhase.Ready -> Center {
                Icon(Icons.Filled.UploadFile, null, tint = OrangeC, modifier = Modifier.size(46.dp))
                Text("还差最后一步：保存文件", fontSize = pt(19f), fontWeight = FontWeight.Bold, color = Color.White)
                Text("已整理好 ${phase.lists} 份、${phase.songs} 首。\n已自动存一份到「${ex.autoPlace}」：\n${ex.fileName.orEmpty()}\n想放到网盘等别处，点下面选位置。",
                    fontSize = pt(13f), color = w(0.6f), textAlign = TextAlign.Center)
                BigButton("选择保存位置", Icons.Filled.CreateNewFolder, true, "exportSaveAs") { ex.fileName?.let { save.launch(it) } }
                ex.saveError?.let { Text(it, fontSize = pt(12.5f), color = Color(0xFFFF453A)) }
                Text("重新选择内容", fontSize = pt(14f), color = w(0.55f), modifier = Modifier.tap { ex.backToChoose() }.semantics { contentDescription = "exportRechoose" })
            }
            is TasteExportPhase.Saved -> Center {
                Icon(Icons.Filled.Verified, null, tint = Color(0xFF30D158), modifier = Modifier.size(46.dp))
                Text("已保存", fontSize = pt(19f), fontWeight = FontWeight.Bold, color = Color.White)
                Text("${phase.lists} 份 · ${phase.songs} 首\n存在：${phase.place}\n另有一份在「${ex.autoPlace}」。\n到池音「设置 → 导入音多歌单」选这个文件。",
                    fontSize = pt(13f), color = w(0.6f), textAlign = TextAlign.Center)
                BigButton("再存到别处", Icons.Filled.CreateNewFolder, false, "exportSaveAgain") { ex.fileName?.let { save.launch(it) } }
                if (ex.autoUri != null) Row(Modifier.tap { ex.share() }.semantics { contentDescription = "exportShare" }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.Share, null, tint = CyanC, modifier = Modifier.size(16.dp))
                    Text("用分享发送（微信、蓝牙等）", fontSize = pt(13.5f), color = CyanC)
                }
                Text("继续导别的", fontSize = pt(14f), color = w(0.55f), modifier = Modifier.tap { ex.backToChoose() }.semantics { contentDescription = "exportMore" })
            }
            is TasteExportPhase.Failed -> {
                val sc = rememberCoroutineScope()
                Center {
                    Icon(Icons.Filled.Warning, null, tint = OrangeC, modifier = Modifier.size(40.dp))
                    Text(phase.message, fontSize = pt(14f), color = w(0.75f), textAlign = TextAlign.Center)
                    BigButton("重试", Icons.Filled.Refresh, true, "exportRetry") { sc.launch { ex.scan() } }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Center(content: @Composable () -> Unit) {
    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 30.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) { content() }
}

@Composable
private fun BigButton(t: String, icon: ImageVector, filled: Boolean, id: String, onTap: () -> Unit) {
    Row(Modifier.background(if (filled) CyanC else w(0.1f), RoundedCornerShape(50)).tap(onTap).semantics { contentDescription = id }
        .padding(horizontal = 28.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = if (filled) Color.Black else Color.White, modifier = Modifier.size(18.dp))
        Text(t, fontSize = pt(17f), fontWeight = FontWeight.Bold, color = if (filled) Color.Black else Color.White)
    }
}

/** 第一层：大类卡片（融合置顶） */
@Composable
private fun BucketHome(ex: TasteExporter, buckets: List<ExportBucket>, onOpen: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("点进去选要导的歌单。融合是各家合并后的推荐，最值得先看。", fontSize = pt(12.5f), color = w(0.5f), modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) }
        items(buckets, key = { it.id }) { b ->
            val n = b.items.count { it.id in ex.picked }
            val big = b.id == "fusion"
            val shape = RoundedCornerShape(20.dp)
            Row(Modifier.fillMaxWidth().background(w(if (big) 0.10f else 0.06f), shape).border(1.dp, if (big) b.tint.copy(alpha = 0.5f) else w(0.06f), shape)
                .tap { onOpen(b.id) }.semantics { contentDescription = "exportBucket ${b.id}" }
                .padding(horizontal = 14.dp, vertical = if (big) 16.dp else 13.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(if (big) 48.dp else 42.dp).background(b.tint, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    Icon(b.icon, null, tint = Color.Black, modifier = Modifier.size(if (big) 22.dp else 18.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(b.title, fontSize = pt(if (big) 18f else 16f), fontWeight = FontWeight.Bold, color = Color.White)
                    Text(b.subtitle, fontSize = pt(12f), color = w(0.5f))
                }
                if (n > 0) Text("已选 $n", fontSize = pt(12f), fontWeight = FontWeight.Bold, color = Color.Black,
                    modifier = Modifier.background(CyanC, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp))
                Icon(Icons.Filled.ChevronRight, null, tint = w(0.3f), modifier = Modifier.size(16.dp))
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

/** 第二层：某一类里按分组列出，可整类 / 整组全选 */
@Composable
private fun BucketDetail(ex: TasteExporter, b: ExportBucket) {
    val groups = b.items.groupBy { it.group }.toList().sortedBy { TasteSync.groupRank(it.first) }
    val ids = b.items.map { it.id }.toSet(); val all = ex.picked.containsAll(ids)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(b.title, fontSize = pt(22f), fontWeight = FontWeight.Bold, color = Color.White); Spacer(Modifier.weight(1f))
            Text(if (all) "取消全选" else "全选这一类", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC,
                modifier = Modifier.tap { ex.picked = if (all) ex.picked - ids else ex.picked + ids }.semantics { contentDescription = "exportPickBucket" })
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for ((g, rows) in groups) item(key = g) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val gids = rows.map { it.id }.toSet(); val gall = ex.picked.containsAll(gids)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(g, fontSize = pt(13f), fontWeight = FontWeight.Bold, color = w(0.55f)); Spacer(Modifier.weight(1f))
                        Text(if (gall) "取消" else "全选", fontSize = pt(12f), color = CyanC,
                            modifier = Modifier.tap { ex.picked = if (gall) ex.picked - gids else ex.picked + gids }.semantics { contentDescription = "exportPickGroup $g" })
                    }
                    Column(Modifier.fillMaxWidth().background(w(0.06f), RoundedCornerShape(18.dp))) {
                        rows.forEachIndexed { i, it ->
                            val on = it.id in ex.picked
                            // 平台页里不重复写「网易云 · 」前缀
                            val t = if (b.id != "fusion") it.name.split(" · ").drop(1).joinToString(" · ") else it.name
                            Row(Modifier.fillMaxWidth().tap { ex.picked = if (on) ex.picked - it.id else ex.picked + it.id }.semantics { contentDescription = "exportItem ${it.id}" }
                                .padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(if (on) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (on) CyanC else w(0.25f), modifier = Modifier.size(21.dp))
                                Text(t.ifEmpty { it.name }, fontSize = pt(14.5f), color = Color.White, maxLines = 2, modifier = Modifier.weight(1f))
                                if (it.count > 0) Text("${it.count} 首", fontSize = pt(12f), color = w(0.4f))
                            }
                            if (i < rows.size - 1) Box(Modifier.fillMaxWidth().padding(start = 46.dp).height(0.5.dp).background(w(0.06f)))
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

/** 底部：已选几项 + 开始导出 */
@Composable
private fun Footer(ex: TasteExporter) {
    val none = ex.picked.isEmpty()
    Column(Modifier.fillMaxWidth().background(w(0.05f))) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(w(0.08f)))
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (none) "还没选内容" else "已选 ${ex.picked.size} 项", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.White)
                Text(if (none) "点上面的类别进去勾选" else "下一步：取歌并生成文件", fontSize = pt(11.5f), color = w(0.5f))
            }
            Row(Modifier.background(if (none) w(0.1f) else CyanC, RoundedCornerShape(50)).tap { if (!none) ex.run() }.semantics { contentDescription = "exportStart" }
                .padding(horizontal = 24.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("开始导出", fontSize = pt(16f), fontWeight = FontWeight.Bold, color = if (none) w(0.35f) else Color.Black)
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = if (none) w(0.35f) else Color.Black, modifier = Modifier.size(16.dp))
            }
        }
    }
}
