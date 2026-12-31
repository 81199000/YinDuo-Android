package me.rrmm.yinduo.ui2

import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Path as CPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.launch
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerUi
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 胶囊几何（照 iOS MusicDock，直板机竖屏；单位 dp）。屏幕圆角固定按 iPhone 17 实测 62（安卓模拟器圆角只有 18，
 *  照公式会把胶囊压到贴边，跟 iOS 视觉差太远）。 */
class DockLayout(val w: Float, val h: Float, val topInset: Float, val bottomInset: Float,
                 /** false = 折叠屏（Duo）：贴底不上移、面板拉到最高一档 */ val candybar: Boolean = true,
                 /** 胶囊能用的高度：上下半折叠时只有下半屏 */ val area: Float = h) {
    val screenRadius = if (candybar) 62f else 55f
    val collapsedH = DockGeo.collapsedH
    val pad = DockGeo.pad
    val inset = max(6f, screenRadius - collapsedH / 2)
    /** 拆成两个胶囊（iOS WideDock）：左「今天」卡片条，右播放胶囊；面板拉开时右边长回全宽 */
    val wide = isWide(w, h, candybar)
    private val barPortrait = candybar && h >= w
    val cornerR = if (wide) collapsedH / 2 else screenRadius - inset
    val liftUp = if (barPortrait) DockGeo.liftUp else 0f
    val fullW = w - inset * 2
    /** 收起时播放胶囊多宽 / 左边卡片条多宽 */
    val capsuleW = if (wide) min(fullW, capsuleW(fullW)) else fullW
    val stripW = if (wide) max(0f, fullW - capsuleW - 14) else 0f
    val areaH = h - topInset - bottomInset
    /** 直板机竖屏：面板固定展开到 2/3 屏 */
    private val baseH = min(min(area - 40, max(440f, h * 0.68f)), h - max(24f, topInset) - 8)
    val expandedH = if (barPortrait) min(areaH - 40, h * 2 / 3) else {
        val top = max(24f, topInset); val base = baseH
        // iOS liftedH：外屏只让出摄像头那一条，内屏 0.85 屏
        min(area - 10, max(base + 40, if (w >= 560f) h * 0.85f else h - max(92f, top + 68)))
    }
    val maxReachH = if (barPortrait) expandedH + 30 else min(expandedH + 30, area - 4)
    val bottom = h - inset - liftUp
    val left = inset
    val coverW = collapsedH - pad * 2
    fun rollerW(dockW: Float) = DockGeo.rollerWidth(dockW, collapsedH - pad * 2, coverW)
    fun height(expanded: Boolean, drag: Float) = min(maxReachH, max(collapsedH - 10, (if (expanded) expandedH else collapsedH) - drag))
    fun progress(height: Float) = ((height - collapsedH) / (expandedH - collapsedH)).coerceIn(0f, 1f)
    /** 播放胶囊宽度：拉面板 / 开专辑卡时按进度长回全宽 */
    fun dockW(p: Float) = capsuleW + (fullW - capsuleW) * p.coerceIn(0f, 1f)
    fun rect(height: Float, albumP: Float = 0f) = RectF(left + fullW - dockW(max(progress(height), albumP)), bottom - height, left + fullW, bottom)
    /** 左边卡片条：p 0 = 胶囊，1 = 铺满整条、拉高露出全部卡片 */
    val stripColumns = max(2, (fullW / 300).toInt())
    fun stripOpenH(count: Int) = min(baseH, collapsedH + 52 + ((count + stripColumns - 1) / stripColumns) * 64 + 12)
    fun stripW(p: Float) = stripW + (fullW - stripW) * p
    fun stripH(count: Int, p: Float) = collapsedH + (stripOpenH(count) - collapsedH) * p
    fun hole(dock: RectF) = RollerHole.dockHole(dock, collapsedH, pad, rollerW(dock.width()))
    fun drum(dock: RectF): RectF {
        val control = RectF(dock.right - pad - rollerW(dock.width()), dock.bottom - collapsedH + pad, dock.right - pad, dock.bottom - pad)
        return RollerHole.drum(RollerHole.hole(control, RollerHole.inset(collapsedH, control.height())))
    }
    /** 月亮键：胶囊 frame 的右上角 → padding(.trailing, inset+4) → offset(y: -48)，40×40 */
    fun moon(dockTop: Float) = RectF(left + fullW - (inset + 4) - 40, dockTop - 48, left + fullW - (inset + 4), dockTop - 8)

    companion object {
        /** iOS WideDock.isWide：横屏才拆；直板机横屏都拆，折叠屏内屏够 800 宽才拆（外屏横屏不拆） */
        fun isWide(w: Float, h: Float, candybar: Boolean) = w > h && (candybar || w >= 800f)
        fun capsuleW(full: Float) = min(560f, max(420f, full * 0.5f))
    }
}

