package me.rrmm.yinduo.ui2

import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.service.Feedback
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 从果多安卓移植，配色换成音多。
// 问题反馈三页：写反馈 / 我的反馈 / 反馈详情（+ 补充说明）。排法、文案照 iOS FCFeedback.swift。

private val statusTint = mapOf(
    "received" to GD.text2, "working" to GD.settingBlue, "cannot_reproduce" to GD.settingOrange,
    "fixed" to GD.settingGreen, "closed" to GD.text3,
)

private fun stageTint(s: String): Color = when (s) {
    "investigating" -> GD.settingBlue
    "merge_pending" -> Color(0xFFBF5AF2)
    "merged", "released" -> GD.settingGreen
    "no_fix" -> GD.settingOrange
    "closed" -> GD.text3
    else -> GD.text2
}

/** 音多配色（iOS FCFeedbackApp）：墨蓝底 + 青色主色。 */
private object GD {
    val bg = Color(0.035f, 0.06f, 0.10f); val surface = Color.White.copy(alpha = 0.07f); val surfaceHigh = Color.White.copy(alpha = 0.12f)
    val accent = Color(0.39f, 0.82f, 1f); val text = Color.White; val text2 = Color.White.copy(alpha = 0.6f); val text3 = Color.White.copy(alpha = 0.38f)
    val onMedia = Color.White; val onAccent = Color.Black; val scrim = Color.Black.copy(alpha = 0.6f); val tileOff = Color.White; val toggleOn = Color(0xFF34C759)
    val settingBlue = Color(0xFF0A84FF); val settingOrange = Color(0xFFFF9F0A); val settingGreen = Color(0xFF30D158)
}

/** 反馈里的小导航：栈里放 new / mine / 反馈编号。 */
private class FbNav(val stack: androidx.compose.runtime.snapshots.SnapshotStateList<String>, val close: () -> Unit) {
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else close() }
    private fun go(r: String) { stack.remove(r); stack.add(r) }
    /** 提交完去「我的反馈」：先进去再拿掉写反馈页，栈不会空（空了整页就关了）。 */
    fun sent() { go("mine"); stack.remove("new") }
    fun feedback() = go("new"); fun myFeedback() = go("mine"); fun feedbackDetail(id: String) = go(id)
}

/** 设置里点「反馈」弹的全屏页：有记录先看记录，没有直接写新的（同 iOS）。 */
@Composable
fun FeedbackHost(onClose: () -> Unit) {
    val nav = remember { Feedback.load(); FbNav(androidx.compose.runtime.mutableStateListOf(if (Feedback.records.isEmpty()) "new" else "mine"), onClose) }
    FullDialog({ nav.back() }) {
        when (val top = nav.stack.last()) {
            "new" -> FeedbackScreen(nav)
            "mine" -> MyFeedbackScreen(nav)
            else -> FeedbackDetailScreen(top, nav)
        }
    }
}

// ------------------------------------------------------------------ 写反馈

