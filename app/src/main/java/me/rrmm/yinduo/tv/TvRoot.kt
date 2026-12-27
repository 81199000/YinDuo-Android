package me.rrmm.yinduo.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.MainActivity
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.service.YinDuoUpdate
import me.rrmm.yinduo.ui.AppViewModel
import me.rrmm.yinduo.ui2.AggState
import me.rrmm.yinduo.ui2.ExploreState
import me.rrmm.yinduo.ui2.LiveSettings
import me.rrmm.yinduo.ui2.PlatformBrand
import me.rrmm.yinduo.ui2.SongMenuCenter
import me.rrmm.yinduo.ui2.TodayShelves
import me.rrmm.yinduo.ui2.TodayState
import me.rrmm.yinduo.ui2.YDPrefs
import me.rrmm.yinduo.ui2.pt
import me.rrmm.yinduo.ui2.rememberTodayCards

/** Activity 收到按键先给电视界面；返回 false 才往下传。手机上一直是空的。 */
object TvInput {
    @Volatile var handler: ((KeyEvent) -> Boolean)? = null

    fun isTv(c: Context): Boolean =
        (c.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    fun key(code: Int): TvKey? = when (code) {
        KeyEvent.KEYCODE_DPAD_LEFT -> TvKey.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> TvKey.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> TvKey.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> TvKey.DOWN
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> TvKey.OK
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> TvKey.BACK
        KeyEvent.KEYCODE_MENU -> TvKey.MENU
        else -> null
    }
}

/** 电视根界面：听歌画面打底，选歌页 / 菜单 / 退出确认盖在上面。播放、登录、今天的数据和手机版同一套。 */
@Composable
fun TvRoot(vm: AppViewModel = viewModel()) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { LiveSettings.start(ctx); 0 }
    val agg = remember { AggState(ctx, vm.repo, scope) }
    val today = remember { TodayState(vm.repo, scope) }
    val shelves = remember { TodayShelves(vm.repo, scope) }
    val explore = remember { ExploreState(vm.repo, scope, shelves) }
    val picker = remember { TvPickerState(vm, scope) }
    val ui by vm.player.ui.collectAsState()
    val uiNow by rememberUpdatedState(ui)
    SongMenuCenter.player = vm.player

    LaunchedEffect(agg.platforms) { today.sync(agg.platforms) }
    DisposableEffect(shelves) {
        val fill: suspend (Int) -> List<Song>? = { turn -> shelves.fusionBatch(today, agg.platforms, turn) }
        vm.player.fusionFill = fill
        onDispose { if (vm.player.fusionFill === fill) vm.player.fusionFill = null }
    }
    LaunchedEffect(Unit) {
        runCatching { vm.player.quality = Quality.valueOf(YDPrefs.str(ctx, YDPrefs.QUALITY, vm.player.quality.name)) }
        vm.repo.autoSwitch = YDPrefs.bool(ctx, "autoBorrow", true)
    }
    val accounts by vm.accounts.collectAsState()
    LaunchedEffect(accounts) { agg.setLoggedIn(accounts.filterValues { it != null }.keys.map { it.tag }.toSet()) }
    LaunchedEffect(accounts, agg.platforms) { vm.player.platformsChanged() }
    LaunchedEffect(ui.current?.key) { ui.current?.let { agg.recordPlay(it) } }
    DisposableEffect(Unit) {
        MainActivity.onForeground = { vm.checkLogins() }
        onDispose { MainActivity.onForeground = null }
    }
    val expired by vm.expired.collectAsState()
    LaunchedEffect(expired) { if (expired.isNotEmpty()) { SongMenuCenter.say(expired.joinToString("、") { PlatformBrand.name(it.tag) } + " 登录失效了，到「我的」重新扫码"); vm.ackExpired() } }
    LaunchedEffect(ui.message) { ui.message?.let { SongMenuCenter.say(it); vm.player.consumeMessage() } }
    // 电视常年开着：启动查一次，之后每 6 小时查一次；同一版只提示一次
    LaunchedEffect(Unit) {
        var told = 0
        while (true) {
            YinDuoUpdate.check()
            val r = YinDuoUpdate.latest
            if (r != null && YinDuoUpdate.hasUpdate && told != r.code) { told = r.code; SongMenuCenter.say("音多 ${r.version} 可以更新了，在「我的」最下面") }
            delay(6 * 3600_000L)
        }
    }
    LaunchedEffect(SongMenuCenter.toastToken) { if (SongMenuCenter.toast != null) { delay(3000); SongMenuCenter.clearToast() } }