object SleepClock {
    const val defaultStartMinute = 23 * 60
    fun isNight(minute: Int, start: Int = defaultStartMinute): Boolean {
        val end = 5 * 60
        return if (start > end) minute >= start || minute < end else minute in start until end
    }
    fun minuteNow(): Int { val c = java.util.Calendar.getInstance(); return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE) }
}

/** 平台品牌色（iOS PlatformSources.swift） */
object PlatformBrand {
    fun color(key: String) = when (key) {
        "qishui" -> Color(0xFF2BD4C4); "netease" -> Color(0xFFE5352B); "qq" -> Color(0xFF31C27C)
        "kugou" -> Color(0xFF2CA2F9); "bodian" -> Color(0xFFFFC400); else -> Color.White.copy(alpha = 0.5f)
    }
    /** 日推标题（iOS YDAggToday.dailyTitle）。 */
    fun dailyTitle(key: String) = when (key) { "qishui" -> "汽水推荐"; "bodian" -> "潮趣日推"; else -> "每日推荐" }
    /** 全名（iOS PlatformBrand.name）：账号行、弹窗、提示用。 */
    fun name(key: String) = when (key) { "qishui" -> "汽水音乐"; "netease" -> "网易云音乐"; "qq" -> "QQ音乐"; "kugou" -> "酷狗音乐"; "bodian" -> "波点音乐"; else -> key }
    /** 短名（iOS Platform.name）：平台条、角标、「A › B」顺序用。 */
    fun short(key: String) = when (key) { "qishui" -> "汽水"; "netease" -> "网易云"; "qq" -> "QQ"; "kugou" -> "酷狗"; "bodian" -> "波点"; else -> key }
    /** iOS YDAggCore.name：同全名，只有 QQ 中间带空格。 */
    fun coreName(key: String) = if (key == "qq") "QQ 音乐" else name(key)
}

@Composable
fun MusicDockBar(
    lay: DockLayout, ui: PlayerUi, height: Float, liked: Boolean,
    onToggle: () -> Unit, onPage: (Int) -> Unit, onLike: () -> Unit, onComments: () -> Unit,
    onCover: () -> Unit, onStretch: (Float) -> Unit, onStretchEnd: (Float) -> Unit,
    onSeek: (Long) -> Unit = {},
    albumOpen: Boolean = false, album: @Composable () -> Unit = {},
    dockW: Float = lay.fullW, hidden: Float = 0f,
    panel: @Composable BoxScope.(progress: Float) -> Unit,
) {
    val progress = lay.progress(height)
    val expanded = height > lay.collapsedH + 1
    val shape = RoundedCornerShape(min(lay.cornerR, min(height / 2, dockW / 2)).dp)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .offset((lay.left + lay.fullW - dockW).dp, (lay.bottom - height).dp)
                .requiredSize(dockW.dp, height.dp)
                // 左边卡片条拉开时盖住这边：淡掉、不接触摸
                .alpha(1f - hidden)
                .then(if (hidden > 0f) Modifier.pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() } }
                } else Modifier)
                .clip(shape)
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) {
                if (!albumOpen && progress > 0.02f) {
                    Box(Modifier.fillMaxWidth().weight(1f).padding(top = if (expanded) 16.dp else 0.dp)
                        .alpha(min(20f, (progress * 1.6f * 20).roundToInt().toFloat()) / 20f)
                        .wrapContentWidth(Alignment.End, unbounded = true).width(lay.fullW.dp)) { panel(progress) }
                } else if (albumOpen) {
                    // iOS：胶囊拉高 196 露出专辑卡，透明度跟着拉高的程度走
                    val ap = ((height - lay.collapsedH) / ALBUM_CARD_H).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().weight(1f).alpha(min(1f, ap * 1.4f))) {
                        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(ALBUM_CARD_H.dp)) { album() }
                    }
                }
                NowCapsule(lay, dockW, ui, liked, onToggle, onPage, onLike, onComments, onCover, onStretch, onStretchEnd, onSeek)
            }
        }
    }
}

