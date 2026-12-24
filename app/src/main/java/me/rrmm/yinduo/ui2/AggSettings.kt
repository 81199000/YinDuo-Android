package me.rrmm.yinduo.ui2

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.Textsms
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.ui.AppViewModel

/** iOS SettingsCategory：标题 / 图标 / 底色照抄 */
enum class SettingsCat(val title: String, val icon: ImageVector, val tint: Color) {
    PLAY("播放", Icons.Filled.PlayArrow, Color(0.98f, 0.36f, 0.42f)),
    LYRICS("歌词", Icons.Filled.Textsms, Color(0.62f, 0.42f, 1.0f)),
    POND("鱼池", Icons.Filled.WaterDrop, Color(0.12f, 0.74f, 0.86f)),
    STORAGE("储存空间", Icons.Filled.Dns, Color(0.55f, 0.58f, 0.64f)),
    NOTICES("通知", Icons.Filled.Notifications, Color(1.0f, 0.58f, 0.16f)),
    ABOUT("关于音多", Icons.Filled.Info, Color(0.24f, 0.78f, 0.48f)),
}

/** 设置 Tab 当前推进去的分类（iOS SettingsNav.category）；null = 设置首页。面板收起时清掉。 */
object SettingsNav { var category by mutableStateOf<SettingsCat?>(null) }

/** 设置项存 SharedPreferences（iOS @AppStorage 同名键） */
object YDPrefs {
    fun sp(c: Context) = c.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
    fun bool(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun str(c: Context, k: String, d: String) = sp(c).getString(k, d) ?: d
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
    const val COVER = "coverUnderwater"; const val TRANS = "lyricTrans"; const val THEME = "pondTheme"
    const val FISH = "pondFish"; const val QUALITY = "quality"; const val AUTOPLAY = "autoPlayOnLaunch"
}

/** iOS AggSettingsPage：「听歌」「其他」两组玻璃卡；点一行推进分类页（iOS 在面板里切到 PondPicker embedded） */
@Composable
fun AggSettingsPage(vm: AppViewModel, controller: PondController) {
    val ctx = LocalContext.current
    PanelBack(SettingsNav.category != null) { SettingsNav.category = null }
    SettingsNav.category?.let { c ->
        // 播放 / 歌词 / 鱼池在 iOS 是 Form（深色卡，面板 16 + 表单自带 16）；其余三页是玻璃卡
        val form = c == SettingsCat.PLAY || c == SettingsCat.LYRICS || c == SettingsCat.POND
        Column(Modifier.fillMaxSize()) {
            PushBackBar(c.title) { SettingsNav.category = null }
            androidx.compose.runtime.key(c) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (form) 32.dp else 16.dp).padding(top = if (c == SettingsCat.PLAY) 28.dp else if (form) 4.dp else 8.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (form) 14.dp else 18.dp)) { CategoryPage(c, vm, controller) }
            }
        }
        return
    }
    val open: (String) -> Unit = { SettingsNav.category = SettingsCat.valueOf(it) }
    var feedback by remember { mutableStateOf(false) }
    if (feedback) FeedbackHost { feedback = false }
    var cache by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { cache = withContext(Dispatchers.IO) { sizeText(dirSize(ctx.cacheDir)) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group("听歌") {
            Row(SettingsCat.PLAY, open = open); GlassDivider()
            Row(SettingsCat.LYRICS, open = open); GlassDivider()
            Row(SettingsCat.POND, open = open)
        }
        Group("其他") {
            Row(SettingsCat.STORAGE, cache, open); GlassDivider()
            val unread = me.rrmm.yinduo.service.YinDuoNotices.unread
            SettingsCell(SettingsCat.NOTICES.icon, SettingsCat.NOTICES.tint, SettingsCat.NOTICES.title,
                value = if (me.rrmm.yinduo.service.YinDuoNotices.items.isEmpty()) "暂无" else null, badge = unread) { open(SettingsCat.NOTICES.name) }
            GlassDivider()
            val fbs = me.rrmm.yinduo.service.Feedback.records
            SettingsCell(Icons.Filled.Feedback, Color(0.95f, 0.3f, 0.3f), "反馈", value = if (fbs.isEmpty()) null else "${fbs.size} 条", badge = fbs.count { it.unread }) { feedback = true }
            GlassDivider()
            val newer = me.rrmm.yinduo.service.YinDuoUpdate.hasUpdate
            SettingsCell(SettingsCat.ABOUT.icon, SettingsCat.ABOUT.tint, SettingsCat.ABOUT.title, value = if (newer) "有新版" else "v${appVersion(ctx)}", badge = if (newer) 1 else 0) { open(SettingsCat.ABOUT.name) }
        }
    }
}

