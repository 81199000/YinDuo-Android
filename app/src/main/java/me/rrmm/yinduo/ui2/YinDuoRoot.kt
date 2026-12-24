package me.rrmm.yinduo.ui2

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.ui.AppViewModel
import me.rrmm.yinduo.ui.MeScreen
import me.rrmm.yinduo.ui.SearchScreen
import kotlin.math.max

/** 音多根视图（iOS YinDuoRoot）：鱼池 → （盖板 / 落字，下一步）→ 胶囊 + 上拉面板，全部铺满屏。 */
@Composable
fun YinDuoRoot(vm: AppViewModel = viewModel()) {
    val ctx = LocalContext.current
    remember { LiveSettings.start(ctx); 0 }
    remember {
        me.rrmm.yinduo.service.YinDuoNotices.init(ctx)
        me.rrmm.yinduo.service.Feedback.init(ctx) { vm.accounts.value.values.mapNotNull { it?.nickname } }
        me.rrmm.yinduo.service.Feedback.load(); 0
    }
    LaunchedEffect(Unit) { me.rrmm.yinduo.service.YinDuoServices.run(ctx); me.rrmm.yinduo.service.Feedback.refresh() }
    val controller = remember { PondController(ctx) }
    val aggScope = androidx.compose.runtime.rememberCoroutineScope()
    val agg = remember { AggState(ctx, vm.repo, aggScope) }
    val today = remember { TodayState(vm.repo, aggScope) }
    val shelves = remember { TodayShelves(vm.repo, aggScope) }
    val explore = remember { ExploreState(vm.repo, aggScope, shelves) }
    // 导出歌单给池音（iOS AggTasteExporter）：只读名字和歌曲信息，不碰凭据
    val exporter = remember { TasteExporter(ctx, vm.repo, agg, today, shelves, explore, aggScope) { p -> vm.accounts.value.entries.firstOrNull { it.key.tag == p }?.value?.nickname } }
    // 今天页跟「已登录 + 开着」的平台走（设置里开关 / 排序、登录退出都立刻重拼融合）
    LaunchedEffect(agg.platforms) { today.sync(agg.platforms) }
    // 空队列点播放、翻专辑架续歌都从今天页这份融合推荐里拿
    androidx.compose.runtime.DisposableEffect(shelves) {
        val fill: suspend (Int) -> List<me.rrmm.yinduo.model.Song>? = { turn -> shelves.fusionBatch(today, agg.platforms, turn) }
        vm.player.fusionFill = fill
        onDispose { if (vm.player.fusionFill === fill) vm.player.fusionFill = null }
    }
    // 设置恢复：池底主题 / 鱼 / 音质（iOS @AppStorage 同键）
    LaunchedEffect(Unit) {
        YDPrefs.str(ctx, YDPrefs.THEME, "").takeIf { it.isNotEmpty() }?.let { me.rrmm.yinduo.pond.PondBedStore.apply(ctx, it, controller) }
        // 存过就照存的来，全关也算（空串 = 一条都不要）
        if (YDPrefs.sp(ctx).contains(YDPrefs.FISH)) controller.setFish(YDPrefs.str(ctx, YDPrefs.FISH, "").split(',').filter { it.isNotEmpty() })
        runCatching { vm.player.quality = me.rrmm.yinduo.model.Quality.valueOf(YDPrefs.str(ctx, YDPrefs.QUALITY, vm.player.quality.name)) }
        vm.repo.autoSwitch = YDPrefs.bool(ctx, "autoBorrow", true)
    }
    val ui by vm.player.ui.collectAsState()
    SongMenuCenter.player = vm.player
    val accounts by vm.accounts.collectAsState()
    LaunchedEffect(accounts) { agg.setLoggedIn(accounts.filterValues { it != null }.keys.map { it.tag }.toSet()) }
    LaunchedEffect(accounts, agg.platforms) { vm.player.platformsChanged() }
    LaunchedEffect(ui.current?.key) { ui.current?.let { agg.recordPlay(it) } }
    val daily by vm.daily.collectAsState()
    val density = LocalDensity.current

    var expanded by rememberSaveable { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var albumOpen by rememberSaveable { mutableStateOf(false) }
    var sourceOpen by remember { mutableStateOf(false) }
    var fxOpen by remember { mutableStateOf(false) }
    // 拉条显隐（iOS GripReveal）：任何触摸 / 回前台都亮一下，3 秒不碰淡出
    var gripPoke by remember { mutableIntStateOf(0) }
    var gripVisible by remember { mutableStateOf(true) }
    var gripDy by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(gripPoke) { gripVisible = true; delay(3000); gripVisible = false }
    // 听歌模式（iOS @AppStorage listenMode）：点胶囊上的黑胶开 / 关，记住
    var listenMode by remember { mutableStateOf(YDPrefs.bool(ctx, "listenMode", false)) }
    var minute by remember { mutableIntStateOf(SleepClock.minuteNow()) }
    // 睡眠模式（iOS SleepMode）：月亮进，双击 / 面板「退出睡眠」出
    val sleep = remember { SleepMode(ctx.applicationContext, vm.player) }
    val awake = !sleep.active
    // 折痕（iOS HingeReader + StageLayout）：半折叠时分屏，不进整屏听歌；开关留着，展开后接着生效
    val hinge = rememberHinge(density.density)
    var fold by remember { mutableStateOf(false) }
    val flow = remember { FoldFlow() }
    val listen = listenMode && awake && !fold
    // 点水底封面从水里捞出专辑架选歌；点水别处只出涟漪（iOS CoverSink.attach）
    var shelfUp by remember { mutableStateOf(false) }
    val canShelf by androidx.compose.runtime.rememberUpdatedState(awake && !listenMode && !fold && !expanded && !albumOpen && ui.queue.isNotEmpty())
    androidx.compose.runtime.DisposableEffect(controller) {
        controller.onTap = { x, y ->
            val r = android.graphics.RectF(controller.cover.rect).apply { inset(-10f, -10f) }
            if (canShelf && controller.cover.wantShown && r.contains(x, y)) { android.util.Log.i("YinDuo", "点水底封面，捞出专辑架"); shelfUp = true }
        }
        onDispose { controller.onTap = null }
    }
    LaunchedEffect(listen, awake, expanded, albumOpen, fold) { if (listen || fold || !awake || expanded || albumOpen) shelfUp = false }
    BackHandler(shelfUp) { shelfUp = false }
    val saver = LiveSettings.saver
    SideEffect { controller.fpsLimit = if (expanded) 15 else if (saver) LiveSettings.SAVER_FPS else 0 }
    // 水声 / 跟着音乐起波纹（iOS PondSFX、PondBeat）：省电时都关
    val sfx = remember { me.rrmm.yinduo.pond.PondSfx(ctx.applicationContext).also { controller.scene.onEvent = it::handle } }
    androidx.compose.runtime.DisposableEffect(sfx) { onDispose { controller.scene.onEvent = null; sfx.release() } }
    SideEffect {
        sfx.enabled = LiveSettings.sfx && !saver
        me.rrmm.yinduo.pond.PondBeat.run { enabled = LiveSettings.beat && !saver; playing = ui.playing; sleeping = sleep.active }
    }
    // 整屏听歌页淡入盖住后鱼池才停画；睡眠期间鱼池明暗归睡眠管（iOS ListenMode.apply）
    LaunchedEffect(listen) {
        if (listen) delay(520)
        controller.blackout = listen
        android.util.Log.i("YinDuo", "听歌模式=$listenMode 鱼池停画=$listen")
    }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(ui.playing)
    LaunchedEffect(Unit) { while (true) { delay(30_000); minute = SleepClock.minuteNow(); sleep.checkNightAsk(playingNow) } }
    LaunchedEffect(sleep.active, sleep.clockToken) { while (sleep.active) { sleep.tick(); delay(250) } }
    LaunchedEffect(sleep.panelShown, sleep.panelTouch) { if (sleep.panelShown) { delay(8000); sleep.panelShown = false } }
    LaunchedEffect(sleep.askShown) { if (sleep.askShown) { delay(20_000); sleep.askShown = false } }
    // 前台默认不息屏（iOS isIdleTimerDisabled）；睡眠定时到点、池子全黑后交还系统
    val rootView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(sleep.keepAwake) { rootView.keepScreenOn = sleep.keepAwake; onDispose { rootView.keepScreenOn = false } }
    BackHandler(sleep.active) { if (sleep.panelShown) sleep.panelShown = false else sleep.showPanel() }
    BackHandler(expanded) { expanded = false }
    BackHandler(albumOpen && !expanded) { albumOpen = false }
    BackHandler(SongMenuCenter.queueOpen) { SongMenuCenter.queueOpen = false }
    BackHandler(SongMenuCenter.commentsOpen) { SongMenuCenter.commentsOpen = false; expanded = false }
    BackHandler(SongMenuCenter.song != null) { SongMenuCenter.dismiss() }
    // 面板收起：评论页 / 待播清单一起收（iOS set(panel:false)）
    LaunchedEffect(expanded) { if (!expanded) { SongMenuCenter.commentsOpen = false; SongMenuCenter.queueOpen = false; SettingsNav.category = null } else albumOpen = false }
    // 放不了的横幅 6 秒自己收；只收横幅，底栏那行原因留到换歌（iOS errorText 只在重新取流时清）
    var failBanner by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(ui.fail) { failBanner = ui.fail; if (ui.fail != null) { delay(6000); failBanner = null } }
    // 歌曲菜单「去歌手页 / 去专辑页」：拉开面板切到对应 Tab
    LaunchedEffect(SongMenuCenter.routeToken) { SongMenuCenter.routeTab?.let { tab = it.ordinal; expanded = true; SongMenuCenter.routeTab = null } }
    // 提示条：播放器的话（跳过 / 收藏结果 / 播放方式）和菜单的话走同一条，2.4 秒收
    LaunchedEffect(ui.message) { ui.message?.let { SongMenuCenter.say(it); vm.player.consumeMessage() } }
    LaunchedEffect(SongMenuCenter.toastToken) { if (SongMenuCenter.toast != null) { delay(2400); SongMenuCenter.clearToast() } }
    val likePlatforms = agg.platforms.mapNotNull { me.rrmm.yinduo.model.Platform.fromTag(it) }
    // 回前台核对各家登录（iOS scenePhase .active → checkLogins）；失效弹窗 →「重新登录」拉开面板到「我的」
    androidx.compose.runtime.DisposableEffect(Unit) {
        me.rrmm.yinduo.MainActivity.onForeground = { vm.checkLogins(); gripPoke++; aggScope.launch { me.rrmm.yinduo.service.YinDuoServices.run(ctx) } }
        onDispose { me.rrmm.yinduo.MainActivity.onForeground = null }
    }
    val reloginToken by vm.reloginOpen.collectAsState()
    LaunchedEffect(reloginToken) { if (reloginToken > 0) { tab = PanelTab.MINE.ordinal; expanded = true } }
    val expiredPs by vm.expired.collectAsState()
    // 水里的专辑是鱼池画的，没有控件可登记，开讲前把它的位置报上去
    fun startTour() {
        val r = controller.cover.rect; val d = density.density
        if (canShelf && controller.cover.wantShown && r.width() > 20) OpsTour.frames[TourStop.POND_COVER] = androidx.compose.ui.geometry.Rect(r.left * d, r.top * d, r.right * d, r.bottom * d)
        else OpsTour.frames.remove(TourStop.POND_COVER)
        OpsTour.start()
    }
    // 操作介绍：首次等当前这首装上、胶囊摆好再讲；设置里要求重看则先收面板
    LaunchedEffect(ui.current != null) { if (ui.current != null && !OpsTour.seen(ctx)) { delay(1500); if (!expanded && !sleep.active && me.rrmm.yinduo.service.YinDuoNotices.popup == null) { gripPoke++; startTour() } } }
    LaunchedEffect(OpsTour.replay) { if (OpsTour.replay > 0) { expanded = false; albumOpen = false; delay(700); gripPoke++; startTour() } }

    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        // 只旁听、不拦截（iOS 挂在窗口上的旁听手势）
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); if (e.changes.any { it.pressed && !it.previousPressed }) gripPoke++ } }
    }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth.value; val h = maxHeight.value
            val top = with(density) { WindowInsets.displayCutout.getTop(this) / this.density }
            val layout = remember(w, h, hinge.feature, hinge.half) { StageLayout(w, h, StageLayout.hinge(w, h, hinge.feature, hinge.half)) }
            val candybar = DeviceForm.candybar(hinge.has, w, h)
            LaunchedEffect(layout) {
                fold = layout.fold
                android.util.Log.i("YinDuo", "排布 ${w.toInt()}x${h.toInt()} 直板=$candybar 折痕=${layout.hinge} 上下=${layout.horizontalFold} 左右=${layout.sideFold}")
            }
            val side = layout.sideFold
            // 左右半折叠：胶囊只放右半屏（听歌页那半）
            val dockArea = if (side) layout.lyrics else Area(0f, 0f, w, h)
            PondHost(controller, Modifier.offset(layout.pond.left.dp, layout.pond.top.dp).size(layout.pond.width.dp, layout.pond.height.dp))
            val lay = remember(layout, top, candybar) { DockLayout(dockArea.width, h, top, 0f, candybar, if (layout.horizontalFold) layout.pond.height else h) }
            val target = if (albumOpen && !expanded) (lay.collapsedH + ALBUM_CARD_H - drag).coerceIn(lay.collapsedH - 10, lay.maxReachH)
                else lay.height(expanded, drag)
            val height by animateFloatAsState(target,
                if (dragging) snap() else spring(dampingRatio = 0.85f, stiffness = 195f), label = "dock")
            val progress = lay.progress(height)
            val albumP = if (albumOpen && !expanded) ((height - lay.collapsedH) / ALBUM_CARD_H).coerceIn(0f, 1f) else 0f
            val dock = lay.rect(height, albumP)
            // 内屏横屏拆成两个胶囊（iOS WideDock）：左边「今天」卡片条，todayP = 它铺开的进度
            val cards = rememberTodayCards(lay.wide, vm.player, vm.repo, today, shelves, explore, agg.platforms, ui) { tab = PanelTab.MINE.ordinal; expanded = true }
            val todayAnim = remember { androidx.compose.animation.core.Animatable(0f) }
            val pagerShown = awake && lay.wide && !expanded && !albumOpen && cards.isNotEmpty()
            val todayP = if (pagerShown) todayAnim.value.coerceIn(0f, 1f) else 0f
            val stripA = if (pagerShown) (1f - progress * 2).coerceAtLeast(0f) else 0f
            val strip = RectF(lay.left, lay.bottom - lay.stripH(cards.size, todayP), lay.left + lay.stripW(todayP), lay.bottom)
            LaunchedEffect(pagerShown) { if (!pagerShown) todayAnim.snapTo(0f) }
            LaunchedEffect(lay) { android.util.Log.i("YinDuo", "胶囊 拆成两个=${lay.wide} 左=${lay.stripW.toInt()} 右=${lay.capsuleW.toInt()} 全宽=${lay.fullW.toInt()}") }
            BackHandler(todayP > 0.5f) { aggScope.launch { todayAnim.animateTo(0f, spring(0.86f, 224f)) } }
            // 夜晚模式开始时间（设置键 sleepStartMinute，默认 23:00）：月亮按钮和夜晚提示都读它
            val moonOn = awake && SleepClock.isNight(minute, YDPrefs.sp(ctx).getInt("sleepStartMinute", SleepClock.defaultStartMinute)) && !expanded && !albumOpen && drag == 0f && todayAnim.value == 0f && height <= lay.collapsedH + 0.5f

            // iOS 层级：鱼池 → 落字 → 歌词盖板 → 水底封面（GL 里）→ 胶囊
            val lyricsOn = LiveSettings.place != LyricPlace.OFF
            if (awake && layout.horizontalFold) ListenStage(vm.player, ui, w, layout.lyrics.height, expanded, ListenGeo.Pose.FOLD, showLyrics = false, flow = flow, onSplash = {
                controller.post { val r = controller.cover.rect; controller.scene.touch(r.centerX(), r.centerY(), 1.4f) } })
            if (awake && !side && (layout.fold || !listenMode)) LyricStage(controller, ui, w, h, max(24f, top), lay.screenRadius, expanded, lay.bottom - lay.collapsedH, layout, flow)
            // 胶囊 / 月亮的液态玻璃是鱼池那层画的，听歌页盖住鱼池后这里垫一块深色毛玻璃底
            val dockBase: @Composable () -> Unit = {
                val dr = minOf(lay.cornerR, height / 2)
                Box(Modifier.offset(dock.left.dp, dock.top.dp).size(dock.width().dp, dock.height().dp).alpha(1f - todayP)
                    .background(Color(0xFF1C1C1E).copy(alpha = 0.78f + 0.2f * max(progress, albumP)), androidx.compose.foundation.shape.RoundedCornerShape(dr.dp))
                    .border(0.5.dp, Color.White.copy(alpha = 0.14f), androidx.compose.foundation.shape.RoundedCornerShape(dr.dp)))
                if (stripA > 0f) Box(Modifier.offset(strip.left.dp, strip.top.dp).size(strip.width().dp, strip.height().dp).alpha(stripA)
                    .background(Color(0xFF1C1C1E).copy(alpha = 0.78f + 0.2f * todayP), androidx.compose.foundation.shape.RoundedCornerShape(minOf(lay.cornerR, strip.height() / 2).dp))
                    .border(0.5.dp, Color.White.copy(alpha = 0.14f), androidx.compose.foundation.shape.RoundedCornerShape(minOf(lay.cornerR, strip.height() / 2).dp)))
                if (moonOn) lay.moon(dock.top).let { m -> Box(Modifier.offset(m.left.dp, m.top.dp).size(m.width().dp, m.height().dp)
                    .background(Color(0xFF1C1C1E).copy(alpha = 0.78f), androidx.compose.foundation.shape.CircleShape)) }
            }
            if (awake && side) {
                LaunchedEffect(Unit) { controller.post { controller.cover.wantShown = false; controller.cover.captionShown = false } }
                Box(Modifier.offset(dockArea.left.dp).size(dockArea.width.dp, h.dp)) {
                    ListenStage(vm.player, ui, dockArea.width, h, expanded, ListenGeo.Pose.STAGE, showLyrics = lyricsOn)
                    dockBase()
                }
            }
            androidx.compose.animation.AnimatedVisibility(listen && !layout.fold, enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(500)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(500))) {
                ListenStage(vm.player, ui, w, h, expanded, if (candybar) ListenGeo.Pose.MIRROR else ListenGeo.Pose.STAGE)
                dockBase()
            }

            if (shelfUp) PondShelf(vm.player, ui, w, h, dock.top, onSplash = {
                controller.post { val r = controller.cover.rect; controller.scene.touch(r.centerX(), r.centerY(), 1.4f) } }) { shelfUp = false }

            // 液态玻璃交给 GL 水面 pass：胶囊（右下抠滚轮孔）→ 滚筒（透明款）→ 月亮
            SideEffect {
                val g = GlassList()
                // 鱼池只占半屏时换成鱼池自己的坐标；左右半折叠胶囊不在鱼池上
                fun RectF.inPond() = RectF(this).apply { offset(-layout.pond.left, -layout.pond.top) }
                if (side) { controller.glass = g.toArray(); return@SideEffect }
                if (awake) g.add(dock.inPond(), minOf(lay.cornerR, height / 2), 0, 1f - todayP)
                if (awake) g.add(lay.hole(dock).inPond(), lay.hole(dock).height() / 2, 2)
                val drum = lay.drum(dock)
                if (awake) g.add(drum.inPond(), RollerHole.drumRadius(drum), 1, 1f - todayP)
                if (stripA > 0f) g.add(strip.inPond(), minOf(lay.cornerR, strip.height() / 2), 0, stripA)
                if (moonOn) g.add(lay.moon(dock.top).inPond(), 20f, 0)
                controller.glass = g.toArray()
            }

            Box(Modifier.offset(dockArea.left.dp).size(dockArea.width.dp, h.dp)) {
            // 面板拉开时压暗身后的鱼池（iOS：黑 0.22 × progress），点空白收起
            if (awake && progress > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f * max(progress, albumP * 0.5f)))
                // 只认手指点：用 clickable 会让它能拿焦点，搜索框回车清焦点后 Enter 抬起落到这里把面板收了
                .then(if (expanded || albumOpen) Modifier.pointerInput(expanded, albumOpen) { detectTapGestures { if (expanded) expanded = false else albumOpen = false } } else Modifier))

            // 左边卡片条铺开：同样压暗，点空白收回（iOS todayP）
            if (todayP > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.22f * todayP))
                .pointerInput(Unit) { detectTapGestures { aggScope.launch { todayAnim.animateTo(0f, spring(0.86f, 224f)) } } })

            val stretch: (Float) -> Unit = { dy -> dragging = true; drag = if (expanded) max(0f, dy) else if (albumOpen) dy else minOf(0f, dy + 24f) }
            val stretchEnd: (Float) -> Unit = { dy ->
                val rest = if (expanded) lay.expandedH else if (albumOpen) lay.collapsedH + ALBUM_CARD_H else lay.collapsedH
                val projected = rest - dy
                val mid = (lay.collapsedH + lay.expandedH) / 2
                if (expanded) expanded = projected > mid
                else if (albumOpen) { if (projected > mid) expanded = true else albumOpen = projected > lay.collapsedH + ALBUM_CARD_H / 2 }
                else expanded = dy < -60 && projected > mid
                drag = 0f; dragging = false
            }
            // iOS wideGrip + GlassGrip + GripReveal：胶囊上方 6pt 一根玻璃拉条（52×10），碰屏幕就亮、3 秒不碰淡出；
            // 触控区 120×22 全在胶囊外，往上拖够距离才拉开面板（跟胶囊身上同一套）
            val gripA by androidx.compose.animation.core.animateFloatAsState(if (gripVisible) 1f else 0f,
                androidx.compose.animation.core.tween(if (gripVisible) 200 else 600), label = "grip")
            if (awake && !expanded && todayP == 0f) {
                val gripW = if (lay.wide) dock.width() else 120f
                Box(Modifier.zIndex(5f).offset((dock.centerX() - gripW / 2).dp, (dock.top - 22f).dp).size(gripW.dp, 22.dp)
                    .tourTarget(TourStop.GRIP)
                    .semantics { contentDescription = "拉开面板" }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { gripPoke++ },
                            onDragEnd = { stretchEnd(gripDy); gripDy = 0f },
                            onDragCancel = { stretchEnd(0f); gripDy = 0f },
                        ) { c: androidx.compose.ui.input.pointer.PointerInputChange, d: Float -> c.consume(); gripDy += d / this.density; stretch(gripDy) }
                    }, contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.padding(bottom = 6.dp).size(52.dp, 10.dp).alpha(gripA)
                        .shadow(3.dp, androidx.compose.foundation.shape.CircleShape, ambientColor = Color.Black.copy(alpha = 0.2f), spotColor = Color.Black.copy(alpha = 0.2f))
                        .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.12f))), androidx.compose.foundation.shape.CircleShape)
                        .border(0.6.dp, Color.White.copy(alpha = 0.35f), androidx.compose.foundation.shape.CircleShape)
                        .semantics { contentDescription = if (gripA > 0.5f) "gripShown" else "gripHidden" })
                }
            }

            if (awake) androidx.compose.runtime.CompositionLocalProvider(LocalPanelColumns provides panelColumns(dockArea.width), LocalDockExtras provides DockExtras(
                likePlatforms = likePlatforms.map { it.tag }, likedOn = ui.likedOn.map { it.tag }.toSet(), commentCount = ui.commentCount,
                onLikeOnly = { p, on -> me.rrmm.yinduo.model.Platform.fromTag(p)?.let { vm.player.likeOnly(it, on) } },
                onRollerLong = { ui.current?.let { SongMenuCenter.present(it, fromDock = true) } },
                onCoverLong = { if (ui.current != null && !expanded) albumOpen = !albumOpen },
                onQuality = { if (ui.current != null) fxOpen = true },
                song = ui.current, onDownloadLong = { ui.current?.let { SongMenuCenter.present(it, fromDock = true, download = true) } },
                usingPlatform = ui.usingPlatform?.tag)) {
            // 再点一次评论 = 收回胶囊（iOS MusicDock）
            val toggleComments: () -> Unit = {
                if (SongMenuCenter.commentsOpen && expanded) { SongMenuCenter.commentsOpen = false; expanded = false }
                else if (ui.current != null) { SongMenuCenter.queueOpen = false; SongMenuCenter.commentsOpen = true; expanded = true }
            }
            MusicDockBar(
                lay, ui, height, ui.liked,
                onToggle = vm.player::toggle,
                onPage = { if (it > 0) vm.player.next() else vm.player.previous(strict = true) },
                onLike = { vm.player.toggleLike(likePlatforms) },
                onComments = toggleComments,
                onCover = { listenMode = !listenMode; YDPrefs.setBool(ctx, "listenMode", listenMode) },
                onSeek = { vm.player.seekTo(it) },
                albumOpen = albumOpen && !expanded,
                album = {
                    AlbumCard(ui, lay.cornerR, likePlatforms, vm.player,
                        onComments = toggleComments,
                        onSource = { sourceOpen = true })
                },
                onStretch = stretch,
                onStretchEnd = stretchEnd,
                dockW = dock.width(), hidden = todayP,
            ) { _ ->
                val covered = SongMenuCenter.commentsOpen || SongMenuCenter.queueOpen
                Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().alpha(if (covered) 0f else 1f)) {
                MusicPanelAggregate(
                    tab = PanelTab.entries[tab], onTab = { tab = it.ordinal },
                    today = { AggTodayPage(today, shelves, explore, ui, { list, i, name -> vm.player.playQueue(list, i, name) }, { vm.player.playFeed(it) }, off = agg.order.filter { it !in agg.platforms }) { tab = PanelTab.MINE.ordinal } },
                    mine = { AggMinePage(vm, agg, ui.current?.key, exporter) { list, i, name -> vm.player.playQueue(list, i, name) } },
                    search = { AggSearchPage(agg, ui.current?.key, { list, i, name -> vm.player.playQueue(list, i, name) }) { tab = PanelTab.MINE.ordinal } },
                    artist = { AggArtistPage(agg, ui.current?.key, { list, i, name -> vm.player.playQueue(list, i, name) }) { tab = PanelTab.MINE.ordinal } },
                    settings = { AggSettingsPage(vm, controller) },
                )
                }
                val cur = ui.current
                if (SongMenuCenter.commentsOpen && cur != null) Box(Modifier.fillMaxSize().swallowTaps()) {
                    androidx.compose.runtime.key(cur.key) { CommentsPanel(vm.repo, cur, agg) { SongMenuCenter.commentsOpen = false; expanded = false } }
                } else if (SongMenuCenter.queueOpen) Box(Modifier.fillMaxSize().swallowTaps()) {
                    PlayQueuePanel(vm.player, ui) { SongMenuCenter.queueOpen = false }
                }
                }
            }
            }
            if (pagerShown) TodayPager(lay, cards, vm.player, ui, todayAnim, stripA, gripA) { tab = PanelTab.MINE.ordinal; expanded = true }
            SongMenuOverlay(vm, agg, ui, lay.fullW, lay.inset + lay.liftUp + lay.collapsedH + 10f)
            if (moonOn) SleepMoon(lay.moon(dock.top)) { albumOpen = false; sleep.enter() }
            }
            if (sourceOpen) SourceSheet(vm, agg, ui) { sourceOpen = false }
            if (fxOpen) EffectsSheet(vm, ui) { fxOpen = false }
            PlayFailBanner(failBanner, max(24f, top)) { failBanner = null }
            androidx.compose.animation.AnimatedVisibility(sleep.active, enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(800)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(600))) { SleepOverlay(sleep, minute, layout.lyrics) }
            if (awake && sleep.askShown) SleepAskToast(sleep)
            if (OpsTour.stop != null) Box(Modifier.fillMaxSize().zIndex(10f)) { OpsTourOverlay(ctx) }
            NoticePopup()
            LanLoginHost(vm, agg)
            if (expiredPs.isNotEmpty()) androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.ackExpired() },
                title = { androidx.compose.material3.Text(expiredPs.joinToString("、") { PlatformBrand.name(it.tag) } + "登录已失效") },
                text = { androidx.compose.material3.Text("已自动退出登录。会员歌要重新登录后才能用官方音源播放，没登录时会借别家音源放。") },
                confirmButton = { androidx.compose.material3.TextButton({ vm.relogin(expiredPs.first()) }) { androidx.compose.material3.Text("重新登录") } },
                dismissButton = { androidx.compose.material3.TextButton({ vm.ackExpired() }) { androidx.compose.material3.Text("稍后") } },
            )
        }
    }
}

@Suppress("unused") private fun RectF.str() = "$left,$top,${width()}x${height()}"