@Composable
private fun NowCapsule(
    lay: DockLayout, dockW: Float, ui: PlayerUi, liked: Boolean, onToggle: () -> Unit, onPage: (Int) -> Unit,
    onLike: () -> Unit, onComments: () -> Unit, onCover: () -> Unit,
    onStretch: (Float) -> Unit, onStretchEnd: (Float) -> Unit, onSeek: (Long) -> Unit,
) {
    val h = lay.collapsedH
    var pageOffset by remember { mutableFloatStateOf(0f) }
    Row(
        Modifier.fillMaxWidth().height(h.dp).padding(horizontal = lay.pad.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight()
            .pointerInput(Unit) {
                // iOS bodyStretch：曲目区上拖 = 拉开面板（跟手），松手判定
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var total = Offset.Zero; var vertical: Boolean? = null
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        total += c.positionChange()
                        if (vertical == null && total.getDistance() > 10f * density) vertical = abs(total.y) > abs(total.x)
                        if (vertical == true) { c.consume(); onStretch(total.y / density) }
                    }
                    if (vertical == true) onStretchEnd(total.y / density)
                }
            }) {
            SongPage(lay, ui.current, true, ui, liked, onLike, onComments, onCover, onSeek)
        }
        SwipePlayButton(lay, lay.rollerW(dockW), ui.playing, hasPrev = ui.index > 0, hasNext = ui.index < ui.queue.lastIndex,
            onToggle = onToggle, onPage = onPage, onDrag = { pageOffset = it })
    }
}

@Composable
private fun SongPage(lay: DockLayout, song: Song?, live: Boolean, ui: PlayerUi, liked: Boolean,
                     onLike: () -> Unit, onComments: () -> Unit, onCover: () -> Unit, onSeek: (Long) -> Unit = {}) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        // iOS：点黑胶 = 听歌模式开关，长按 = 专辑卡
        val coverTap by androidx.compose.runtime.rememberUpdatedState(onCover)
        val coverLong by androidx.compose.runtime.rememberUpdatedState(LocalDockExtras.current.onCoverLong)
        VinylDisc(song?.cover, lay.coverW, ui.playing, Modifier.tourTarget(TourStop.COVER).semantics { contentDescription = "黑胶" }.pointerInput(Unit) {
            detectTapGestures(onLongPress = { coverLong() }, onTap = { coverTap() })
        })
        Column(Modifier.weight(1f).height(TrackLayout.stackHeight.dp), verticalArrangement = Arrangement.spacedBy(TrackLayout.spacing.dp)) {
            Box(Modifier.fillMaxWidth().height(TrackLayout.lineRow.dp), contentAlignment = Alignment.BottomStart) {
                if (live) CapsuleActions(liked, onLike, onComments)
                else Text(song?.name ?: "", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Clip)
            }
            Box(Modifier.tourTarget(TourStop.SCRUBBER)) { Scrubber(ui.positionMs, ui.durationMs, ui.chorusMs, onSeek) }
            Box(Modifier.fillMaxWidth().height(TrackLayout.lineRow.dp), contentAlignment = Alignment.TopStart) {
                Subtitle(ui)
            }
        }
    }
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.waitForUpOrCancellationCompat(): Boolean {
    var moved = Offset.Zero
    while (true) {
        val ev = awaitPointerEvent()
        val c = ev.changes.first()
        moved += c.positionChange()
        if (moved.getDistance() > 10 * density) return false
        if (!c.pressed) return true
    }
}

// ------------------------------------------------------------------ 收藏 / 评论（iOS CapsuleActions：每格 59，图标 24 宽、20pt semibold）

/** 胶囊上跟着歌变的附加状态 / 动作（走 CompositionLocal，省得一层层传）。 */
class DockExtras(
    val likePlatforms: List<String> = emptyList(), val likedOn: Set<String> = emptySet(), val commentCount: Int = 0, val likeCount: Int = 0,
    val onLikeOnly: (String, Boolean) -> Unit = { _, _ -> }, val onRollerLong: () -> Unit = {},
    val onCoverLong: () -> Unit = {}, val onQuality: () -> Unit = {}, val usingPlatform: String? = null,
    val song: Song? = null, val onDownloadLong: () -> Unit = {},
)
val LocalDockExtras = androidx.compose.runtime.compositionLocalOf { DockExtras() }

