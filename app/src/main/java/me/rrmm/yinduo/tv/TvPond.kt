package me.rrmm.yinduo.tv

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay
import me.rrmm.yinduo.R
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.pond.PondBeat
import me.rrmm.yinduo.pond.PondBedStore
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.pond.PondSfx
import me.rrmm.yinduo.ui2.CenterLyric
import me.rrmm.yinduo.ui2.CoverCaption
import me.rrmm.yinduo.ui2.CoverInk
import me.rrmm.yinduo.ui2.LidDropper
import me.rrmm.yinduo.ui2.LidGeometry
import me.rrmm.yinduo.ui2.LiveSettings
import me.rrmm.yinduo.ui2.LyricPlace
import me.rrmm.yinduo.ui2.PondHost
import me.rrmm.yinduo.ui2.StageLine
import me.rrmm.yinduo.ui2.drawDrops
import me.rrmm.yinduo.ui2.pushCover

/** 哪些电视能开鱼池（和果多同一条线）：内存 2.2GB 起、4 核起、不是低内存设备。 */
object TvPondGate {
    const val KEY = "tvPond"
    const val FPS = 30
    const val SLOW = 20.0

    fun fits(totalMem: Long, cores: Int, lowRam: Boolean) = totalMem >= 2200L * 1024 * 1024 && cores >= 4 && !lowRam

    fun supported(c: Context): Boolean {
        val am = c.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem
        return am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000 && fits(mem, Runtime.getRuntime().availableProcessors(), am.isLowRamDevice)
    }
}

/** 一次鱼池画面：池子 + 往水里掉的歌词。切回听歌模式就整个丢掉。坐标按 960×540。 */
class TvPondState(ctx: Context) {
    val controller = PondController(ctx).apply { fpsLimit = TvPondGate.FPS }
    internal var ink by mutableStateOf<CoverInk?>(null)
    private val dropper = LidDropper()
    private val pond = RectF(0f, 0f, 960f, 540f)
    private val top = RectF(0f, 50f, 960f, 150f)
    private val middle = RectF(290f, 200f, 940f, 320f)   // 让开左边的封面
    private val geo = LidGeometry(960f, 540f, false, 0f, 0f, 0f)

    internal fun drawLyrics(c: android.graphics.Canvas, lines: List<StageLine>, t: Double, font: Typeface) {
        if (lines.isEmpty() || LiveSettings.place == LyricPlace.OFF) return
        val band = if (LiveSettings.place == LyricPlace.KARAOKE) middle else top
        dropper.anchor = LidDropper.Anchor(band.centerX(), CenterLyric.centerY(band, CenterLyric.fontSize("一", font, band))) { CenterLyric.fontSize(it, font, band) }
        if (LiveSettings.mist) CenterLyric.backdrop(c, RectF(0f, band.top, 960f, band.bottom))
        drawDrops(c, dropper.frame(t, lines, geo, pond, font, controller, ink), font, ink)
        CenterLyric.draw(c, lines, t, font, band, LiveSettings.trans, ink)
    }
}

/** 鱼池底层。[frozen] 时停在最后一帧（选歌页盖着，省下显卡）；一直跑不动就叫 [onSlow]。 */
@Composable
internal fun TvPond(state: TvPondState, ui: PlayerUi, frozen: Boolean, onSlow: () -> Unit) {
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val pond = state.controller
    val slow by rememberUpdatedState(onSlow)
    PondHost(pond, Modifier.fillMaxSize(), density, frozen)

    val sfx = remember(pond) { PondSfx(ctx.applicationContext).also { pond.scene.onEvent = it::handle } }
    DisposableEffect(sfx) { onDispose { pond.scene.onEvent = null; sfx.release(); PondBeat.playing = false } }
    SideEffect { sfx.enabled = LiveSettings.sfx; PondBeat.enabled = LiveSettings.beat; PondBeat.playing = ui.playing }

    val round = remember { ResourcesCompat.getFont(ctx, R.font.zcoolxiaowei)!! }
    val song = ui.current
    LaunchedEffect(pond, LiveSettings.theme) { LiveSettings.theme.takeIf { it.isNotEmpty() }?.let { PondBedStore.apply(ctx, it, pond) } }
    LaunchedEffect(pond, LiveSettings.fish) { LiveSettings.fish?.let { f -> pond.setFish(f.split(',').filter { it.isNotEmpty() }) } }
    LaunchedEffect(pond, song?.key, LiveSettings.cover) {
        val url = song?.cover
        val r = url?.let { ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(it).size(600).allowHardware(false).build()) }
        val bmp: Bitmap? = ((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        state.ink = CoverInk.of(url, bmp)
        val cap = song?.let { CoverCaption.render(it.name, it.artistText, round, 280f, density) }
        val capH = cap?.h ?: 0f; val capY = minOf(380f, 436f - capH)   // 歌名折两行就把封面缩小，别压到展开的进度条
        pushCover(pond, bmp, url.orEmpty(), RectF(55f, 170f, 45f + capY - 170f, capY - 10f), song != null && LiveSettings.cover, cap,
            RectF(55f, capY, 55f + (cap?.w ?: 0f), capY + capH), cap != null && LiveSettings.cover)
    }

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(pond, frozen) {
        if (frozen) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(6000)   // 刚开时在读贴图，不算数
            var bad = 0; var first = true
            while (true) {
                val n = pond.frames; val at = System.nanoTime()
                delay(4000)
                val fps = (pond.frames - n) * 1e9 / (System.nanoTime() - at)
                bad = if (fps < TvPondGate.SLOW) bad + 1 else 0
                if (first || bad > 0) Log.i("YinDuo", "电视 鱼池 %.1f 帧".format(fps))
                first = false
                if (bad >= 2) { slow(); break }
            }
        }
    }
}
