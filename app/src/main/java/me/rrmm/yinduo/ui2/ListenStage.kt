package me.rrmm.yinduo.ui2

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.res.ResourcesCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.R
import me.rrmm.yinduo.player.PlayerController
import me.rrmm.yinduo.player.PlayerUi
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 听歌模式（iOS ListenMode + LyricLid(forceFlow) + FoldCoverFlow，直板机竖屏 = 镜像排法）：
 * 不看鱼池（鱼池停画省电），整屏黑玻璃底随专辑主色泛光；歌词在上、CD 架在下贴着胶囊，
 * 正在放那张顶上伸出黑胶（放着 1/3、暂停收回到 1/6），专辑下面挂歌名歌手。
 * 手势：横拖 = 翻专辑（停手 6 秒回正在放的那首）；点中间那张 = 正在放的暂停 / 继续，别的就换过去播；
 * 在中间那张上往上滑 = 播放；歌词那一带上下滑 = 擦洗歌词，松手跳到那句。
 * 拖动时整排竖成书脊、一个书脊宽挪一张，松手边展开边滑到最近那张（排布见 CdShelf）。
 */
class ListenGeo(val w: Float, val h: Float, val pose: Pose = Pose.MIRROR) {
    /** MIRROR = 直板机（歌词在上、专辑在下）；STAGE = 折叠屏听歌（专辑在上、歌词在下）；FOLD = 上下半折叠的上半屏（歌词在两侧专辑让开的空档里） */
    enum class Pose { MIRROR, STAGE, FOLD }

    /** iOS FoldFlowLayout.size：整屏高扣掉底部信息条 96 */
    val areaH = max(120f, h - STRIP_H)
    /** iOS CDShelfGeometry */
    val side = when (pose) {
        Pose.MIRROR -> max(60f, min(w * 0.46f, areaH * 0.40f)) * 1.2f   // 专辑放大 1.2，贴下面靠近底栏
        Pose.STAGE -> max(60f, min(w * 0.46f, areaH * 0.40f))
        Pose.FOLD -> max(60f, min(areaH * 0.56f, w * 0.33f))
    }
    val gap = if (pose == Pose.MIRROR) 0.82f else 1f
    val cx = w / 2
    val cy = when (pose) {
        Pose.MIRROR -> areaH + 10 - CAPTION_H - side * 0.75f
        Pose.STAGE -> STAGE_TOP + max(0f, side * 0.33f - STAGE_TOP + 12) + side / 2   // 黑胶伸出 1/3 时顶上不出屏
        Pose.FOLD -> max(side / 2 + 8, areaH * 0.46f)
    }
    val reach = max(2, ceil((w / 2 / side - CdShelf.FIRST_GAP) / CdShelf.STEP).toInt() + 2)
    val centerRect get() = RectF(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
    /** FOLD：播放态两侧往外让多远（iOS FoldFlowModeRules.push） */
    val push = max(side * 0.5f, w * 0.45f / 2 + side * 0.32f - side * CdShelf.FIRST_GAP)
    /** FOLD：专辑掉进水里走多远 */
    val fallTo = areaH - cy + side * 0.2f
    val slotTop = when (pose) { Pose.MIRROR -> 80f; Pose.STAGE -> cy + side / 2 + CAPTION_H; Pose.FOLD -> cy - side / 2 }
    val slotH = when (pose) { Pose.MIRROR -> max(80f, cy - side / 2 - 16 - slotTop); Pose.STAGE -> max(80f, h - slotTop); Pose.FOLD -> side }
    val slotW = if (pose == Pose.FOLD) max(160f, min(w - 56, 2 * (side * CdShelf.FIRST_GAP + push - side * 0.32f) - 24)) else w - 56
    val lyricSlot: RectF get() = RectF(cx - slotW / 2, slotTop, cx + slotW / 2, slotTop + slotH)
    val focusX get() = cx
    val focusY = when (pose) {
        Pose.MIRROR -> slotTop + slotH * 0.2f
        Pose.STAGE -> slotTop + 34
        // iOS lyricFocusY：当前句 + 后两句整块在 [专辑上沿, 折痕] 里居中，不压过折痕
        Pose.FOLD -> { val lowest = h - 124; max(min(cy, lowest), min((slotTop + h) / 2 - 49, lowest)) }
    }
    fun fontSize(text: String, font: Typeface) = LyricMetrics.fit(text, font, 44f, slotW)

    companion object {
        const val STRIP_H = 96f; const val CAPTION_H = 86f; const val STAGE_TOP = 70f
        const val SCRUB_LINE_H = 46f; const val IDLE_MS = 6000L
    }
}

/** iOS GlassTint：封面平均色提饱和当「玻璃里的光」；太灰的给一点冷白 */
internal fun glassTint(bmp: Bitmap?): Color {
    if (bmp == null) return Color(0.3f, 0.3f, 0.3f)
    val one = Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0)
    val hsv = FloatArray(3); android.graphics.Color.colorToHSV(one, hsv)
    return if (hsv[1] < 0.12f) Color.hsv(216f, 0.08f, 0.85f) else Color.hsv(hsv[0], min(1f, hsv[1] * 1.6f + 0.15f), 0.9f)
}