@Composable
internal fun CapsuleActions(liked: Boolean, onLike: () -> Unit, onComments: () -> Unit) {
    val ex = LocalDockExtras.current
    var menu by remember { mutableStateOf(false) }
    // 等间隙排开，两头对齐进度条（iOS CapsuleActionsRow）
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val room = CapsuleCount.room(maxWidth.value)
    Row(Modifier.fillMaxWidth().height(TrackLayout.lineRow.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Box {
            // 点 = 同步到所有已登录平台；长按 = 只在一家收藏（iOS Menu primaryAction）
            ActionSlot(if (liked) "取消收藏" else "收藏", capCount(ex.likeCount), room, onLike, { if (ex.likePlatforms.isNotEmpty()) menu = true }) { SfHeart(liked) }
            androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                Text("只在一家收藏", fontSize = pt(12f), color = Color.White.copy(alpha = 0.55f), modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                for (p in ex.likePlatforms) {
                    val on = p in ex.likedOn
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (on) "${PlatformBrand.name(p)}（已收藏，点了取消）" else PlatformBrand.name(p), fontSize = pt(15f)) },
                        onClick = { menu = false; ex.onLikeOnly(p, !on) },
                        trailingIcon = { androidx.compose.material3.Icon(if (on) androidx.compose.material.icons.Icons.Filled.Favorite else androidx.compose.material.icons.Icons.Filled.FavoriteBorder,
                            null, tint = if (on) Color(0xFFFF375F) else Color.White.copy(alpha = 0.8f), modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.semantics { contentDescription = if (on) "取消${PlatformBrand.name(p)}收藏" else "只在${PlatformBrand.name(p)}收藏" })
                }
            }
        }
        ActionSlot("评论", capCount(ex.commentCount), room, onComments, null) { SfTextBubble() }
        ex.song?.let { DownloadKey(it, ex.onDownloadLong) }
    }
    }
}

/** 胶囊第三个键（iOS CapsuleDownload）：点 = 下载正在放的这首，长按 = 当前列表的下载页。 */
@Composable
private fun DownloadKey(song: Song, onLong: () -> Unit) {
    @Suppress("UNUSED_VARIABLE") val v = me.rrmm.yinduo.player.Downloads.version
    val done = me.rrmm.yinduo.player.Downloads.isDownloaded(song); val busy = me.rrmm.yinduo.player.Downloads.isPending(song)
    val now by androidx.compose.runtime.rememberUpdatedState(song); val long by androidx.compose.runtime.rememberUpdatedState(onLong)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(Modifier.width(23.dp).height(TrackLayout.lineRow.dp).tourTarget(TourStop.DOWNLOAD)
        .semantics { contentDescription = if (done) "已下载" else if (busy) "下载中" else "下载" }
        .pointerInput(Unit) { detectTapGestures(onLongPress = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); long() }, onTap = { SongMenuCenter.download(now) }) },
        contentAlignment = Alignment.Center) {
        Icon(if (done) androidx.compose.material.icons.Icons.Filled.ArrowCircleDown else if (busy) androidx.compose.material.icons.Icons.Filled.Downloading else androidx.compose.material.icons.Icons.Outlined.ArrowCircleDown,
            null, tint = if (done) Color(0xFF64D2FF) else Color.White, modifier = Modifier.size(23.dp))
    }
}

@Composable
private fun ActionSlot(label: String, num: String, room: Float, onTap: () -> Unit, onLong: (() -> Unit)?, icon: @Composable () -> Unit) {
    val tap by androidx.compose.runtime.rememberUpdatedState(onTap)
    val long by androidx.compose.runtime.rememberUpdatedState(onLong)
    Row(Modifier.height(TrackLayout.lineRow.dp)
        .tourTarget(if (label == "评论") TourStop.COMMENT else TourStop.LIKE)
        .semantics { contentDescription = label }
        .pointerInput(Unit) { detectTapGestures(onLongPress = { long?.invoke() }, onTap = { tap() }) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.width(22.dp).height(TrackLayout.lineRow.dp), contentAlignment = Alignment.Center) { icon() }
        if (num.isNotEmpty()) CountText(num, room)
    }
}