@Composable
private fun FeedbackScreen(nav: FbNav) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val openedAt = remember { System.currentTimeMillis() }
    val draft = remember { Feedback.Draft() }
    var kind by remember { mutableStateOf("Bug") }
    var text by remember { mutableStateOf("") }
    var device by remember { mutableStateOf(Feedback.device) }
    var system by remember { mutableStateOf(Feedback.system) }
    var attachLog by remember { mutableStateOf(true) }
    var logBytes by remember { mutableStateOf<Int?>(null) }
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<Feedback.Record?>(null) }
    val trimmed = text.trim()
    val canSend = trimmed.length >= 4 && !sending

    LaunchedEffect(Unit) {
        Log.i("YinDuo", "ui 打开反馈页")
        logBytes = withContext(Dispatchers.IO) { Feedback.logSize() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Feedback.MAX_SHOTS + 1)) { uris: List<Uri> ->
        if (uris.isNotEmpty()) draft.add(context, uris)
    }

    fun submit() {
        focus.clearFocus()
        sending = true; progress = null; error = null
        scope.launch {
            val kindApi = when (kind) { "Bug" -> "bug"; "建议" -> "建议"; else -> "其他" }
            val dev = device.trim(); val sys = system.trim()
            val form = Feedback.Form().apply {
                field("source", "app"); field("project", Feedback.PROJECT); field("kind", kindApi); field("text", trimmed)
                field("device", dev); field("system", sys); field("version", Feedback.appVersion)
                // 服务端拿它防机器人（打开页面 3 秒内提交的丢弃）
                field("t", openedAt.toString())
            }
            Log.i("YinDuo", "ui 反馈 提交 图${draft.shots.size} 视频${draft.video?.second ?: 0} 日志${if (attachLog) 1 else 0}")
            try {
                Feedback.attach(context, form, draft)
                val log = if (attachLog) withContext(Dispatchers.IO) { Feedback.logTail() } else null
                if (log != null) form.file("log", "log.txt", "text/plain", log)
                val r = Feedback.post(context, "/api/feedback", form) { p -> scope.launch { progress = p } }
                val id = r.optString("id").ifEmpty { throw Feedback.Failure("提交失败，稍后再试") }
                val rec = Feedback.Record(
                    id = id, token = r.optString("token").ifEmpty { null }, date = System.currentTimeMillis(), kind = kind, text = trimmed,
                    device = dev, system = sys, version = Feedback.appVersion, images = draft.shots.size,
                    videoBytes = draft.video?.second, logAttached = log != null,
                )
                Feedback.add(rec)
                Log.i("YinDuo", "ui 反馈 已提交 $id")
                done = rec
            } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                Log.i("YinDuo", "ui 反馈 提交失败 ${e.message}")
                error = if (e is Feedback.Failure) e.message else if (e is UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException) "网络连不上，检查一下网络再试" else "提交失败，稍后再试"
            } finally { sending = false }
        }
    }

    Page("问题反馈", onBack = { nav.back() }) {
        val d = done
        if (d != null) {
            Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(64.dp).background(GD.settingGreen, CircleShape), contentAlignment = Alignment.Center) { Text("✓", color = GD.onMedia, fontSize = 34.sp) }
                Text("已提交", color = GD.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("编号 ${d.id}", color = GD.text2, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                Text("开发者处理后，进度会显示在「我的反馈」里。", color = GD.text2, fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("查看我的反馈", enabled = true) { nav.sent() }
                Text("完成", color = GD.text2, fontSize = 16.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { nav.back() }.padding(12.dp))
            }
            return@Page
        }
        Card("遇到了什么问题", footer = {
            Row(Modifier.fillMaxWidth()) {
                if (trimmed.isNotEmpty() && trimmed.length < 4) Text("再多写几个字", color = GD.accent, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                Text("${text.length}/2000", color = GD.text3, fontSize = 12.sp)
            }
        }) {
            KindTabs(listOf("Bug", "建议", "其他"), kind) { kind = it }
            TextBox(text, { if (it.length <= 2000) text = it }, if (kind == "Bug") "在哪个页面、做了什么、出现了什么问题？" else "说说你的想法", minHeight = 140)
        }
        AttachCard(draft) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        Card("设备", footer = { Text("已自动填好，不对可以直接改。", color = GD.text3, fontSize = 12.sp) }) {
            FieldRow("机型") { InlineField(device, { device = it.take(80) }, "例如 Xiaomi 15") }
            Line()
            FieldRow("系统") { InlineField(system, { system = it.take(40) }, "例如 Android 15") }
            Line()
            FieldRow("版本") { Text(Feedback.appVersion, color = GD.text, fontSize = 15.sp) }
        }
        Card(null, footer = { Text("记录 App 里的操作和播放出错情况，帮开发者更快找到问题。不含账号密码，手机号会打码。", color = GD.text3, fontSize = 12.sp, lineHeight = 17.sp) }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("附带操作日志", color = GD.text, fontSize = 16.sp)
                    Text(logBytes?.let { Feedback.bytes(it.toLong()) } ?: "暂时没有日志", color = GD.text2, fontSize = 12.sp)
                }
                IosSwitch(attachLog, Modifier.semantics { contentDescription = "附带操作日志" + if (attachLog) " 开" else " 关" }) { attachLog = it }
            }
        }
        error?.let { Text(it, color = GD.accent, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp, start = 4.dp)) }
        Spacer(Modifier.height(18.dp))
        PrimaryButton(
            when { sending -> progress?.let { "上传中 ${(it * 100).toInt()}%" } ?: "提交中…"; trimmed.length < 4 -> "先写一下遇到的问题"; else -> "提交" },
            enabled = canSend, busy = sending, onClick = ::submit,
        )
        Text("我的反馈", color = GD.accent, fontSize = 15.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { nav.myFeedback() }.padding(12.dp))
    }
}