@Composable
fun ListenStage(player: PlayerController, ui: PlayerUi, w: Float, h: Float, panelOpen: Boolean,
                pose: ListenGeo.Pose = ListenGeo.Pose.MIRROR, showLyrics: Boolean = true, flow: FoldFlow? = null, onSplash: () -> Unit = {}) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val brush = remember { ResourcesCompat.getFont(ctx, R.font.mashanzheng)!! }
    val round = remember { ResourcesCompat.getFont(ctx, R.font.zcoolxiaowei)!! }
    val g = remember(w, h, pose) { ListenGeo(w, h, pose) }
    val folded = pose == ListenGeo.Pose.FOLD
    val scope = rememberCoroutineScope()
    val uiNow by rememberUpdatedState(ui)

    // ---- 浏览态（iOS FoldFlowMode）：pos = 排子正对着第几张（小数 = 拖到一半） ----
    var browsing by remember { mutableStateOf(false) }
    var cursor by remember { mutableIntStateOf(max(0, ui.index)) }
    var pending by remember { mutableStateOf<Int?>(null) }
    var touch by remember { mutableIntStateOf(0) }
    val pos = remember { Animatable(max(0, ui.index).toFloat()) }
    val stack = remember { Animatable(0f) }
    val view = androidx.compose.ui.platform.LocalView.current
    val settle = spring<Float>(dampingRatio = 1f, stiffness = 131f)   // iOS response 0.55 临界阻尼
    // 只是队尾接了新歌：不打断正在翻的位置
    var shown by remember { mutableStateOf(ui.queue) }
    LaunchedEffect(ui.queue) {
        val old = shown; shown = ui.queue
        if (old.isNotEmpty() && ui.queue.size >= old.size && ui.queue.subList(0, old.size) == old) return@LaunchedEffect
        browsing = false; pending = null; pos.snapTo(max(0, uiNow.index).toFloat())
    }
    val near = pos.value.roundToInt()
    LaunchedEffect(near, browsing, ui.queue.size) { if (browsing) player.browseAhead(near) }   // 翻到后面提前续歌
    LaunchedEffect(ui.index) { if (ui.index == pending) pending = null }
    LaunchedEffect(pending) { if (pending != null) { delay(1500); pending = null } }
    LaunchedEffect(ui.index, browsing, pending) { if (!browsing && pending == null && ui.index >= 0) pos.animateTo(ui.index.toFloat(), settle) }
    // 停手 6 秒：回正在放的那首
    // 半折叠：滑到哪停哪，不自动回；翻的时候歌词藏起来，中间那张浮上来
    LaunchedEffect(browsing) { flow?.browsing = browsing }
    androidx.compose.runtime.DisposableEffect(flow) { onDispose { flow?.browsing = false } }
    val spread by animateFloatAsState(if (folded && !browsing) 1f else 0f, spring(dampingRatio = 0.86f, stiffness = 158f), label = "spread")
    val drop = remember { Animatable(0f) }
    var falling by remember { mutableStateOf(false) }
    val travel = max(120f, h * 0.45f)
    LaunchedEffect(browsing, touch, folded) { if (browsing && !folded) { delay(ListenGeo.IDLE_MS); browsing = false; android.util.Log.i("YinDuo", "听歌模式 浏览超时，回正在放的第 ${uiNow.index} 首") } }

    fun vinylPlay(toggle: Boolean) {
        val u = uiNow
        val cur = if (browsing) cursor else u.index
        val target = cur.takeIf { it in u.queue.indices && it != u.index }
        android.util.Log.i("YinDuo", "听歌模式 ${if (toggle) "点" else "上滑"}中间那张 光标=$cur 正在放=${u.index} → ${if (target != null) "换到第 $target 首" else if (toggle) (if (u.playing) "暂停" else "继续") else "播放"}")
        view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        if (target == null) { if (toggle || !u.playing) player.toggle() }
        else { pending = target; player.jump(target) }
        browsing = false
    }

    // ---- 歌词时间轴 ----
    val lines = remember(ui.lyrics, ui.durationMs) { StageLine.from(ui.lyrics, ui.durationMs / 1000.0) }
    var scrubIdx by remember { mutableStateOf<Int?>(null) }
    var frame by remember { mutableLongStateOf(0L) }
    var anchorPos by remember { mutableLongStateOf(0L) }
    var anchorAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { t -> if (t - last >= (if (panelOpen) 66_000_000L else 33_000_000L)) { last = t; frame = t } }
            if (!uiNow.playing) delay(100)
        }
    }
    fun timeNow(now: Long): Double {
        val u = uiNow
        if (u.positionMs != anchorPos || !u.playing) { anchorPos = u.positionMs; anchorAt = now }
        return (u.positionMs + if (u.playing) (now - anchorAt) / 1_000_000 else 0) / 1000.0
    }

    // ---- 黑玻璃底：跟排子正对的那张的封面主色 ----
    val centerIdx = pos.value.roundToInt()
    val centerUrl = ui.queue.getOrNull(centerIdx)?.cover
    var tintRaw by remember { mutableStateOf(Color(0.3f, 0.3f, 0.3f)) }
    LaunchedEffect(centerUrl) {
        val r = centerUrl?.let { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(it).size(64).allowHardware(false).build()) }
        tintRaw = glassTint(((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap)
    }
    val tint by animateColorAsState(tintRaw, tween(800), label = "tint")

    Box(Modifier.size(w.dp, h.dp).semantics { contentDescription = "listenStage" }
        .drawBehind {
            val m = max(size.width, size.height)
            drawRect(Color(0xFF060606))
            drawRect(Brush.radialGradient(listOf(tint.copy(alpha = 0.42f), tint.copy(alpha = 0.12f), Color.Transparent),
                Offset(size.width * 0.5f, size.height * 0.18f), m * 0.75f))
            drawRect(Brush.radialGradient(listOf(tint.copy(alpha = 0.16f), Color.Transparent), Offset(size.width * 0.5f, size.height * 1.05f), m * 0.6f))
            drawRect(Brush.horizontalGradient(listOf(tint.copy(alpha = 0.10f), Color.Transparent, tint.copy(alpha = 0.10f))))
            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.05f), Color.Transparent, Color.Black.copy(alpha = 0.3f))))
        }
        .pointerInput(g) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (falling) return@awaitEachGesture
                val sx = down.position.x / density; val sy = down.position.y / density
                val onCenter = RectF(g.centerRect).apply { inset(-12f, -12f) }.contains(sx, sy)
                val inLyric = g.lyricSlot.contains(sx, sy)
                var axis: Boolean? = null      // true = 横向
                var scrub = false; var scrubBase = 0; var dragBase = 0f; var stackBase = 0f
                val pitch = CdShelf(g.side, 1f).stackPitch
                var dx = 0f; var dy = 0f
                val t0 = System.currentTimeMillis()
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    dx = (c.position.x - down.position.x) / density; dy = (c.position.y - down.position.y) / density
                    if (!c.pressed) break
                    if (axis == null) {
                        if (max(abs(dx), abs(dy)) < 10f) continue
                        axis = abs(dx) > abs(dy)
                        if (axis == false && inLyric && showLyrics && !browsing && lines.isNotEmpty()) {
                            // 歌词那一带上下滑 = 擦洗歌词
                            scrub = true
                            val t = uiNow.positionMs / 1000.0
                            scrubBase = (lines.indexOfFirst { t < it.end }.takeIf { it >= 0 } ?: (lines.size - 1))
                            scrubIdx = scrubBase
                        } else if (axis == true && uiNow.queue.isNotEmpty()) {
                            if (!browsing) { cursor = max(0, uiNow.index); browsing = true }
                            dragBase = pos.value; stackBase = stack.value; touch++
                        }
                    }
                    c.consume()
                    if (folded && axis == false && browsing && onCenter) { val v = (dy / travel).coerceIn(0f, 1f); scope.launch { drop.snapTo(v) } }
                    if (scrub) {
                        val want = (scrubBase - (dy / ListenGeo.SCRUB_LINE_H).roundToInt()).coerceIn(0, lines.size - 1)
                        if (want != scrubIdx) scrubIdx = want
                    } else if (axis == true && browsing) {
                        val n = uiNow.queue.size
                        val p = dragBase + CdShelf.shift(dx, stackBase, pitch, dragBase, n); val k = CdShelf.stackAt(dx, stackBase)
                        scope.launch { pos.snapTo(p) }; scope.launch { stack.snapTo(k) }
                    }
                }
                when {
                    scrub -> {
                        scrubIdx?.let { i -> lines.getOrNull(i)?.let { player.seekTo((it.start * 1000).toLong()); android.util.Log.i("YinDuo", "听歌模式 擦洗歌词 跳到第 $i 句 ${it.start}s") } }
                        scrubIdx = null
                    }
                    axis == true && browsing -> {
                        val n = uiNow.queue.size
                        val target = (dragBase + CdShelf.shift(dx, stackBase, pitch, dragBase, n)).roundToInt().coerceIn(0, max(0, n - 1))
                        cursor = target; touch++
                        android.util.Log.i("YinDuo", "听歌模式 翻到第 $target 张《${uiNow.queue.getOrNull(target)?.name}》")
                        // 位置和收拢用同一根弹簧：边滑边展开
                        scope.launch { pos.animateTo(target.toFloat(), settle) }; scope.launch { stack.animateTo(0f, settle) }
                    }
                    // 半折叠：翻着的时候把中间那张往下拉，掉过折痕落进水里就放它
                    folded && axis == false -> if (browsing && onCenter) {
                        if (dy >= 70 && dy > abs(dx) * 1.2f) {
                            falling = true
                            scope.launch {
                                drop.animateTo(1f, tween(240)); onSplash(); vinylPlay(toggle = false)
                                delay(600); drop.snapTo(0f); falling = false
                            }
                        } else scope.launch { drop.animateTo(0f, settle) }
                    }
                    // 在中间那张上滑 = 播放（盒子不动，黑胶伸出来）：专辑在下往上滑，专辑在上往下滑
                    axis == false && onCenter -> { if (abs(dy) > 40 && (dy < 0) == (pose == ListenGeo.Pose.MIRROR) && abs(dy) > abs(dx) * 1.2f) vinylPlay(toggle = false) }
                    axis == null && System.currentTimeMillis() - t0 < 500 -> {
                        if (g.centerRect.contains(sx, sy) && (!folded || browsing)) vinylPlay(toggle = !folded)
                        else if (browsing) { browsing = false; android.util.Log.i("YinDuo", "听歌模式 点空白，回正在放的那首") }
                    }
                }
            }
        }) {

        // ---- 歌词（当前句逐字 + 后三句排队；直板机在上） ----
        if (showLyrics) Canvas(Modifier.fillMaxSize()) {
            val now = frame
            val t = scrubIdx?.let { lines.getOrNull(it)?.start?.plus(0.02) } ?: timeNow(now)
            drawIntoNative { c ->
                c.save(); c.scale(density, density)
                drawStageLyrics(c, lines, t, g, brush, null, uiNow.queue.isNotEmpty())
                c.restore()
            }
        }

        // ---- CD 架 ----
        Box(Modifier.fillMaxSize().clipToBounds()) {
            CdRow(ui, pos.value, stack.value, g.side, g.cx, g.cy, w, g.reach, g.gap, h - ListenGeo.STRIP_H - (g.cy + g.side / 2) - 6, round,
                drop = drop.value, lift = -g.fallTo, spread = spread, push = g.push, reflect = pose != ListenGeo.Pose.MIRROR)
        }
        // 无障碍 / 自测用的状态节点
        Box(Modifier.size(1.dp).semantics { contentDescription = "listenState:center=$centerIdx,playing=${ui.index},browsing=$browsing,stack=${"%.2f".format(stack.value)},scrub=${scrubIdx ?: -1}" })
    }
}