/** 收藏、评论两格能分到的数字宽度：窄屏（360 宽只剩 112）不够放时先去小数再缩字，不压到旁边的键。 */
private object CapsuleCount {
    const val ICON = 22f; const val GAP = 3f; const val SPACE = 6f; const val DOWNLOAD = 23f
    fun room(rowW: Float) = ((rowW - DOWNLOAD - SPACE * 2) / 2 - ICON - GAP).coerceAtLeast(0f)
}

@Composable
private fun CountText(num: String, room: Float) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val style = androidx.compose.ui.text.TextStyle(fontSize = pt(12f), fontWeight = FontWeight.SemiBold)
    val density = LocalDensity.current.density
    fun width(s: String) = measurer.measure(s, style, maxLines = 1, softWrap = false).size.width / density
    val text = if (width(num) <= room) num else num.replace(Regex("\\.\\d"), "")
    val scale = (room / width(text).coerceAtLeast(1f)).coerceIn(0.5f, 1f)
    Text(text, fontSize = pt(12f * scale), fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.7f), maxLines = 1, softWrap = false)
}

/** SF Symbol heart（20pt semibold）：线宽约 2pt 的空心心形，实心时粉色 */
@Composable
private fun SfHeart(filled: Boolean) {
    Canvas(Modifier.size(22.dp, 20.dp)) {
        val s = size.width / 22f
        val p = CPath().apply {
            moveTo(11f * s, 18.6f * s)
            cubicTo(4.6f * s, 14.2f * s, 1.4f * s, 10.6f * s, 1.4f * s, 6.6f * s)
            cubicTo(1.4f * s, 3.5f * s, 3.7f * s, 1.3f * s, 6.5f * s, 1.3f * s)
            cubicTo(8.5f * s, 1.3f * s, 10.1f * s, 2.4f * s, 11f * s, 4.1f * s)
            cubicTo(11.9f * s, 2.4f * s, 13.5f * s, 1.3f * s, 15.5f * s, 1.3f * s)
            cubicTo(18.3f * s, 1.3f * s, 20.6f * s, 3.5f * s, 20.6f * s, 6.6f * s)
            cubicTo(20.6f * s, 10.6f * s, 17.4f * s, 14.2f * s, 11f * s, 18.6f * s)
            close()
        }
        if (filled) drawPath(p, Color(0xFFFF375F))
        else drawPath(p, Color.White, style = Stroke(2.1f * s, join = StrokeJoin.Round))
    }
}

/** SF Symbol text.bubble：圆角方框 + 左下小尾巴 + 两道横线 */
@Composable
private fun SfTextBubble() {
    Canvas(Modifier.size(22.dp, 21.dp)) {
        val s = size.width / 22f
        val sw = 2.1f * s
        val p = CPath().apply {
            moveTo(5.2f * s, 1.3f * s); lineTo(16.8f * s, 1.3f * s)
            cubicTo(19.1f * s, 1.3f * s, 20.7f * s, 2.9f * s, 20.7f * s, 5.2f * s)
            lineTo(20.7f * s, 11.6f * s)
            cubicTo(20.7f * s, 13.9f * s, 19.1f * s, 15.5f * s, 16.8f * s, 15.5f * s)
            lineTo(10.6f * s, 15.5f * s); lineTo(6.4f * s, 19.4f * s); lineTo(6.4f * s, 15.5f * s); lineTo(5.2f * s, 15.5f * s)
            cubicTo(2.9f * s, 15.5f * s, 1.3f * s, 13.9f * s, 1.3f * s, 11.6f * s)
            lineTo(1.3f * s, 5.2f * s)
            cubicTo(1.3f * s, 2.9f * s, 2.9f * s, 1.3f * s, 5.2f * s, 1.3f * s)
            close()
        }
        drawPath(p, Color.White, style = Stroke(sw, join = StrokeJoin.Round))
        drawLine(Color.White, Offset(6.2f * s, 6.4f * s), Offset(15.8f * s, 6.4f * s), sw, StrokeCap.Round)
        drawLine(Color.White, Offset(6.2f * s, 10.4f * s), Offset(12.6f * s, 10.4f * s), sw, StrokeCap.Round)
    }
}

// ------------------------------------------------------------------ 进度条（iOS Scrubber）