// ------------------------------------------------------------------ 我的反馈

@Composable
private fun MyFeedbackScreen(nav: FbNav) {
    LaunchedEffect(Unit) { Feedback.load(); Feedback.refresh() }
    Page("我的反馈", onBack = { nav.back() }, action = "新反馈" to { nav.feedback() }) {
        val list = Feedback.records
        if (list.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("还没有反馈过问题", color = GD.text2, fontSize = 15.sp)
                PrimaryButton("问题反馈", enabled = true) { nav.feedback() }
            }
            return@Page
        }
        Card(if (Feedback.refreshing) "正在更新进度…" else null, footer = { Text("开发者处理后，这里的状态会更新。", color = GD.text3, fontSize = 12.sp) }) {
            list.forEachIndexed { i, r ->
                if (i > 0) Line()
                Row(
                    Modifier.fillMaxWidth().clickable { nav.feedbackDetail(r.id) }.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (r.unread) Box(Modifier.size(8.dp).background(GD.settingBlue, CircleShape))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.text, color = GD.text, fontSize = 15.sp, maxLines = 2, lineHeight = 20.sp)
                        Text("${r.kind} · ${dateText(r.date)}", color = GD.text3, fontSize = 12.sp)
                    }
                    if (r.stage != null) Pill(Feedback.stageLabel(r.stage), stageTint(r.stage)) else Pill(Feedback.statusLabel(r.status), statusTint[r.status] ?: GD.text2)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = GD.text3, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ 反馈详情

@Composable
private fun FeedbackDetailScreen(id: String, nav: FbNav) {
    var supplementing by remember { mutableStateOf(false) }
    LaunchedEffect(id) { Feedback.markRead(id) }
    val r = Feedback.records.firstOrNull { it.id == id }
    if (supplementing && r != null) { SupplementScreen(r, onClose = { supplementing = false }); return }
    Page("反馈详情", onBack = { nav.back() }) {
        if (r == null) { Text("找不到这条反馈", color = GD.text2, modifier = Modifier.padding(top = 40.dp)); return@Page }
        if (r.stage != null) Card("工单进度") { StageTrack(r) }
        Card("开发者回复", footer = { if (r.supplements > 0) Text("已补充 ${r.supplements} 次", color = GD.text3, fontSize = 12.sp) }) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (r.stage == null || r.status != "received") Pill(Feedback.statusLabel(r.status), statusTint[r.status] ?: GD.text2)
                    Spacer(Modifier.weight(1f))
                    Text(r.id, color = GD.text3, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                if (r.reply != null) SelectionContainer { Text(r.reply, color = GD.text, fontSize = 15.sp, lineHeight = 21.sp) }
                else Text("开发者还没有回复", color = GD.text3, fontSize = 15.sp)
                if (r.status == "fixed" && r.fixedIn != null) Info("修复版本", r.fixedIn)
                if (r.token != null && r.status in setOf("cannot_reproduce", "received", "working")) {
                    Text(if (r.status == "cannot_reproduce") "＋ 补充说明（推荐附一段录屏）" else "＋ 补充说明", color = GD.accent, fontSize = 15.sp,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { supplementing = true }.padding(vertical = 6.dp))
                }
            }
        }
        Card("你提交的问题（${r.kind}）") {
            SelectionContainer { Text(r.text, color = GD.text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(14.dp)) }
        }
        Card(null) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Info("机型", r.device); Info("系统", r.system); Info("版本", r.version)
                Info("附件", listOfNotNull(if (r.images > 0) "截图 ${r.images} 张" else null, r.videoBytes?.let { "视频 ${Feedback.bytes(it)}" }).joinToString("、").ifEmpty { "无" })
                Info("操作日志", if (r.logAttached) "已附带" else "没有附带")
                Info("提交时间", dateText(r.date))
            }
        }
    }
}

