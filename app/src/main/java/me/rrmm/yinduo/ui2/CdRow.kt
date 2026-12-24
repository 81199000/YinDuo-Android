package me.rrmm.yinduo.ui2

import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.res.ResourcesCompat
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

/** 一整排立着的专辑（iOS FoldCoverFlow）：听歌模式和鱼池专辑架共用。drop = 中间那张往上掉进水里的进度，lift = 掉到底走多远（dp）。 */
@Composable
internal fun CdRow(ui: PlayerUi, position: Float, stack: Float, side: Float, cx: Float, cy: Float, w: Float, reach: Int, gap: Float, capRoom: Float,
                   round: Typeface, drop: Float = 0f, lift: Float = 0f,
                   /** 半折叠播放态：中间那张沉下去、两侧往外让 push（0…1） */ spread: Float = 0f, push: Float = 0f,
                   /** 黑玻璃台面上的倒影 */ reflect: Boolean = false) {
    val density = LocalDensity.current.density
    val view = LocalView.current
    val n = ui.queue.size; val centerIdx = position.roundToInt()
    val peek by animateFloatAsState(if (ui.playing) 1f / 3 else 1f / 6, spring(dampingRatio = 0.8f, stiffness = 158f), label = "vinyl")
    val shelf = CdShelf(side, stack, gap); val many = shelf.reach(w, reach)
    // 每过一张轻震一下（收拢态拖动 / 松手滑行都算）
    var lastTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(centerIdx) { val now = System.currentTimeMillis(); if (stack > 0.02f && now - lastTick > 33) { lastTick = now; view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } }
    val paper = remember { CdFinish.paper.asImageBitmap() }; val shadow = remember { CdFinish.shadow.asImageBitmap() }
    if (n > 0) for (i in max(0, centerIdx - many)..min(n - 1, centerIdx + many)) key(i) {
        val d = i - position
        val song = ui.queue[i]
        val sink = if (i == centerIdx) max(drop, spread) else 0f
        val fall = if (sink <= 0f) Modifier else Modifier.graphicsLayer { translationY = (spread * side * 0.35f - lift * drop) * density; scaleX = 1 - 0.4f * sink; scaleY = scaleX; alpha = 1 - sink * sink }
        Box(Modifier.zIndex(-abs(d) + d * 1e-4f).offset((cx - side / 2 + shelf.offsetX(d) + (if (i == centerIdx) 0f else d.coerceIn(-1f, 1f) * push * spread)).dp, (cy - side / 2).dp).size(side.dp).then(fall)) {
            if (reflect && sink < 0.05f && shelf.coverShown(d)) Box(Modifier.offset(y = (side + 1).dp).size(side.dp).mirrorFade(shelf.cameraX(d)).project(shelf.cover(d))) {
                CoverThumb(song.cover, side, round = false, corner = 2f)
            }
            if (shelf.coverShown(d)) Box(Modifier.size(side.dp).project(shelf.cover(d))) {
                // 正在放那张从盒子顶上伸出黑胶
                if (i == ui.index) FlowVinyl(song.cover, side, Modifier.offset(y = (-side * 0.92f * peek).dp))
                Canvas(Modifier.size(side.dp)) {
                    val e = (size.width * 0.24f).roundToInt(); val full = size.width.roundToInt() + e * 2
                    drawImage(shadow, dstOffset = IntOffset(-e, -e), dstSize = IntSize(full, full))
                }
                CoverThumb(song.cover, side, round = false, corner = 2f)
                val a = abs(d); val dim = min(0.25f, min(1f, a) * 0.04f + max(0f, a - 1) * 0.03f)
                if (dim > 0.004f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
                Image(paper, null, Modifier.fillMaxSize())
            }
            val facing = shelf.spineFacing(d)
            if (facing > 0.035f) CdSpine(song.cover, if (song.artistText.isEmpty()) song.name else "${song.name}   ${song.artistText}", shelf.thickness, side, facing, Modifier.project(shelf.spine(d)))
        }
    }
    // 歌名单独一层，每个 key 固定只出一个节点：和专辑混在同一个 key 里时节点数忽多忽少，快速翻动会留下一张删不掉的残影
    if (n > 0) for (i in max(0, centerIdx - 1)..min(n - 1, centerIdx + 1)) key("caption", i) { Box {
        val d = i - position; val song = ui.queue[i]; val sink = if (i == centerIdx) max(drop, spread) else 0f
        // 歌名歌手挂在专辑下沿（离中间越远越淡）；收拢时换成钉在正中间那一行，显示正对着的那张
        val tucked = min(1f, stack * 2).coerceAtLeast(0f); val picked = i == centerIdx && tucked > 0.01f
        val op = (if (picked) max(tucked, max(0f, 1 - abs(d))) else max(0f, 1 - abs(d)) * (1 - tucked)) * (1 - sink) * (1 - spread)
        if (op > 0.01f) {
            val capW = max(160f, min(w - 48f, side * 1.6f))
            val cap = remember(song.key, capW) { CoverCaption.render(song.name, song.artistText, round, capW, density, center = true) }
            if (cap != null) {
                val k = (max(0f, capRoom) / cap.h).coerceIn(0.4f, 0.75f)
                Image(cap.bitmap.asImageBitmap(), null, Modifier
                    .offset((cx + (if (picked) shelf.offsetX(d) * (1 - tucked) else shelf.offsetX(d)) - cap.w * k / 2).dp, (cy + side / 2 + 6).dp).size((cap.w * k).dp, (cap.h * k).dp)
                    .alpha(op).semantics { contentDescription = if (abs(d) < 0.5f) "listenCaption:${song.name}" else "listenCaptionSide" })
            }
        }
    } }
}

/** 倒影：上下翻过来，越往下越淡。3D 变换后会画到方框外面，图层横向放宽；camX = 收拢时整排挪出去的距离（dp）。 */
private fun Modifier.mirrorFade(camX: Float): Modifier = drawWithContent {
    val c = drawContext.canvas.nativeCanvas; val x = camX * density; val sw = size.width; val sh = size.height
    val l = x - sw * 0.7f; val r = x + sw * 1.7f
    c.saveLayer(l, 0f, r, sh, null)
    c.save(); c.scale(1f, -1f, sw / 2, sh / 2); drawContent(); c.restore()
    c.drawRect(l, 0f, r, sh, android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, 0f, 0f, sh, intArrayOf(black(0.62f), black(0.3f), black(0.08f), 0), floatArrayOf(0f, 0.22f, 0.5f, 0.72f), android.graphics.Shader.TileMode.CLAMP)
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    })
    c.restore()
}