@Composable
private fun Scrubber(posMs: Long, durMs: Long, chorusMs: Long?, onSeek: (Long) -> Unit) {
    // iOS Scrubber：横拖 = 拖进度（轨道加粗、圆点放大、上方时间气泡），竖拖留给外面拉面板；轻点 = 跳到那里
    var drag by remember { mutableStateOf<Float?>(null) }
    val live = if (durMs > 0) (posMs.toFloat() / durMs).coerceIn(0f, 1f) else 0f
    val f = drag ?: live
    // 副歌起点的小白点，轻点它附近 = 跳到副歌
    val chorus = chorusMs?.takeIf { durMs > 0 }?.let { it.toFloat() / durMs }?.takeIf { it > 0f && it < 1f }
    Box(Modifier.fillMaxWidth().height(TrackLayout.scrubberHeight.dp)) {
    Canvas(Modifier.fillMaxSize()
        .pointerInput(durMs, chorus) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var horizontal: Boolean? = null
                var total = Offset.Zero
                var x = down.position.x
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    total += c.positionChange(); x = c.position.x
                    if (horizontal == null && total.getDistance() > 6f * density) horizontal = abs(total.x) > abs(total.y)
                    if (horizontal == true) { c.consume(); drag = (x / size.width).coerceIn(0f, 1f) }
                    if (horizontal == false) break
                }
                if (durMs > 0 && (horizontal == true || (horizontal == null && total.getDistance() <= 6f * density)))
                {
                    var to = (x / size.width).coerceIn(0f, 1f)
                    if (horizontal != true && chorus != null && abs(to - chorus) * size.width < 12f * density) to = chorus
                    onSeek((to * durMs).toLong())
                }
                drag = null
            }
        }) {
        val d = density
        val w = size.width; val cy = size.height / 2
        val dragging = drag != null
        val track = (if (dragging) TrackLayout.trackDragging else TrackLayout.track) * d
        val knob = (if (dragging) TrackLayout.knobDragging else TrackLayout.knob) * d
        drawRoundRect(Color.White.copy(alpha = 0.2f), Offset(0f, cy - track / 2), androidx.compose.ui.geometry.Size(w, track),
            androidx.compose.ui.geometry.CornerRadius(track / 2))
        drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(0f, cy - track / 2), androidx.compose.ui.geometry.Size(max(track, w * f), track),
            androidx.compose.ui.geometry.CornerRadius(track / 2))
        if (chorus != null) {
            drawCircle(Color.White, 3.5f * d, Offset(w * chorus, cy))
            drawCircle(Color.Black.copy(alpha = 0.25f), 3.5f * d, Offset(w * chorus, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(0.5f * d))
        }
        val kx = min(w - knob, max(0f, w * f - knob / 2)) + knob / 2
        drawIntoNative { c ->
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                setShadowLayer(blurR(2f) * d, 0f, 0f, black(0.35f))
            }
            c.drawCircle(kx, cy, knob / 2, p)
        }
    }
    drag?.let { fr ->
        // 时间气泡（iOS ScrubBubbleView）：拖到哪显示「当前 / 总长」
        Text("${clock((fr * durMs).toLong())} / ${clock(durMs)}", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = Color.White,
            modifier = Modifier.align(Alignment.CenterStart).offset(y = (-34).dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
                .border(0.6.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp))
    }
    }
}