@Composable
private fun StageTrack(r: Feedback.Record) {
    val cur = r.stage ?: return
    val off = cur !in Feedback.mainStages
    val reached = if (off) -1 else Feedback.mainStages.indexOf(cur)
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Feedback.mainStages.forEachIndexed { i, s ->
                val on = i <= reached
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(12.dp).background(if (on) stageTint(cur) else GD.surfaceHigh, CircleShape))
                    Text(Feedback.stageLabel(s), color = if (s == cur) GD.text else GD.text3, fontSize = 11.sp,
                        fontWeight = if (s == cur) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
        if (off) Pill(Feedback.stageLabel(cur), stageTint(cur))
        Text(Feedback.stageHint(cur), color = GD.text2, fontSize = 13.sp)
    }
}

// ------------------------------------------------------------------ 补充说明

@Composable
private fun SupplementScreen(r: Feedback.Record, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = remember { Feedback.Draft() }
    var text by remember { mutableStateOf("") }
    var attachLog by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Feedback.MAX_SHOTS + 1)) { uris: List<Uri> ->
        if (uris.isNotEmpty()) draft.add(context, uris)
    }
    val ok = (text.trim().length >= 2 || !draft.empty) && !sending
    androidx.activity.compose.BackHandler { if (!sending) onClose() }
    Page("补充说明", onBack = { if (!sending) onClose() }) {
        Card("补充说明", footer = { Text("开发者那边没复现出来。写清楚操作步骤、附一段录屏，最容易找到问题。", color = GD.text3, fontSize = 12.sp, lineHeight = 17.sp) }) {
            TextBox(text, { if (it.length <= 2000) text = it }, "具体是怎么操作的？第几步出的问题？", minHeight = 120)
        }
        AttachCard(draft) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        Card(null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("附带操作日志", color = GD.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
                IosSwitch(attachLog) { attachLog = it }
            }
        }
        error?.let { Text(it, color = GD.accent, fontSize = 14.sp, modifier = Modifier.padding(top = 14.dp, start = 4.dp)) }
        Spacer(Modifier.height(18.dp))
        PrimaryButton(if (sending) "上传中 ${(progress * 100).toInt()}%" else "提交补充", enabled = ok, busy = sending) {
            sending = true; error = null
            scope.launch {
                try {
                    val form = Feedback.Form().apply {
                        field("id", r.id); field("token", r.token.orEmpty()); field("text", text.trim())
                        field("device", Feedback.device); field("system", Feedback.system); field("version", Feedback.appVersion)
                    }
                    Feedback.attach(context, form, draft)
                    if (attachLog) withContext(Dispatchers.IO) { Feedback.logTail() }?.let { form.file("log", "log.txt", "text/plain", it) }
                    Feedback.post(context, "/api/feedback-more", form) { p -> scope.launch { progress = p } }
                    Feedback.supplemented(r.id)
                    Log.i("YinDuo", "ui 反馈 补充 ${r.id}")
                    onClose()
                } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                    error = if (e is Feedback.Failure) e.message else "网络连不上，检查一下网络再试"
                } finally { sending = false }
            }
        }
    }
}

// ------------------------------------------------------------------ 小件

@Composable
private fun Page(title: String, onBack: () -> Unit, action: Pair<String, () -> Unit>? = null, content: @Composable ColumnScope.() -> Unit) {
    // 正在打字时按返回：先收键盘，不关页（悬浮键盘不会自己吃掉返回键，直接关页会丢掉写好的字）
    val focus = LocalFocusManager.current
    var typing by remember { mutableStateOf(false) }
    val imeShown = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    var imeWas by remember { mutableStateOf(false) }
    LaunchedEffect(imeShown) { if (imeWas && !imeShown) focus.clearFocus(); imeWas = imeShown }
    androidx.activity.compose.BackHandler(typing) { focus.clearFocus() }
    Column(Modifier.fillMaxSize().background(GD.bg).safeDrawingPadding().onFocusChanged { typing = it.hasFocus }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = GD.text) }
            Text(title, color = GD.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            action?.let { (t, go) -> Text(t, color = GD.accent, fontSize = 16.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = go).padding(14.dp)) }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Card(title: String?, footer: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) Text(title, color = GD.text2, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, top = 22.dp, bottom = 7.dp))
    else Spacer(Modifier.height(22.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(GD.surface), content = content)
    if (footer != null) Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 7.dp)) { footer() }
}

