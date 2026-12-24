package me.rrmm.yinduo.ui2

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.pond.PondBedStore
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.service.WallApi
import me.rrmm.yinduo.service.WallItem

private val Ink = Color(0.035f, 0.06f, 0.10f)
private val Pink = Color(1f, 0.35f, 0.5f)

/** 盖住整屏（含状态栏、刘海区）的弹窗。 */
@Composable
fun FullDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val win = (androidx.compose.ui.platform.LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { win?.apply {
            setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.rgb(9, 15, 26)))
            // 弹窗默认避开刘海区，顶上会露出一条鱼池
            if (android.os.Build.VERSION.SDK_INT >= 28) attributes = attributes.apply {
                layoutInDisplayCutoutMode = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        } }
        content()
    }
}

suspend fun readPicked(c: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
}

/** 换上刚存好的自定义池底，并记住选择。 */
fun useCustomBed(c: Context, controller: PondController) {
    PondBedStore.apply(c, PondBedStore.CUSTOM, controller); YDPrefs.setStr(c, YDPrefs.THEME, PondBedStore.CUSTOM)
}

@Composable
private fun Bar(title: String, left: String, onLeft: () -> Unit, right: String? = null, onRight: () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp)) {
        Text(left, fontSize = pt(16f), color = CyanC, modifier = Modifier.align(Alignment.CenterStart).tap(onLeft).padding(vertical = 10.dp))
        Text(title, fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).widthIn(max = 220.dp))
        if (right != null) Text(right, fontSize = pt(16f), color = CyanC, modifier = Modifier.align(Alignment.CenterEnd).tap(onRight).padding(vertical = 10.dp))
    }
}