/** 当前句逐字 + 后三句排队（听歌模式和半折叠上半屏共用）。canvas 已按 density 缩放。 */
internal fun drawStageLyrics(c: android.graphics.Canvas, lines: List<StageLine>, t: Double, g: ListenGeo, brush: Typeface, ink: CoverInk?, hasSong: Boolean) {
    if (lines.isEmpty()) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = brush; textSize = 28f; color = withAlpha(android.graphics.Color.WHITE, 0.75f); textAlign = Paint.Align.CENTER; setShadowLayer(blurR(3f), 0f, 1f, black(0.75f)) }
        if (hasSong) c.drawText("暂无歌词", g.focusX, g.focusY + 10, p)
    } else {
        val lc = lidContext(lines, t)
        val stage = lines.indexOfFirst { t < it.end }.takeIf { it >= 0 } ?: lines.size
        val e = lc.rise.toFloat()
        // 后三句：上一句唱完时整列往上顶一格
        for (k in min(lines.size, stage + 1) until min(lines.size, stage + 4)) {
            val slot = (k - stage - 1).toFloat()
            val y = g.focusY + 62 + 46f * (slot + 1 - e)
            val op = when (slot) { 0f -> 0.5f - 0.2f * (1 - e); 1f -> 0.3f + 0.2f * (1 - e); else -> 0.3f * (1 - e) }
            val text = lines[k].text
            var fs = g.fontSize(text, brush) * 0.55f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = brush; textSize = fs; textAlign = Paint.Align.CENTER }
            val tw = p.measureText(text)
            if (tw > g.lyricSlot.width()) { fs = max(fs * 0.5f, fs * g.lyricSlot.width() / tw); p.textSize = fs }
            p.color = withAlpha(android.graphics.Color.WHITE, op); p.setShadowLayer(blurR(3f), 0f, 1f, black(0.6f * min(1f, op * 2)))
            val fm = p.fontMetrics
            c.drawText(text, g.focusX, y - (fm.ascent + fm.descent) / 2, p)
        }
        val k = lc.current ?: lc.upcoming
        if (k != null) {
            val text = lines[k].text
            // iOS KaraokeLid 舞台态：从下一句的位置（焦点下 62）顶上来，0.55 → 1 倍
            drawKaraoke(c, text, brush, g.fontSize(text, brush), g.focusX, g.focusY + 62 * (1 - e),
                if (lc.current == null) 0.0 else lc.progress, 0.55f + 0.45f * e, 0.5f + 0.5f * e, ink)
        }
    }
}

/** iOS FlowVinyl：黑胶（6 圈纹 + 一道反光）中间贴封面 */
@Composable
internal fun FlowVinyl(url: String?, side: Float, modifier: Modifier = Modifier) {
    val d = side * 0.92f
    Box(modifier.size(side.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Canvas(Modifier.size(d.dp)) {
            val r = size.minDimension / 2
            drawCircle(Color(0xFF0F0F0F), r)
            for (k in 0 until 6) drawCircle(Color.White.copy(alpha = 0.06f), r - size.minDimension * (0.05f + k * 0.05f), style = Stroke(0.6f * density))
            drawCircle(Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.14f), Color.Transparent, Color.Transparent, Color.White.copy(alpha = 0.1f), Color.Transparent)), r)
        }
        CoverThumb(url, d * 0.36f)
        Box(Modifier.size((d * 0.04f).dp).background(Color(0xFF0D0D0D), CircleShape))
    }
}
