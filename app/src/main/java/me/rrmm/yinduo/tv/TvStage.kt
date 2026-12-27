package me.rrmm.yinduo.tv

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay
import me.rrmm.yinduo.R
import me.rrmm.yinduo.player.PlayMode
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.ui2.CdRow
import me.rrmm.yinduo.ui2.CdShelf
import me.rrmm.yinduo.ui2.CenterLyric
import me.rrmm.yinduo.ui2.CoverThumb
import me.rrmm.yinduo.ui2.CyanC
import me.rrmm.yinduo.ui2.FlowVinyl
import me.rrmm.yinduo.ui2.LiveSettings
import me.rrmm.yinduo.ui2.LyricMetrics
import me.rrmm.yinduo.ui2.PinkC
import me.rrmm.yinduo.ui2.PlatformBrand
import me.rrmm.yinduo.ui2.StageLine
import me.rrmm.yinduo.ui2.black
import me.rrmm.yinduo.ui2.blurR
import me.rrmm.yinduo.ui2.drawKaraoke
import me.rrmm.yinduo.ui2.glassTint
import me.rrmm.yinduo.ui2.lidContext
import me.rrmm.yinduo.ui2.project
import me.rrmm.yinduo.ui2.pt
import me.rrmm.yinduo.ui2.w
import me.rrmm.yinduo.ui2.withAlpha
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 电视画面固定按 960×540 排，TvRoot 里按屏幕宽度换算密度。 */
private const val W = 960f
private const val LEFT = 55f
private const val RIGHT = 920f
private const val COVER = 220f
private const val SHELF_SIDE = 230f
private const val SHELF_CY = 262f
private const val LYRIC_X = 570f
private const val LYRIC_W = 400f

internal fun clock(ms: Long): String { val s = max(0L, ms) / 1000; return "%d:%02d".format(s / 60, s % 60) }
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** 播放器大约半秒才报一次位置，中间按时间往前推。 */
private class PlayClock {
    private var pos = -1L; private var at = 0L
    fun ms(u: PlayerUi, nanos: Long): Long {
        if (u.positionMs != pos || !u.playing) { pos = u.positionMs; at = nanos }
        return u.positionMs + if (u.playing) max(0L, nanos - at) / 1_000_000 else 0
    }
}

/**
 * 电视听歌画面：左封面黑胶、中间歌词、右边接下来的专辑、底下一条进度。
 * [pond] 不为空时底下是鱼池：封面、歌名沉在水里，这里只画歌词、进度条和专辑架。
 * 焦点在哪层由 [st] 决定：选专辑时专辑架放大、歌词变暗；调进度时进度条变粗、按钮排露出来。这里不处理按键。
 */