/** 壁纸广场（iOS WallGallery）：最新 / 下载榜 / 点赞榜；点开大图可点赞、设为池底、举报；右上角上架。 */
@Composable
fun WallGallery(controller: PondController, onApplied: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val api = remember { WallApi(ctx.applicationContext) }
    var sort by remember { mutableStateOf("new") }
    var items by remember { mutableStateOf<List<WallItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<WallItem?>(null) }
    var upload by remember { mutableStateOf(false) }
    LaunchedEffect(sort, round) {
        loading = true
        try { items = api.list(sort); error = null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "加载失败：${e.message}" }
        loading = false
    }
    FullDialog({ if (upload) upload = false else if (open != null) open = null else onClose() }) {
        Box(Modifier.fillMaxSize().background(Ink).safeDrawingPadding()) {
            val o = open
            if (upload) WallUpload(api, { upload = false }) { upload = false; sort = "new"; round++ }
            else if (o != null) WallDetail(o, api, controller, { n -> open = n; items = items.map { if (it.id == n.id) n else it } }, onApplied) { open = null }
            else Column {
                Bar("壁纸广场", "关闭", onClose, "上架") { upload = true }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(w(0.08f), RoundedCornerShape(10.dp)).padding(3.dp)) {
                    listOf("new" to "最新", "downloads" to "下载榜", "likes" to "点赞榜").forEach { (k, t) ->
                        Box(Modifier.weight(1f).height(32.dp).background(if (sort == k) w(0.22f) else Color.Transparent, RoundedCornerShape(8.dp)).tap { sort = k }, contentAlignment = Alignment.Center) {
                            Text(t, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }
                val e = error
                if (e != null) Text("$e，点这里重试", fontSize = pt(14f), color = Color(1f, 0.45f, 0.45f), modifier = Modifier.tap { round++ }.padding(24.dp))
                else if (items.isEmpty() && !loading) Text("还没有人上架壁纸", fontSize = pt(14f), color = w(0.55f), modifier = Modifier.padding(24.dp))
                if (loading && items.isEmpty()) Box(Modifier.fillMaxWidth().padding(60.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = CyanC) }
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(items, key = { _, x -> x.id }) { i, x -> Cell(x, if (sort == "new") null else i + 1) { open = x } }
                }
            }
        }
    }
}

@Composable
private fun Cell(x: WallItem, rank: Int?, onTap: () -> Unit) {
    Column(Modifier.tap(onTap), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4).clip(RoundedCornerShape(12.dp)).background(w(0.06f))) {
            AsyncImage(WallApi.url(x.thumb), x.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (rank != null && rank <= 3) Box(Modifier.padding(6.dp).size(22.dp).background(Color(0xFFFF9F0A), CircleShape), contentAlignment = Alignment.Center) {
                Text("$rank", fontSize = pt(12f), fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        Text(x.name, fontSize = pt(14f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text((if (x.liked) "♥ " else "♡ ") + x.likes, fontSize = pt(12f), color = if (x.liked) Pink else w(0.55f))
            Text("↓ ${x.downloads}", fontSize = pt(12f), color = w(0.55f))
        }
    }
}

@Composable
private fun WallDetail(x: WallItem, api: WallApi, controller: PondController, onChange: (WallItem) -> Unit, onApplied: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf(false) }
    fun run(fail: String, block: suspend () -> Unit) { if (!busy) { busy = true; scope.launch {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { msg = "$fail：${e.message}" } finally { busy = false }
    } } }
    fun report() { ask = false; run("举报没发出去") { api.report(x.id); msg = "已举报，我们会尽快处理" } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Bar(x.name, "返回", onClose, "举报") { ask = true }
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            AsyncImage(WallApi.url(x.img), x.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Text((if (x.liked) "♥ " else "♡ ") + x.likes, fontSize = pt(20f), color = if (x.liked) Pink else Color.White,
                modifier = Modifier.tap { run("点赞失败") { val (l, n) = api.like(x.id); onChange(x.copy(liked = l, likes = n)) } })
            Text("↓ ${x.downloads}", fontSize = pt(20f), color = w(0.55f))
        }
        Box(Modifier.padding(16.dp).fillMaxWidth().height(48.dp).background(if (busy) w(0.2f) else CyanC, RoundedCornerShape(14.dp)).tap {
            run("没换成") {
                val d = api.image(x.img)
                if (!withContext(Dispatchers.IO) { PondBedStore.save(ctx, d) }) throw WallApi.Failure("图片读不出来")
                useCustomBed(ctx, controller)
                api.countDownload(x.id)?.let { onChange(x.copy(downloads = it)) }
                onApplied()
            }
        }, contentAlignment = Alignment.Center) { Text(if (busy) "请稍等…" else "设为池底", fontSize = pt(16f), fontWeight = FontWeight.Bold, color = if (busy) Color.White else Color.Black) }
        msg?.let { Text(it, fontSize = pt(13f), color = w(0.6f), modifier = Modifier.padding(bottom = 14.dp)) }
    }
    if (ask) AlertDialog({ ask = false }, title = { Text("举报这张壁纸？") },
        text = { Column { TextButton(::report) { Text("色情 / 暴力 / 违规内容") }; TextButton(::report) { Text("广告 / 侵权") } } },
        confirmButton = {}, dismissButton = { TextButton({ ask = false }) { Text("取消") } })
}

/** 上架：默认当前的自定义壁纸，也可以从相册另选。 */
@Composable
private fun WallUpload(api: WallApi, onClose: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var jpg by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (jpg == null) jpg = withContext(Dispatchers.IO) { runCatching { PondBedStore.bed(ctx)?.readBytes() }.getOrNull() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) scope.launch {
        val d = readPicked(ctx, u)?.let { withContext(Dispatchers.Default) { PondBedStore.shrink(it) } }
        if (d == null) msg = "图片读不出来，换一张试试" else { jpg = d; msg = null }
    } }
    val img = remember(jpg) { jpg?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    Column(Modifier.fillMaxSize()) {
        Bar("上架壁纸", "取消", onClose)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (img != null) Image(img, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp))
            Text(if (img == null) "从相册选一张" else "换一张", fontSize = pt(16f), color = CyanC,
                modifier = Modifier.tap { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.padding(vertical = 8.dp))
            Box(Modifier.fillMaxWidth().background(w(0.08f), RoundedCornerShape(12.dp)).padding(14.dp)) {
                if (name.isEmpty()) Text("给壁纸起个名字", fontSize = pt(16f), color = w(0.4f))
                BasicTextField(name, { name = it.take(30) }, singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = pt(16f)), cursorBrush = SolidColor(CyanC), modifier = Modifier.fillMaxWidth())
            }
            val ok = jpg != null && !busy
            Box(Modifier.fillMaxWidth().height(48.dp).background(if (ok) CyanC else w(0.2f), RoundedCornerShape(14.dp)).tap {
                val j = jpg
                if (j != null && !busy) { busy = true; msg = null; scope.launch {
                    try { api.upload(name.trim().ifEmpty { "未命名" }, j); onDone() }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { msg = e.message ?: "上架失败" } finally { busy = false }
                } }
            }, contentAlignment = Alignment.Center) { Text(if (busy) "正在上架…" else "上架到壁纸广场", fontSize = pt(16f), fontWeight = FontWeight.Bold, color = if (ok) Color.Black else w(0.6f)) }
            Text("上架后所有音多用户都能看到。", fontSize = pt(12f), color = w(0.45f))
            msg?.let { Text(it, fontSize = pt(13f), color = Color(1f, 0.45f, 0.45f)) }
        }
    }
}