@Composable
private fun Row(c: SettingsCat, value: String? = null, open: (String) -> Unit) = SettingsCell(c.icon, c.tint, c.title, value = value) { open(c.name) }

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(0.5f), modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp))) { content() }
    }
}

/** 分类页：iOS 是 Form（inset grouped）。这里用同款玻璃卡 + 开关行 + 脚注 */
@Composable
private fun CategoryPage(c: SettingsCat, vm: AppViewModel, controller: PondController) {
    val ctx = LocalContext.current
    when (c) {
        SettingsCat.PLAY -> {
            var auto by remember { mutableStateOf(YDPrefs.bool(ctx, YDPrefs.AUTOPLAY, true)) }
            // iOS PondPicker「切歌过渡」：开 = 默认档 2s，关 = 硬切（键 crossfadeMode，切歌时现读）
            var xf by remember { mutableStateOf(YDPrefs.sp(ctx).getInt(me.rrmm.yinduo.player.CrossfadeChoice.KEY,
                me.rrmm.yinduo.player.CrossfadeChoice.DEFAULT.raw) != me.rrmm.yinduo.player.CrossfadeChoice.OFF.raw) }
            Section(footer = if (auto) "上一首渐弱、下一首渐入。打开 App 时接着上次的歌自动播放。" else "上一首渐弱、下一首渐入。打开 App 只显示上次的歌，不自动出声，点播放再放。") {
                QueueEntryRow(vm); FormDivider(52f)
                Toggle("切歌过渡", xf) { xf = it
                    YDPrefs.sp(ctx).edit().putInt(me.rrmm.yinduo.player.CrossfadeChoice.KEY,
                        (if (it) me.rrmm.yinduo.player.CrossfadeChoice.DEFAULT else me.rrmm.yinduo.player.CrossfadeChoice.OFF).raw).apply()
                    android.util.Log.i("YinDuo", "切歌过渡=$it") }
                FormDivider()
                Toggle("打开时自动播放", auto) { auto = it; YDPrefs.setBool(ctx, YDPrefs.AUTOPLAY, it) }
            }
            // iOS PondPicker「自动切换其他平台播放」（@AppStorage autoBorrow）
            var borrow by remember { mutableStateOf(YDPrefs.bool(ctx, "autoBorrow", true)) }
            Section(footer = if (borrow) "本家没会员或放不了时，自动借别家的音源播放，胶囊上会注明。" else "只用歌曲所在平台的官方音源，放不了就跳过；想听别家的版本可以在换源面板里手动切。") {
                Toggle("自动切换其他平台播放", borrow) { borrow = it; YDPrefs.setBool(ctx, "autoBorrow", it); vm.repo.autoSwitch = it
                    android.util.Log.i("YinDuo", "自动切换其他平台播放=$it") }
            }
            var saver by remember { mutableStateOf(YDPrefs.bool(ctx, LiveSettings.SAVER, false)) }
            Section(footer = "鱼池和歌词动画降到 30 帧，关掉水声和跟着音乐起的波纹，只预取下一首。音质、音效不变。手机开了低电量模式时自动生效。") {
                Toggle("省电模式", saver) { saver = it; YDPrefs.setBool(ctx, LiveSettings.SAVER, it) }
            }
        }
        SettingsCat.LYRICS -> {
            var trans by remember { mutableStateOf(YDPrefs.bool(ctx, YDPrefs.TRANS, false)) }
            Section("鱼池歌词") {
                LyricPlace.entries.forEachIndexed { i, m ->
                    Choice(m.title, LiveSettings.place == m) { YDPrefs.setStr(ctx, LiveSettings.PLACE, m.raw) }
                    if (i < LyricPlace.entries.size - 1) FormDivider()
                }
            }
            Section { Toggle("显示翻译", trans) { trans = it; YDPrefs.setBool(ctx, YDPrefs.TRANS, it) } }
            var car by remember { mutableStateOf(YDPrefs.bool(ctx, "carLyrics", false)) }
            Section { Toggle("车载蓝牙歌词", car) { car = it; YDPrefs.setBool(ctx, "carLyrics", it) } }
            Section("歌词字体") {
                LyricFont.entries.forEachIndexed { i, f ->
                    val face = remember(f) { androidx.compose.ui.text.font.FontFamily(f.face(ctx)) }
                    Choice(f.title, LiveSettings.font == f, face) { YDPrefs.setStr(ctx, LiveSettings.FONT, f.id) }
                    if (i < LyricFont.entries.size - 1) FormDivider()
                }
            }
        }
        SettingsCat.POND -> {
            val bed = me.rrmm.yinduo.pond.PondBedStore
            var theme by remember { mutableStateOf(if (controller.themeID.startsWith(bed.CUSTOM)) bed.CUSTOM else controller.themeID) }
            var hasPhoto by remember { mutableStateOf(bed.bed(ctx) != null) }
            var saving by remember { mutableStateOf(false) }
            var wall by remember { mutableStateOf(false) }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { u ->
                if (u != null) { saving = true; scope.launch {
                    val ok = readPicked(ctx, u)?.let { withContext(Dispatchers.IO) { bed.save(ctx, it) } } ?: false
                    saving = false
                    if (ok) { hasPhoto = true; useCustomBed(ctx, controller); theme = bed.CUSTOM }
                    else android.widget.Toast.makeText(ctx, "图片读不出来，换一张试试", android.widget.Toast.LENGTH_SHORT).show()
                } }
            }
            if (wall) WallGallery(controller, { hasPhoto = true; theme = bed.CUSTOM; wall = false }) { wall = false }
            Section("池底主题") {
                controller.catalog.themes.forEachIndexed { i, t ->
                    Choice(t.name, theme == t.id) { theme = t.id; controller.setTheme(t.id); YDPrefs.setStr(ctx, YDPrefs.THEME, t.id) }
                    FormDivider()
                }
                if (hasPhoto) { Choice("自定义壁纸", theme == bed.CUSTOM) { theme = bed.CUSTOM; useCustomBed(ctx, controller) }; FormDivider() }
                IconRow(Icons.Outlined.PhotoLibrary, if (saving) "正在换池底…" else if (hasPhoto) "更换自定义壁纸" else "选择自定义壁纸") {
                    if (!saving) picker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                FormDivider(56f); IconRow(Icons.Outlined.GridView, "壁纸广场") { wall = true }
            }
            var cover by remember { mutableStateOf(YDPrefs.bool(ctx, YDPrefs.COVER, true)) }
            Section {
                Toggle("水底封面", cover) { cover = it; YDPrefs.setBool(ctx, YDPrefs.COVER, it) }; FormDivider()
                Toggle("水声", LiveSettings.sfx) { YDPrefs.setBool(ctx, me.rrmm.yinduo.pond.PondSfx.KEY, it) }; FormDivider()
                Toggle("跟着音乐起波纹", LiveSettings.beat) { YDPrefs.setBool(ctx, me.rrmm.yinduo.pond.PondBeat.KEY, it) }
            }
            var fish by remember { mutableStateOf(controller.fishIDs.toSet()) }
            Section("池中的鱼") {
                controller.catalog.fish.forEachIndexed { i, sp ->
                    Toggle(sp.name, sp.id in fish, { FishThumb(sp) }) { on ->
                        fish = if (on) fish + sp.id else fish - sp.id
                        YDPrefs.setStr(ctx, YDPrefs.FISH, fish.joinToString(",")); controller.setFish(fish.toList())
                    }
                    if (i < controller.catalog.fish.size - 1) FormDivider()
                }
            }
        }
        SettingsCat.STORAGE -> StoragePage()
        SettingsCat.NOTICES -> NoticesPage()
        SettingsCat.ABOUT -> AboutPage { OpsTour.requestReplay() }
    }
}

/** 储存空间（照 iOS StorageSettingsPage）：占用总览 · 缓存上限 · 清理缓存（二次确认）。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun StoragePage() {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var usage by remember { mutableStateOf<me.rrmm.yinduo.player.CacheLimit.Usage?>(null) }
    var limitMB by remember { mutableStateOf(me.rrmm.yinduo.player.CacheLimit.storedMB(ctx)) }
    var clearing by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() { usage = withContext(Dispatchers.IO) { me.rrmm.yinduo.player.CacheLimit.usage(ctx) } }
    LaunchedEffect(Unit) { refresh() }
    // 总览
    Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val u = usage
        if (u == null) {
            Box(Modifier.fillMaxWidth().padding(vertical = 30.dp), Alignment.Center) { Text("正在统计", fontSize = pt(14f), color = w(0.6f)) }
        } else {
            val total = maxOf(u.cache + u.downloads + u.app, 1L)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(sizeText(u.cache + u.downloads + u.app), fontSize = pt(30f), fontWeight = FontWeight.Bold, color = Color.White)
                Text(u.free?.let { "共占用 · 手机还剩 ${sizeText(it)}" } ?: "共占用", fontSize = pt(12f), color = w(0.5f))
            }
            // iOS：整条裁成胶囊，中间各段是直角
            Row(Modifier.fillMaxWidth().heightIn(min = 10.dp, max = 10.dp).graphicsLayer { shape = RoundedCornerShape(5.dp); clip = true },
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (u.cache > 0) Box(Modifier.weight(maxOf(0.02f, u.cache.toFloat() / total)).fillMaxSize().background(Color(0xFFFF9F0A)))
                if (u.downloads > 0) Box(Modifier.weight(maxOf(0.02f, u.downloads.toFloat() / total)).fillMaxSize().background(CyanC))
                if (u.app > 0) Box(Modifier.weight(maxOf(0.02f, u.app.toFloat() / total)).fillMaxSize().background(w(0.35f)))
            }
            Column {
                UsageLine(Color(0xFFFF9F0A), "缓存", u.cache, if (limitMB > 0) "上限 ${me.rrmm.yinduo.player.CacheLimit.title(limitMB)}" else null)
                if (u.downloads > 0) UsageLine(CyanC, "下载的歌", u.downloads, null)
                UsageLine(w(0.35f), "App 本身", u.app, null)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("缓存上限", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(0.5f), modifier = Modifier.padding(start = 6.dp))
        Row(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp)).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mb in me.rrmm.yinduo.player.CacheLimit.OPTIONS) {
                val on = limitMB == mb
                Box(Modifier.weight(1f).heightIn(min = 36.dp).background(Color.White.copy(alpha = if (on) 0.18f else 0.05f), RoundedCornerShape(11.dp))
                    .tap {
                        limitMB = mb; me.rrmm.yinduo.player.CacheLimit.setStoredMB(ctx, mb)
                        scope.launch { me.rrmm.yinduo.player.CacheLimit.enforce(ctx); refresh() }
                    }, Alignment.Center) {
                    Text(me.rrmm.yinduo.player.CacheLimit.title(mb), fontSize = pt(13f), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = Color.White.copy(alpha = if (on) 1f else 0.6f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
        Text("缓存合计超过上限时，自动从最久没听的开始清；下载的歌不算缓存，不会被清。", fontSize = pt(12f), lineHeight = pt(16f), color = w(0.45f), modifier = Modifier.padding(horizontal = 8.dp))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val enabled = !clearing && (usage?.cache ?: 0L) > 0
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).background(Color(0xFFFF3B30).copy(alpha = if (enabled) 0.75f else 0.35f), RoundedCornerShape(16.dp))
            .tap { if (enabled) confirming = true }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Delete, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(if (clearing) "正在清理…" else "清理缓存", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        done?.let { Text(it, fontSize = pt(12f), color = Color(0xFF30D158)) }
    }
    if (confirming) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("清理缓存？") },
        text = { Text("清掉封面、歌词、秒开缓存和临时文件，下次播放会重新加载；下载的歌保留。") },
        confirmButton = { androidx.compose.material3.TextButton({
            confirming = false
            scope.launch {
                clearing = true; done = null
                val before = usage?.cache ?: 0L
                me.rrmm.yinduo.player.CacheLimit.clearAll(ctx); me.rrmm.yinduo.player.WarmCache.clearAll(); refresh()
                clearing = false
                done = "已清理 ${sizeText(maxOf(0L, before - (usage?.cache ?: 0L)))}"
            }
        }) { Text("清理缓存", color = Color(0xFFFF453A)) } },
        dismissButton = { androidx.compose.material3.TextButton({ confirming = false }) { Text("取消") } },
    )
}

@Composable
private fun UsageLine(c: Color, title: String, v: Long, note: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(8.dp).background(c, androidx.compose.foundation.shape.CircleShape))
        Text(title, fontSize = pt(14f), color = Color.White)
        if (note != null) Text(note, fontSize = pt(11f), color = w(0.4f))
        Spacer(Modifier.weight(1f))
        Text(sizeText(v), fontSize = pt(14f), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = w(0.7f))
    }
}

/** iOS 深色 Form 的卡片底色 */
private val FormCard = Color(0xFF1C1C1E)

@Composable
private fun FormDivider(start: Float = 16f) = Box(Modifier.fillMaxWidth().padding(start = start.dp, end = 16.dp).heightIn(min = 1.dp, max = 1.dp).background(w(0.123f)))

@Composable
private fun IconRow(icon: ImageVector, title: String, run: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap(run).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp)); Spacer(Modifier.size(16.dp))
        Text(title, fontSize = pt(17f), color = Color.White)
    }
}