private fun clock(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

internal fun DrawScope.drawIntoNative(block: (android.graphics.Canvas) -> Unit) =
    drawContext.canvas.nativeCanvas.let(block)

// ------------------------------------------------------------------ 进度条下面一行（iOS subtitle：音质 / 来源角标）

@Composable
private fun Subtitle(ui: PlayerUi) {
    val q = ui.quality
    val song = ui.current
    // iOS MusicDock.subtitle：取流中 / 出错时这一行换成状态文字（出错橙色），否则 角标 + 歌单名（没在歌单里放回退专辑名）
    val status = when {
        song == null -> null
        ui.fail != null -> ui.fail.first + "：" + ui.fail.second
        q == null -> "正在取「${song.name}」…"
        else -> null
    }
    if (status != null) {
        Text(status, fontSize = pt(12f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = if (ui.fail != null) Color(0xFFFF9F0A) else Color.White.copy(alpha = 0.65f),
            modifier = Modifier.semantics { contentDescription = "dockStatus" })
        return
    }
    val listLabel = ui.sourceName.replace(" · 手表", "").trim().removePrefix("音多·")
        .takeUnless { it in setOf("", "上次听的", "待播清单", "搜索", "单曲") } ?: song?.album?.takeIf { it.isNotBlank() }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (q != null && song != null) {
            val label = me.rrmm.yinduo.model.Quality.entries.firstOrNull { it.value == q || it.name.equals(q, true) }?.label ?: q
            val fxName = me.rrmm.yinduo.player.FxState.ui.collectAsState().value.preset?.title
            val gold = fxName != null || label.contains("无损") || label.startsWith("Hi-Res") || label.contains("LOSSLESS") || label.contains("HIRES")
            Text(label + (fxName?.let { " · $it" } ?: ""), fontSize = pt(9.5f), fontWeight = FontWeight.Bold,
                color = if (gold) Color(0xFFFFD60A) else Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.tourTarget(TourStop.QUALITY).semantics { contentDescription = "音质" }.tap(LocalDockExtras.current.onQuality).border(0.8.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp))
            // 音质右边：这首现在从哪家放（换源后跟着变）
            val key = LocalDockExtras.current.usingPlatform ?: song.platform.tag
            Text(PlatformBrand.name(key).replace("音乐", ""), fontSize = pt(9.5f), fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.9f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.background(PlatformBrand.color(key).copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp))
            if (listLabel != null) Text(listLabel, fontSize = pt(11f), color = Color.White.copy(alpha = 0.55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = "dockListLabel" })
        }
    }
}

// ------------------------------------------------------------------ 黑胶（iOS VinylDisc）

@Composable
private fun VinylDisc(url: String?, size: Float, playing: Boolean, modifier: Modifier = Modifier) {
    var spin by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var last = 0L
        while (true) withFrameNanos { t ->
            if (last != 0L) spin = (spin + (t - last) / 1e9f * 360f / 9f) % 360f
            last = t
        }
    }
    val arm by animateFloatAsState(if (playing) 17f else -8f, spring(dampingRatio = 0.75f, stiffness = 80.6f), label = "arm")
    Box(modifier.size(size.dp)) {
        Box(Modifier.fillMaxSize().rotate(spin), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) { drawIntoNative { c -> c.save(); c.scale(density, density); drawVinylDisc(c, size); c.restore() } }
            CoverThumb(url, size * 0.58f)
            Canvas(Modifier.fillMaxSize()) { drawIntoNative { c -> c.save(); c.scale(density, density); drawVinylTop(c, size); c.restore() } }
        }
        Canvas(Modifier.fillMaxSize()) {
            withTransform({ rotate(arm, Offset(this.size.width * 0.9f, this.size.height * 0.06f)) }) {
                drawIntoNative { c -> c.save(); c.scale(density, density); drawTonearm(c, size); c.restore() }
            }
        }
    }
}