@Composable
internal fun TvStage(ui: PlayerUi, st: TvState, showHint: Boolean, canPond: Boolean, pond: TvPondState?) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val face = remember(LiveSettings.font) { LiveSettings.font.face(ctx) }
    val round = remember { ResourcesCompat.getFont(ctx, R.font.zcoolxiaowei)!! }
    val uiNow by rememberUpdatedState(ui)
    val inShelf = st.layer == TvLayer.SHELF
    val inBar = st.layer == TvLayer.PROGRESS || st.layer == TvLayer.BUTTONS
    val shelf = animateFloatAsState(if (inShelf) 1f else 0f, tween(260), label = "shelf")
    val bar = animateFloatAsState(if (inBar) 1f else 0f, tween(200), label = "bar")

    val playClock = remember { PlayClock() }
    var nowMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { t -> if (t - last >= 32_000_000L) { last = t; nowMs = playClock.ms(uiNow, t) } }
            if (!uiNow.playing) delay(100)
        }
    }

    // 专辑架：进来先对准正在放的那张，再跟着光标走
    val pos = remember { Animatable(max(0, ui.index).toFloat()) }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(inShelf, st.cursor) {
        if (!inShelf) { opened = false; return@LaunchedEffect }
        if (!opened) { opened = true; pos.snapTo(max(0, uiNow.index).toFloat()) }
        pos.animateTo(st.cursor.toFloat(), spring(dampingRatio = 1f, stiffness = 220f))
    }

    val tintUrl = ui.queue.getOrNull(if (inShelf) st.cursor else ui.index)?.cover
    var tintRaw by remember { mutableStateOf(Color(0.3f, 0.3f, 0.3f)) }
    LaunchedEffect(tintUrl) {
        delay(150)   // 连翻时不逐张取色
        val r = tintUrl?.let { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(it).size(64).allowHardware(false).build()) }
        tintRaw = glassTint(((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap)
    }
    val tint by animateColorAsState(tintRaw, tween(800), label = "tint")

    Box(Modifier.fillMaxSize().semantics { contentDescription = "tvStage" }.drawBehind {
        if (pond != null) { drawRect(Color.Black.copy(alpha = 0.55f * shelf.value)); return@drawBehind }
        drawRect(Color(0xFF07080C))
        drawRect(Brush.radialGradient(listOf(tint.copy(alpha = 0.38f), Color.Transparent), Offset(size.width * 0.22f, size.height * 0.46f), size.width * 0.57f))
        drawRect(Brush.radialGradient(listOf(tint.copy(alpha = 0.22f), Color.Transparent), Offset(size.width * 0.82f, size.height * 0.6f), size.width * 0.52f))
    }) {
        val song = ui.current
        if (song == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(if (ui.feedLoading) "正在拉取歌曲…" else "还没有在放的歌", fontSize = pt(34f), fontWeight = FontWeight.Bold, color = Color.White)
                Text("按「上」键选歌或登录，按「确定」直接播放推荐", fontSize = pt(18f), color = w(0.65f))
            }
            return@Box
        }

        val lines = remember(ui.lyrics, ui.durationMs) { StageLine.from(ui.lyrics, ui.durationMs / 1000.0) }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - 0.88f * shelf.value }) {
            val t = nowMs / 1000.0
            val c = drawContext.canvas.nativeCanvas
            c.save(); c.scale(density, density)
            if (ui.fail == null) when {
                pond == null -> drawTvLyrics(c, lines, t, face)
                st.layer != TvLayer.PICKER -> pond.drawLyrics(c, lines, t, face)   // 鱼池停着时字先别往里掉
            }
            c.restore()
        }

        ui.fail?.let { (title, why) ->
            Column(Modifier.offset((LYRIC_X - 190).dp, 170.dp).width(380.dp).graphicsLayer { alpha = 1f - shelf.value }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, fontSize = pt(24f), fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(why, fontSize = pt(16f), color = w(0.7f), textAlign = TextAlign.Center)
                Text("右 下一首　　确定 再试一次", fontSize = pt(14f), color = w(0.5f))
            }
        }

        if (pond == null) Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - shelf.value }) {
            val peek by animateFloatAsState(if (ui.playing) 0.37f else 0.15f, spring(dampingRatio = 0.8f, stiffness = 158f), label = "vinyl")
            Box(Modifier.offset(LEFT.dp, 126.dp).size(COVER.dp)) {
                FlowVinyl(song.cover, COVER, Modifier.graphicsLayer { translationX = COVER * peek * density })
                CoverThumb(song.cover, COVER, round = false, corner = 13f)
            }
            Column(Modifier.offset(LEFT.dp, 362.dp).width(300.dp)) {
                Text(song.name, fontSize = pt(28f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val from = PlatformBrand.short((ui.usingPlatform ?: song.platform).tag)
                Text("${song.artistText} · $from", fontSize = pt(16f), color = w(0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
            val next = ui.queue.drop(ui.index + 1).take(3)
            for (i in next.indices.reversed()) Box(Modifier.offset((790 + i * 24).dp, 165.dp).size(150.dp).graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0.5f); rotationY = -58f; cameraDistance = 30f; alpha = 1f - i * 0.22f
            }) { CoverThumb(next[i].cover, 150f, round = false, corner = 11f) }
            if (next.isNotEmpty()) Column(Modifier.offset((RIGHT - 150).dp, 356.dp).width(150.dp), horizontalAlignment = Alignment.End) {
                Text("接下来", fontSize = pt(14f), color = w(0.5f))
                Text(next[0].name, fontSize = pt(15f), color = w(0.7f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
            }
        }

        val shelfUp by remember { derivedStateOf { shelf.value > 0.01f } }
        if (shelfUp) TvShelf(ui, pos.value, st.cursor, round) { shelf.value }

        TvBar(ui, st, if (canPond) pond != null else null, { nowMs }, { bar.value }, { shelf.value })

        if (showHint && st.layer == TvLayer.PLAYING) Text("左右 切歌　　上 选专辑　　下 进度条" + (if (canPond) "、" + (if (pond == null) "鱼池" else "听歌模式") else "") + "　　长按确定 菜单", fontSize = pt(14f), color = w(0.6f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp))
    }
}

@Composable
private fun TvShelf(ui: PlayerUi, pos: Float, cursor: Int, round: Typeface, shown: () -> Float) {
    Box(Modifier.fillMaxSize().graphicsLayer { val s = shown(); alpha = s; scaleX = 0.86f + 0.14f * s; scaleY = scaleX }) {
        CdRow(ui, pos.coerceIn(0f, max(0, ui.queue.size - 1).toFloat()), 0f, SHELF_SIDE, W / 2, SHELF_CY, W, 7, 1f, 96f, round)
        // 亮边跟封面一样带一点倾斜
        val frame = remember { CdShelf(SHELF_SIDE, 0f, 1f).cover(0f) }
        Box(Modifier.offset((W / 2 - SHELF_SIDE / 2).dp, (SHELF_CY - SHELF_SIDE / 2).dp).size(SHELF_SIDE.dp).project(frame).border(4.dp, Color.White, RoundedCornerShape(4.dp)))
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${min(cursor + 1, ui.queue.size)} / ${ui.queue.size}" + if (cursor == ui.index) "　正在放" else "", fontSize = pt(15f), color = w(0.75f))
            Text("确定 播放　　上 选歌页　　返回 回到正在放的", fontSize = pt(14f), color = w(0.5f), modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** 进度条和按钮排。平时只是一条细线。[inPond] 为空 = 这台电视不开放鱼池。 */
@Composable
private fun TvBar(ui: PlayerUi, st: TvState, inPond: Boolean?, now: () -> Long, open: () -> Float, shelf: () -> Float) {
    val dur = ui.durationMs
    val seek by rememberUpdatedState(st.seekMs)
    val on = st.layer == TvLayer.PROGRESS
    val elapsed by remember(dur) { derivedStateOf { (seek ?: now()).coerceIn(0L, max(0L, dur)) / 1000 } }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - shelf() }) {
        Canvas(Modifier.fillMaxSize()) {
            val o = open(); val l = mix(LEFT, LEFT + 60, o).dp.toPx(); val r = mix(RIGHT, RIGHT - 60, o).dp.toPx()
            val y = mix(490f, 450f, o).dp.toPx(); val th = mix(4f, if (on) 10f else 6f, o).dp.toPx()
            val p = if (dur > 0) ((seek ?: now()).toFloat() / dur).coerceIn(0f, 1f) else 0f
            val rad = CornerRadius(th / 2)
            drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(l, y - th / 2), Size(r - l, th), rad)
            drawRoundRect(if (on) CyanC else Color.White.copy(alpha = 0.85f), Offset(l, y - th / 2), Size((r - l) * p, th), rad)
            if (o > 0.02f && on) drawCircle(Color.White, 10.dp.toPx() * o, Offset(l + (r - l) * p, y))
        }
        val shown by remember { derivedStateOf { open() > 0.02f } }
        if (!shown) return@Box
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = open() }) {
            Text(clock(elapsed * 1000), fontSize = pt(15f), color = w(0.8f), modifier = Modifier.offset(LEFT.dp, 440.dp).semantics { contentDescription = "tvElapsed" })
            Text(clock(dur), fontSize = pt(15f), color = w(0.8f), textAlign = TextAlign.End, modifier = Modifier.offset((RIGHT - 52).dp, 440.dp).width(52.dp))
            st.seekMs?.let { ms ->
                val p = if (dur > 0) (ms.toFloat() / dur).coerceIn(0f, 1f) else 0f
                val x = mix(LEFT + 60, RIGHT - 60, p)
                Box(Modifier.offset((x - 44).dp, 394.dp).size(88.dp, 38.dp).background(Color.White, CircleShape), Alignment.Center) {
                    Text(clock(ms), fontSize = pt(20f), fontWeight = FontWeight.Bold, color = Color.Black)
                }
            }
            Row(Modifier.offset(LEFT.dp, 468.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val mode = when (ui.playMode) { PlayMode.REPEAT_ONE -> Icons.Filled.RepeatOne; PlayMode.SHUFFLE -> Icons.Filled.Shuffle; PlayMode.ORDER -> Icons.Filled.Repeat }
                val items = listOfNotNull(Triple(if (ui.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (ui.liked) "已收藏" else "收藏", if (ui.liked) PinkC else null),
                    Triple(Icons.Filled.GraphicEq, "音效", null), Triple(mode, ui.playMode.title, null),
                    inPond?.let { if (it) Triple(Icons.Filled.Album, "听歌模式", null) else Triple(Icons.Filled.WaterDrop, "鱼池", null) })
                items.forEachIndexed { i, (icon, label, color) ->
                    val sel = st.layer == TvLayer.BUTTONS && st.button == i
                    Row(Modifier.graphicsLayer { val k = if (sel) 1.08f else 1f; scaleX = k; scaleY = k }.height(38.dp)
                        .background(if (sel) Color.White else w(0.10f), CircleShape).padding(horizontal = 18.dp)
                        .semantics { contentDescription = "tvButton.$i" + if (sel) "_on" else "" },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(icon, null, tint = color ?: if (sel) Color.Black else Color.White, modifier = Modifier.size(20.dp))
                        Text(label, fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = if (sel) Color.Black else w(0.85f), maxLines = 1)
                    }
                }
            }
        }
    }
}

// 歌词各格（-2…3）的位置、透明度：上一句、当前句、后两句，两头淡出
private val SLOT_Y = floatArrayOf(70f, 134f, 210f, 283f, 345f, 400f)
private val SLOT_A = floatArrayOf(0f, 0.36f, 1f, 0.46f, 0.32f, 0f)
private const val BIG = 52f
private const val SMALL = 28f
private fun FloatArray.slot(s: Float): Float {
    val x = (s + 2).coerceIn(0f, (size - 1).toFloat()); val i = min(size - 2, floor(x).toInt())
    return mix(this[i], this[i + 1], x - i)
}

/** 换句时整列往上走一格。canvas 已按 density 缩放。 */
private fun drawTvLyrics(c: android.graphics.Canvas, lines: List<StageLine>, t: Double, font: Typeface) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textAlign = Paint.Align.CENTER }
    if (lines.isEmpty()) {
        p.textSize = 34f; p.color = withAlpha(android.graphics.Color.WHITE, 0.6f)
        c.drawText("暂无歌词", LYRIC_X, 222f, p)
        return
    }
    val lc = lidContext(lines, t)
    val stage = lines.indexOfFirst { t < it.end }.takeIf { it >= 0 } ?: lines.size
    val e = if (stage == 0) 1f else lc.rise.toFloat()   // 前奏里第一句先摆在正中
    for (k in max(0, stage - 2)..min(lines.size - 1, stage + 3)) {
        val s = k - stage + 1 - e
        val a = SLOT_A.slot(s); if (a < 0.01f) continue
        val text = lines[k].text; val y = SLOT_Y.slot(s)
        val big = LyricMetrics.fit(text, font, BIG, LYRIC_W); val small = min(SMALL, big)
        if (k == stage) drawKaraoke(c, text, font, big, LYRIC_X, y, if (lc.current == null) 0.0 else lc.progress, mix(small / big, 1f, e), a, null).also {
            val tr = lines[k].translation
            if (LiveSettings.trans && !tr.isNullOrBlank()) CenterLyric.trans(c, tr, 17f, LYRIC_X, y + 42f, LYRIC_W, 0.82f * a * e)
        } else {
            p.textSize = mix(big, small, min(1f, kotlin.math.abs(s)))
            p.color = withAlpha(android.graphics.Color.WHITE, a); p.setShadowLayer(blurR(3f), 0f, 1f, black(0.5f * a))
            val fm = p.fontMetrics
            c.drawText(text, LYRIC_X, y - (fm.ascent + fm.descent) / 2, p)
        }
    }
}
