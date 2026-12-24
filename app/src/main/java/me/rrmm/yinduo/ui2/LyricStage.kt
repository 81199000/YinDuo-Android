package me.rrmm.yinduo.ui2

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.res.ResourcesCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay
import me.rrmm.yinduo.R
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.pond.PondController
import kotlin.math.abs
import kotlin.math.max

/**
 * 歌词盖板 + 落字 + 水底封面（iOS 根视图里 LidDropCanvas → LyricLid → CoverSinkDriver 三层）。
 * 手机竖屏下盖板没有手势（iOS foldInteraction 只在半折叠开），这里只负责画。
 */
@Composable
fun LyricStage(controller: PondController, ui: PlayerUi, w: Float, h: Float, topInset: Float,
               screenRadius: Float, panelOpen: Boolean, dockTop: Float, layout: StageLayout = StageLayout(w, h, null), flow: FoldFlow? = null) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val brush = remember(LiveSettings.font) { LiveSettings.font.face(ctx) }
    // 上下半折叠：上半屏固定是专辑架 + 逐字歌词（字掉过折痕进池子），跟「顶部 / 中间」无关
    val foldGeo = remember(layout) { if (layout.horizontalFold) ListenGeo(w, layout.lyrics.height, ListenGeo.Pose.FOLD) else null }
    val lyricAlpha by androidx.compose.animation.core.animateFloatAsState(if (flow?.browsing == true) 0f else 1f, androidx.compose.animation.core.tween(200), label = "foldLyric")
    val place = if (foldGeo != null && LiveSettings.place != LyricPlace.OFF) LyricPlace.LID else LiveSettings.place; val showTrans = LiveSettings.trans; val coverOn = LiveSettings.cover
    val round = remember { ResourcesCompat.getFont(ctx, R.font.zcoolxiaowei)!! }
    val song = ui.current

    // ---- 封面位图（水底封面 + 取色） ----
    var cover by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
    LaunchedEffect(song?.cover) {
        val url = song?.cover ?: run { cover = null; return@LaunchedEffect }
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).size(600).allowHardware(false).build())
        val bmp = (r as? SuccessResult)?.drawable?.let { (it as? android.graphics.drawable.BitmapDrawable)?.bitmap }
        cover = bmp?.let { url to it }
    }
    val ink = CoverInk.of(cover?.first, cover?.second)

    // ---- 时间轴（iOS LyricLine：end = 开始落水） ----
    val lines = remember(ui.lyrics, ui.durationMs) { StageLine.from(ui.lyrics, ui.durationMs / 1000.0) }
    val geo = remember(w, h, topInset, screenRadius, foldGeo) { LidGeometry(w, h, false, 0f, topInset, screenRadius, foldGeo) }
    val dropper = remember { LidDropper() }
    val pond = remember(layout) { layout.pond.rectF() }
    // 中间歌词那一带（iOS StageLayout.lyricBand）；唱完的字从这一行原地掉进水里
    val band = remember(w, h) { RectF(0f, h * 0.19f, w, h * 0.41f) }
    dropper.anchor = if (place == LyricPlace.KARAOKE) LidDropper.Anchor(band.centerX(), CenterLyric.centerY(band, CenterLyric.fontSize("一", brush, band))) { CenterLyric.fontSize(it, brush, band) } else null

    // ---- 水底封面落点（iOS CoverSinkDriver.target，竖屏直板机） ----
    val title = song?.name ?: ""; val artist = song?.artistText ?: ""
    LaunchedEffect(cover, title, artist, layout, coverOn, dockTop) {
        val openGeo = LidGeometry(w, h, true, 0f, topInset, screenRadius)
        val cw = CoverResidentLayout.captionWidth(w)
        val cap = if (song != null) CoverCaption.render(title, artist, round, cw, density) else null
        val l = if (foldGeo != null) CoverResidentLayout.foldPond(song != null && cover != null, coverOn, pond.width(), pond.height(), dockTop - pond.top, cap?.h ?: 0f)
        else CoverResidentLayout.make(hasSong = song != null && cover != null, enabled = coverOn, lidOpen = false,
            screenW = w, detailSide = openGeo.detailH, peekBottom = geo.peekH, openBottom = openGeo.openH,
            dockTop = dockTop, captionH = cap?.h ?: 0f)
        val capRect = RectF(l.caption).apply { if (cap != null) { right = left + cap.w; bottom = top + cap.h } }
        pushCover(controller, cover?.second, cover?.first ?: "", l.cover, l.shown, cap, capRect, l.captionShown)
    }

    // ---- 播放时间：播放器每 50/250ms 报一次，中间按帧补 ----
    val uiNow by rememberUpdatedState(ui)
    var frame by remember { mutableLongStateOf(0L) }
    var anchorPos by remember { mutableLongStateOf(0L) }
    var anchorAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { t ->
                // iOS：面板开 15 帧，有字在掉 60 帧，平时 30 帧
                val minGap = when { panelOpen -> 66_000_000L; dropper.busy && !LiveSettings.saver -> 0L; else -> 33_000_000L }
                if (t - last >= minGap) { last = t; frame = t }
            }
            if (!uiNow.playing) delay(100)
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        val now = frame
        val u = uiNow
        if (u.positionMs != anchorPos || !u.playing) { anchorPos = u.positionMs; anchorAt = now }
        val t = (u.positionMs + if (u.playing) (now - anchorAt) / 1_000_000 else 0) / 1000.0
        drawIntoNative { c ->
            c.save(); c.scale(density, density)
            if (place == LyricPlace.OFF) { c.restore(); return@drawIntoNative }
            if (place == LyricPlace.KARAOKE) CenterLyric.backdrop(c, band)
            // 翻专辑时歌词收起来，字也不往水里掉
            if (foldGeo != null && flow?.browsing == true && lyricAlpha <= 0.01f) { c.restore(); return@drawIntoNative }
            if (foldGeo != null && lyricAlpha < 0.99f) c.saveLayerAlpha(0f, 0f, w, h, (lyricAlpha * 255).toInt()) else c.save()
            // 落字层（在盖板字下面）
            val items = dropper.frame(t, lines, geo, pond, brush, controller, ink)
            drawDrops(c, items, brush, ink)
            if (foldGeo != null) { drawStageLyrics(c, lines, t, foldGeo, brush, ink, u.current != null); c.restore(); c.restore(); return@drawIntoNative }
            c.restore()
            if (place == LyricPlace.KARAOKE) { CenterLyric.draw(c, lines, t, brush, band, showTrans, ink); c.restore(); return@drawIntoNative }
            // 盖板：KaraokeLid
            val lc = lidContext(lines, t)
            val k = lc.current ?: lc.upcoming
            if (k != null) {
                val text = lines[k].text
                val e = lc.rise.toFloat()
                val fs = geo.fontSize(text, brush)
                val riseFrom = geo.fontSize("字", brush) * 1.1f
                drawKaraoke(c, text, brush, fs, geo.focusX, geo.focusY + riseFrom * (1 - e),
                    if (lc.current == null) 0.0 else lc.progress, 0.8f + 0.2f * e, e, ink)
                val tr = lines[k].translation
                if (showTrans && !tr.isNullOrBlank())
                    CenterLyric.trans(c, tr, max(12f, fs * 0.42f), geo.focusX, geo.focusY + fs * 0.82f + riseFrom * (1 - e), w - 40, 0.82f * e)
            }
            c.restore()
        }
    }
}

@Suppress("unused") private fun near(a: Float, b: Float) = abs(a - b) < 0.5f