/** iOS CoverThumb（round）：没图时 teal→indigo 半透明渐变 + 白 0.7 音符 */
@Composable
fun CoverThumb(url: String?, size: Float, round: Boolean = true, corner: Float = size * 0.18f) {
    val shape = if (round) CircleShape else RoundedCornerShape(corner.dp)
    Box(Modifier.size(size.dp).clip(shape)
        .background(Brush.linearGradient(listOf(Color(0xFF30B0C7).copy(alpha = 0.5f), Color(0xFF5856D6).copy(alpha = 0.5f)))),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.MusicNote, null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(19.dp))
        if (url != null) AsyncImage(url, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

// ------------------------------------------------------------------ 滚轮按键（iOS SwipePlayButton）

@Composable
private fun SwipePlayButton(lay: DockLayout, rollerW: Float, playing: Boolean, hasPrev: Boolean, hasNext: Boolean,
                            onToggle: () -> Unit, onPage: (Int) -> Unit, onDrag: (Float) -> Unit) {
    val size = lay.collapsedH - lay.pad * 2
    val angle = remember { Animatable(0f) }
    var pressed by remember { mutableStateOf(false) }
    var armed by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val holeInset = RollerHole.inset(lay.collapsedH, size)
    val page = lay.collapsedH
    val onLong by androidx.compose.runtime.rememberUpdatedState(LocalDockExtras.current.onRollerLong)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    fun direction(dx: Float, dy: Float, projected: Float): Int {
        if (abs(dy) <= abs(dx) * 1.25f) return 0
        val flick = abs(dy) >= 18 && dy * projected > 0 && abs(projected) >= page * 0.68f
        if (!(abs(dy) >= page * 0.46f || flick)) return 0
        return if (dy < 0) 1 else -1
    }
    Box(Modifier.width(rollerW.dp).height(size.dp).tourTarget(TourStop.ROLLER)
        .semantics { contentDescription = if (playing) "暂停" else "播放" }
        .pointerInput(hasPrev, hasNext) {
            awaitEachGesture {
                val down = awaitFirstDown()
                pressed = true
                var t = Offset.Zero
                // 长按滚筒（不动 0.45 秒）：出正在播放菜单（iOS onRollerLong）
                var still = true; var longFired = false
                val longJob = scope.launch {
                    kotlinx.coroutines.delay(450)
                    if (still) { longFired = true; haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLong() }
                }
                val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
                vt.addPosition(down.uptimeMillis, down.position)
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    vt.addPosition(c.uptimeMillis, c.position)
                    if (!c.pressed) break
                    t += c.positionChange(); c.consume()
                    val dx = t.x / density; val dy = t.y / density
                    if (abs(dx) > 8 || abs(dy) > 8) { still = false; longJob.cancel() }
                    val vertical = abs(dy) > abs(dx) * 1.25f
                    scope.launch { angle.snapTo(if (vertical) (dy * 0.027f).coerceIn(-1.2f, 1.2f) else 0f) }
                    onDrag(if (vertical) dy else 0f)
                    val st = direction(dx, dy, dy)
                    armed = if ((st > 0 && hasNext) || (st < 0 && hasPrev)) st else 0
                }
                pressed = false
                still = false; longJob.cancel()
                val dx = t.x / density; val dy = t.y / density
                val v = vt.calculateVelocity()
                // SwiftUI predictedEndTranslation ≈ 位移 + 速度 × 0.25s 左右（减速曲线），这里按 0.2s 估
                val projected = dy + v.y / density * 0.2f
                val moved = !(abs(dx) <= 8 && abs(dy) <= 8)
                val step = direction(dx, dy, projected)
                if (step != 0) onPage(step)
                if (!moved && !longFired) onToggle()
                onDrag(0f)
                armed = 0
                scope.launch { angle.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 541f)) }
            }
        }) {
        val depressed = pressed && armed == 0 && abs(angle.value) < 0.12f
        val bleed = RollerHole.bleed
        Canvas(Modifier.requiredSize((rollerW + bleed * 2).dp, size.dp)) {
            val a = angle.value
            drawIntoNative { c ->
                c.save(); c.scale(density, density)
                drawRoller(c, rollerW + bleed * 2, size, a, playing, depressed, holeInset)
                c.restore()
            }
        }
    }
}

// ------------------------------------------------------------------ 月亮键（iOS sleepMoon：玻璃由 GL 画，这里只画图标）

@Composable
fun SleepMoon(r: RectF, onTap: () -> Unit) {
    Box(Modifier.offset(r.left.dp, r.top.dp).size(40.dp)
        .semantics { contentDescription = "睡眠模式" }
        .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); if (waitForUpOrCancellationCompat()) onTap() } },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(15.dp)) {
            // SF moon.fill（15pt semibold）：月牙朝左下开口
            val s = size.width
            val outer = CPath().apply { addOval(androidx.compose.ui.geometry.Rect(0f, 0f, s, s)) }
            val cut = CPath().apply { addOval(androidx.compose.ui.geometry.Rect(s * 0.32f, -s * 0.22f, s * 1.32f, s * 0.78f)) }
            val moon = CPath().apply { op(outer, cut, androidx.compose.ui.graphics.PathOperation.Difference) }
            drawPath(moon, Color(0.95f, 0.82f, 0.6f))
        }
    }
}

/** 玻璃块打包给 GL（见 PondShaders.SURFACE_FS）：kind 0 regular / 1 clear / 2 挖孔（紧跟在它要挖的块后面） */
class GlassList {
    private val a = ArrayList<Float>()
    fun add(r: RectF, radius: Float, kind: Int, opacity: Float = 1f) {
        if (a.size >= 8 * 8) return
        a.addAll(listOf(r.left, r.top, r.width(), r.height(), radius, kind.toFloat(), opacity, 0f))
    }
    fun toArray() = a.toFloatArray()
}

@Suppress("unused") private val keepShadow = Modifier.shadow(0.dp)