/** 鱼的长相（iOS FishThumb）：池子里那张俯视图，头一律朝右，56×26。 */
@Composable
private fun FishThumb(sp: me.rrmm.yinduo.pond.FishSpecies) {
    val ctx = LocalContext.current
    val img by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, sp.id) {
        value = withContext(Dispatchers.IO) { runCatching {
            val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
            ctx.assets.open(sp.spritePath).use { android.graphics.BitmapFactory.decodeStream(it, null, o) }?.asImageBitmap()
        }.getOrNull() }
    }
    Box(Modifier.size(56.dp, 26.dp)) {
        img?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize().graphicsLayer { scaleX = if (sp.headRight) 1f else -1f }) }
    }
}

@Composable
private fun Section(header: String? = null, footer: String? = null, content: @Composable () -> Unit) {
    // iOS Form：没脚注的两节隔 35，有脚注的从脚注算起隔 22 左右（外层已有 14）
    Column(Modifier.padding(bottom = if (footer == null) 21.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (header != null) Text(header, fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(start = 16.dp))
        Column(Modifier.fillMaxWidth().background(FormCard, RoundedCornerShape(26.dp))) { content() }
        if (footer != null) Text(footer, fontSize = pt(13f), lineHeight = pt(18f), color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

/** iOS 26 的开关：轨道 63×28，滑块是 38×24 的胶囊。 */
@Composable
internal fun IosSwitch(on: Boolean, modifier: Modifier = Modifier, tint: Color = Color(0xFF30D158), enabled: Boolean = true, set: (Boolean) -> Unit) {
    val x by androidx.compose.animation.core.animateDpAsState(if (on) 23.dp else 2.dp, label = "switch")
    val track by androidx.compose.animation.animateColorAsState(if (on) tint else w(0.26f), label = "track")
    Box(modifier.size(63.dp, 28.dp).graphicsLayer { alpha = if (enabled) 1f else 0.5f }.background(track, RoundedCornerShape(14.dp))
        .toggleable(on, remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = set),
        contentAlignment = Alignment.CenterStart) {
        Box(Modifier.graphicsLayer { translationX = x.toPx() }.size(38.dp, 24.dp).background(Color.White, RoundedCornerShape(12.dp)))
    }
}

@Composable
private fun Toggle(title: String, on: Boolean, extra: (@Composable () -> Unit)? = null, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = pt(17f), color = Color.White)
        if (extra != null) { Spacer(Modifier.size(10.dp)); extra() }
        Spacer(Modifier.weight(1f))
        IosSwitch(on, set = set)
    }
}

@Composable
private fun Choice(title: String, on: Boolean, face: androidx.compose.ui.text.font.FontFamily? = null, pick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap(pick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = pt(if (face != null) 20f else 17f), fontFamily = face, color = Color.White, modifier = Modifier.weight(1f))
        if (on) Icon(Icons.Filled.Check, null, tint = Color(0xFF0A84FF), modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun Info(k: String, v: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, fontSize = pt(15f), color = Color.White); Spacer(Modifier.weight(1f))
        Text(v, fontSize = pt(15f), color = w(0.55f))
    }
}

@Composable
private fun Action(t: String, c: Color, run: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 46.dp).tap(run).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        Text(t, fontSize = pt(16f), color = c)
    }
}

private fun dirSize(f: java.io.File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf { dirSize(it) } ?: 0
private fun sizeText(b: Long): String = me.rrmm.yinduo.data.ByteText.file(b)
private fun appVersion(c: Context) = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
@Suppress("unused") private val keepBg = Modifier.background(Color.Transparent)