    var st by remember { mutableStateOf(TvState()) }
    var page by remember { mutableStateOf(TvMenuPage.MAIN) }
    var entry by remember { mutableStateOf(TvMenuPage.MAIN) }
    fun like() = vm.player.toggleLike(agg.platforms.mapNotNull { Platform.fromTag(it) })
    fun mode() = vm.player.setPlayMode(uiNow.playMode.following())
    val canPond = remember { TvPondGate.supported(ctx) }
    var pondOn by remember { mutableStateOf(canPond && YDPrefs.bool(ctx, TvPondGate.KEY, false)) }
    fun pond(on: Boolean) { pondOn = on; YDPrefs.setBool(ctx, TvPondGate.KEY, on); Log.i("YinDuo", "电视 鱼池=$on") }
    val keys = remember {
        lateinit var k: TvKeys
        k = TvKeys(buttons = if (canPond) 4 else 3, onState = {
            if (it.layer != st.layer) Log.i("YinDuo", "电视 ${st.layer} → ${it.layer}")
            if (it.layer == TvLayer.MENU && st.layer != TvLayer.MENU) page = entry
            if (it.layer != TvLayer.MENU) entry = TvMenuPage.MAIN
            st = it
        }) { a ->
            if (a !is TvAct.Browse) Log.i("YinDuo", "电视 动作 $a")
            when (a) {
                // 放不了停下时，播放器里装的还是上一首：重试画面上这首，别放出别的歌
                TvAct.Toggle -> if (uiNow.fail != null) vm.player.jump(uiNow.index) else vm.player.toggle()
                TvAct.Next -> vm.player.next()
                TvAct.Previous -> vm.player.previous(strict = true)
                TvAct.Quit -> { vm.player.pause(); (ctx as? Activity)?.finish() }
                is TvAct.Browse -> vm.player.browseAhead(a.index)
                // 选中的就是正在放的那首：不重新加载，暂停着就接着放
                is TvAct.Jump -> if (a.index != uiNow.index) vm.player.jump(a.index) else if (!uiNow.playing) vm.player.toggle()
                is TvAct.Seek -> vm.player.seekTo(a.ms)
                is TvAct.Press -> when (a.button) {
                    0 -> like()
                    1 -> { entry = TvMenuPage.FX; k.go(TvLayer.MENU, SystemClock.uptimeMillis()) }
                    2 -> mode()
                    else -> { pond(!pondOn); k.go(TvLayer.PLAYING, SystemClock.uptimeMillis()) }
                }
            }
        }
        k
    }
    fun go(l: TvLayer) = keys.go(l, SystemClock.uptimeMillis())

    DisposableEffect(keys) {
        val h: (KeyEvent) -> Boolean = h@{ e ->
            val k = TvInput.key(e.keyCode) ?: return@h false
            val down = e.action == KeyEvent.ACTION_DOWN
            // 选歌页、菜单里打开的下一层，返回先退那一层
            if (k == TvKey.BACK && down && e.repeatCount == 0) {
                if (st.layer == TvLayer.PICKER && picker.back()) return@h true
                if (st.layer == TvLayer.MENU && page != entry) { page = entry; return@h true }
            }
            val u = uiNow
            val used = if (down) keys.down(k, e.repeatCount, e.eventTime, TvFacts(u.queue.size, u.index, u.positionMs, u.durationMs)) else keys.up(k, e.eventTime)
            used || k == TvKey.BACK
        }
        TvInput.handler = h
        onDispose { if (TvInput.handler === h) TvInput.handler = null }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) keys.cancel() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    LaunchedEffect(Unit) { while (true) { delay(200); keys.tick(SystemClock.uptimeMillis()) } }

    // 放着歌不进屏保；暂停后交还系统
    val view = LocalView.current
    DisposableEffect(ui.playing) { view.keepScreenOn = ui.playing; onDispose { view.keepScreenOn = false } }
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(ui.current != null) { if (ui.current != null) { delay(8000); hint = false } }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val d = constraints.maxWidth / 960f
        CompositionLocalProvider(LocalDensity provides Density(d, 1f), LocalTv provides true) {
            val cards = rememberTodayCards(true, vm.player, vm.repo, today, shelves, explore, agg.platforms, ui) { picker.tab = TvTab.MINE }
            Box(Modifier.fillMaxSize()) {
                val water = if (pondOn) remember { TvPondState(ctx) } else null
                if (water != null) TvPond(water, ui, st.layer == TvLayer.PICKER) { pond(false); SongMenuCenter.say("这台电视跑鱼池太卡，先切回听歌模式") }
                TvStage(ui, st, hint, canPond, water)
                when (st.layer) {
                    TvLayer.PICKER -> TvPicker(vm, agg, picker, cards) { run -> go(TvLayer.PLAYING); scope.launch { run() } }
                    TvLayer.MENU -> TvMenu(vm, agg, ui, page, { page = it }, ::like, ::mode, if (canPond) pondOn else null) { pond(!pondOn); go(TvLayer.PLAYING) }
                    TvLayer.EXIT -> TvExit({ go(TvLayer.PLAYING) }) { vm.player.pause(); (ctx as? Activity)?.finish() }
                    else -> {}
                }
                SongMenuCenter.toast?.let {
                    Text(it, fontSize = pt(17f), color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(top = 30.dp)
                        .background(Color(0xE6202329), CircleShape).padding(horizontal = 24.dp, vertical = 10.dp))
                }
            }
        }
    }
}