@Composable
private fun Line() { Box(Modifier.padding(start = 14.dp).fillMaxWidth().height(0.5.dp).background(GD.surfaceHigh)) }

@Composable
private fun KindTabs(options: List<String>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(GD.surfaceHigh).padding(2.dp)) {
        options.forEach { o ->
            val on = o == selected
            Box(
                Modifier.weight(1f).height(32.dp).clip(RoundedCornerShape(7.dp)).background(if (on) GD.tileOff.copy(alpha = 0.35f) else Color.Transparent)
                    .clickable { onPick(o) },
                contentAlignment = Alignment.Center,
            ) { Text(o, color = if (on) GD.text else GD.text2, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal) }
        }
    }
}

@Composable
private fun TextBox(value: String, onChange: (String) -> Unit, hint: String, minHeight: Int) {
    BasicTextField(
        value = value, onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        textStyle = TextStyle(color = GD.text, fontSize = 16.sp, lineHeight = 22.sp),
        cursorBrush = SolidColor(GD.accent),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = GD.text3, fontSize = 16.sp); inner() } },
    )
}

@Composable
private fun FieldRow(label: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = GD.text2, fontSize = 15.sp, modifier = Modifier.width(52.dp))
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun InlineField(value: String, onChange: (String) -> Unit, hint: String) {
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = true, modifier = Modifier.fillMaxWidth(),
        textStyle = TextStyle(color = GD.text, fontSize = 15.sp), cursorBrush = SolidColor(GD.accent),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = GD.text3, fontSize = 15.sp); inner() } },
    )
}

@Composable
private fun AttachCard(draft: Feedback.Draft, onAdd: () -> Unit) {
    Card("截图 / 视频", footer = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            draft.notice?.let { Text(it, color = GD.accent, fontSize = 12.sp) }
            draft.video?.let { Text("视频 ${Feedback.bytes(it.second)}", color = GD.text3, fontSize = 12.sp) }
            Text("最多 ${Feedback.MAX_SHOTS} 张截图和 1 段视频（录屏、手机拍的都行），视频不超过 40MB。", color = GD.text3, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            draft.shots.forEachIndexed { i, (_, bytes) ->
                val bmp = remember(bytes) { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                Thumb(onRemove = { draft.shots.removeAt(i) }) {
                    if (bmp != null) Image(bmp, contentDescription = "截图 ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            draft.video?.let {
                Thumb(onRemove = { draft.video = null }) {
                    Box(Modifier.fillMaxSize().background(GD.surfaceHigh), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Movie, contentDescription = "视频", tint = GD.text2, modifier = Modifier.size(28.dp))
                    }
                }
            }
            if (draft.shots.size < Feedback.MAX_SHOTS || draft.video == null) {
                Column(
                    Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, GD.surfaceHigh, RoundedCornerShape(10.dp)).clickable(onClick = onAdd),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = GD.text2, modifier = Modifier.size(24.dp))
                    Text("添加", color = GD.text2, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun Thumb(onRemove: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(72.dp)) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))) { content() }
        Box(
            Modifier.align(Alignment.TopEnd).padding(3.dp).size(22.dp).background(GD.scrim, CircleShape).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Close, contentDescription = "移除", tint = GD.onMedia, modifier = Modifier.size(14.dp)) }
    }
}

@Composable
private fun PrimaryButton(title: String, enabled: Boolean, busy: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(12.dp))
            .background(if (enabled || busy) GD.accent else GD.surfaceHigh)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) { CircularProgressIndicator(color = GD.onAccent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(10.dp)) }
        Text(title, color = if (enabled || busy) GD.onAccent else GD.text3, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Pill(text: String, tint: Color) {
    Text(text, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(CircleShape).background(tint.copy(alpha = 0.16f)).padding(horizontal = 9.dp, vertical = 3.dp))
}

@Composable
private fun Info(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(k, color = GD.text2, fontSize = 15.sp)
        Text(v, color = GD.text, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
    }
}

private fun dateText(ms: Long): String = SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(ms))