/** 鱼池专辑架的位置（iOS FlatShelfPicker 直板机）：半屏高的一块贴着胶囊，专辑下面留出歌名歌手。单位 dp。 */
class PondShelfGeo(w: Float, h: Float, dockTop: Float) {
    val panelH = h * 0.5f
    val side = max(60f, min(panelH * 0.56f, w * 0.33f))
    private val inPanel = max(side / 2 + 8, panelH * 0.46f)
    private val lift = max(0f, h - panelH + (panelH + 96) * 0.46f + side / 2 + 66 - dockTop)
    val cx = w / 2
    val cy = h - panelH - lift + inPanel
    val reach = max(2, ceil((w / 2 / side - CdShelf.FIRST_GAP) / CdShelf.STEP).toInt() + 2)
    val capRoom = panelH - 96 - (inPanel + side / 2) - 6
    /** 往上划多远算完全掉下去。 */
    val travel = max(120f, (panelH + 96) * 0.45f)
    val center get() = RectF(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
}

/**
 * 点水底封面，从水里捞出专辑架（iOS FlatShelfPicker）：左右翻，点中间那张或往上划 = 播放，点空白 / 停手 6 秒 = 沉回去。
 * onSplash：专辑落进水里那一下。
 */
@Composable
fun PondShelf(player: PlayerController, ui: PlayerUi, w: Float, h: Float, dockTop: Float, onSplash: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current; val density = LocalDensity.current.density; val view = LocalView.current
    val round = remember { ResourcesCompat.getFont(ctx, R.font.zcoolxiaowei)!! }
    val g = remember(w, h, dockTop) { PondShelfGeo(w, h, dockTop) }
    val scope = rememberCoroutineScope()
    val uiNow by rememberUpdatedState(ui); val close by rememberUpdatedState(onClose)
    val rise = remember { Animatable(0f) }; val stack = remember { Animatable(0f) }; val drop = remember { Animatable(0f) }
    val pos = remember { Animatable(max(0, ui.index).toFloat()) }
    var touch by remember { mutableIntStateOf(0) }
    var leaving by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val settle = spring<Float>(dampingRatio = 1f, stiffness = 131f)
    LaunchedEffect(Unit) { rise.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 158f)) }
    val near = pos.value.roundToInt()
    LaunchedEffect(near, ui.queue.size) { player.browseAhead(near) }   // 翻到后面提前续歌
    LaunchedEffect(leaving) { if (leaving) { rise.animateTo(0f, tween(400)); close() } }
    LaunchedEffect(touch) { delay(ListenGeo.IDLE_MS); if (!busy) { android.util.Log.i("YinDuo", "专辑架 停手 6 秒，沉回去"); leaving = true } }

    fun start(i: Int) { val u = uiNow; if (i in u.queue.indices && i != u.index) player.jump(i) else if (!u.playing) player.toggle() }

    Box(Modifier.fillMaxSize().semantics { contentDescription = "pondShelf" }.pointerInput(g) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (leaving || busy) return@awaitEachGesture
            val sx = down.position.x / density; val sy = down.position.y / density
            val onCenter = g.center.apply { inset(-12f, -12f) }.contains(sx, sy)
            val pitch = CdShelf(g.side, 1f, 1f).stackPitch
            var axis: Boolean? = null; var dx = 0f; var dy = 0f; var dragBase = 0f; var stackBase = 0f
            val t0 = System.currentTimeMillis(); touch++
            while (true) {
                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                dx = (c.position.x - down.position.x) / density; dy = (c.position.y - down.position.y) / density
                if (!c.pressed) break
                if (axis == null) { if (max(abs(dx), abs(dy)) < 10f) continue; axis = abs(dx) > abs(dy); dragBase = pos.value; stackBase = stack.value }
                c.consume(); touch++
                if (axis == true) {
                    val p = dragBase + CdShelf.shift(dx, stackBase, pitch, dragBase, uiNow.queue.size); val k = CdShelf.stackAt(dx, stackBase)
                    scope.launch { pos.snapTo(p) }; scope.launch { stack.snapTo(k) }
                } else if (onCenter) {
                    val v = (-dy / g.travel).coerceIn(0f, 1f)
                    // 拉过「松手就掉」那条线时轻震一下
                    if (drop.value * g.travel < DROP && v * g.travel >= DROP) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    scope.launch { drop.snapTo(v) }
                }
            }
            val at = pos.value.roundToInt().coerceIn(0, max(0, uiNow.queue.size - 1))
            when {
                axis == true -> {
                    val target = (dragBase + CdShelf.shift(dx, stackBase, pitch, dragBase, uiNow.queue.size)).roundToInt().coerceIn(0, max(0, uiNow.queue.size - 1))
                    android.util.Log.i("YinDuo", "专辑架 翻到第 $target 张《${uiNow.queue.getOrNull(target)?.name}》")
                    scope.launch { pos.animateTo(target.toFloat(), settle) }; scope.launch { stack.animateTo(0f, settle) }
                }
                axis == false && onCenter && -dy >= DROP && -dy > abs(dx) * 1.2f -> {
                    busy = true
                    android.util.Log.i("YinDuo", "专辑架 上划落水，播第 $at 首")
                    scope.launch {
                        drop.animateTo(1f, tween(260, easing = CubicBezierEasing(0.5f, 0f, 0.9f, 0.6f)))
                        onSplash(); view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); start(at); leaving = true
                    }
                }
                axis == false -> scope.launch { drop.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 224f)) }
                System.currentTimeMillis() - t0 < 500 -> if (g.center.contains(sx, sy)) {
                    // 先换歌让黑胶伸出来，停一会儿再沉回去
                    busy = true
                    android.util.Log.i("YinDuo", "专辑架 点中间那张，播第 $at 首")
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); start(at)
                    scope.launch { delay(1500); leaving = true }
                } else { android.util.Log.i("YinDuo", "专辑架 点空白，沉回去"); leaving = true }
            }
        }
    }) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = rise.value.coerceIn(0f, 1f); translationY = (1 - rise.value) * g.panelH * 0.6f * density }) {
            CdRow(ui, pos.value, stack.value, g.side, g.cx, g.cy, w, g.reach, 1f, g.capRoom, round, drop.value, g.cy + g.side * 0.7f)
        }
    }
}

private const val DROP = 70f
