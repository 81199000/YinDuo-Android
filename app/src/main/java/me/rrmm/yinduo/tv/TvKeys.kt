package me.rrmm.yinduo.tv

/** 从上到下：选歌页 → 选专辑 → 正在播放 → 进度条 → 按钮排；菜单和退出确认盖在最上面。 */
enum class TvLayer { PICKER, SHELF, PLAYING, PROGRESS, BUTTONS, MENU, EXIT }

enum class TvKey { LEFT, RIGHT, UP, DOWN, OK, BACK, MENU }

sealed interface TvAct {
    data object Toggle : TvAct
    data object Next : TvAct
    data object Previous : TvAct
    data object Quit : TvAct
    data class Jump(val index: Int) : TvAct
    data class Browse(val index: Int) : TvAct
    data class Seek(val ms: Long) : TvAct
    data class Press(val button: Int) : TvAct
}

/** 按键那一刻播放器的情况。 */
data class TvFacts(val count: Int, val index: Int, val positionMs: Long, val durationMs: Long)

/** seekMs：进度条上还没松手的目标时间，松手才真正跳。 */
data class TvState(val layer: TvLayer = TvLayer.PLAYING, val cursor: Int = 0, val seekMs: Long? = null, val button: Int = 0)

/**
 * 遥控器按键规则：上下换层，左右操作当前这一层。纯逻辑，时间由外面传进来，TvKeysTest 直接测。
 * 选歌页、菜单、退出确认里的移动和点选交给界面自己的焦点，这里只管返回键。
 */
class TvKeys(private val buttons: Int, private val onState: (TvState) -> Unit = {}, private val emit: (TvAct) -> Unit) {
    var state = TvState(); private set

    private var held: TvKey? = null
    private var heldSince = 0L
    private var holdUsed = false
    private var heldLayer = TvLayer.PLAYING
    private var lastMove = 0L
    private var lastInput = 0L
    private var seekBase = 0L
    private var seekAt = Long.MIN_VALUE / 2

    private fun set(s: TvState) { if (s != state) { state = s; onState(s) } }

    fun go(layer: TvLayer, now: Long) {
        lastInput = now
        set(state.copy(layer = layer, seekMs = null, button = if (layer == TvLayer.BUTTONS) state.button else 0))
    }

    /** 返回 true = 这一下归这里管，不再往界面传。 */
    fun down(k: TvKey, repeat: Int, now: Long, f: TvFacts): Boolean {
        lastInput = now
        val first = repeat == 0 || held != k
        if (first) {
            // 换层后还按着的旧键不算新的一下
            if (repeat > 0) return isOwn(state.layer)
            held = k; heldSince = now; holdUsed = false; heldLayer = state.layer; lastMove = now
        }
        val layer = state.layer
        if (k == TvKey.BACK) { if (first) back(now); return true }
        if (!isOwn(layer)) {
            // 按着确定弹出菜单：手还没松，别让菜单第一项被点中
            if (!first && heldLayer != layer) return true
            held = null
            return false
        }
        if (k == TvKey.MENU) { if (first) openMenu(now, f); return true }
        when (layer) {
            TvLayer.PLAYING -> playing(k, first, now, f)
            TvLayer.SHELF -> shelf(k, first, now, f)
            TvLayer.PROGRESS -> progress(k, first, now, f)
            else -> buttons(k, first, now)
        }
        return true
    }

    fun up(k: TvKey, now: Long): Boolean {
        if (held != k) return isOwn(state.layer)
        lastInput = now
        val same = heldLayer == state.layer
        val short = !holdUsed
        held = null
        if (state.layer == TvLayer.PLAYING && same && short) when (k) {
            TvKey.LEFT -> emit(TvAct.Previous)
            TvKey.RIGHT -> emit(TvAct.Next)
            TvKey.OK -> emit(TvAct.Toggle)
            else -> {}
        }
        if (k == TvKey.LEFT || k == TvKey.RIGHT) state.seekMs?.let { ms ->
            seekBase = ms; seekAt = now
            set(state.copy(seekMs = null)); emit(TvAct.Seek(ms))
        }
        return true
    }

    /** 没按着键时到点收起：选专辑 6 秒、进度条和按钮排 5 秒。 */
    fun tick(now: Long) {
        if (held != null) return
        val limit = when (state.layer) {
            TvLayer.SHELF -> SHELF_IDLE
            TvLayer.PROGRESS, TvLayer.BUTTONS -> BAR_IDLE
            else -> return
        }
        if (now - lastInput >= limit) go(TvLayer.PLAYING, now)
    }

    /** 窗口失去焦点时收不到松手：放弃按到一半的动作。 */
    fun cancel() { held = null; set(state.copy(seekMs = null)) }

    private fun isOwn(l: TvLayer) = l == TvLayer.PLAYING || l == TvLayer.SHELF || l == TvLayer.PROGRESS || l == TvLayer.BUTTONS

    private fun back(now: Long) = go(if (state.layer == TvLayer.PLAYING) TvLayer.EXIT else TvLayer.PLAYING, now)

    private fun openMenu(now: Long, f: TvFacts) = go(if (f.count > 0) TvLayer.MENU else TvLayer.PICKER, now)

    private fun openShelf(now: Long, f: TvFacts, step: Int) {
        if (f.count <= 0) { go(TvLayer.PICKER, now); return }
        go(TvLayer.SHELF, now)
        moveCursor(f.index.coerceAtLeast(0) + step, f)
    }

    private fun moveCursor(to: Int, f: TvFacts) {
        val i = to.coerceIn(0, (f.count - 1).coerceAtLeast(0))
        set(state.copy(cursor = i)); emit(TvAct.Browse(i))
    }

    private fun playing(k: TvKey, first: Boolean, now: Long, f: TvFacts) {
        val long = !first && !holdUsed
        when (k) {
            TvKey.LEFT, TvKey.RIGHT -> if (long && now - heldSince >= HOLD_SHELF && f.count > 0) {
                holdUsed = true; lastMove = now
                openShelf(now, f, if (k == TvKey.LEFT) -1 else 1)
            }
            TvKey.OK -> if (long && now - heldSince >= HOLD_MENU) { holdUsed = true; openMenu(now, f) }
            TvKey.UP -> if (first) openShelf(now, f, 0)
            TvKey.DOWN -> if (first && f.count > 0) go(TvLayer.PROGRESS, now)
            else -> {}
        }
    }

    private fun shelf(k: TvKey, first: Boolean, now: Long, f: TvFacts) {
        when (k) {
            TvKey.LEFT, TvKey.RIGHT -> if (first || now - lastMove >= SHELF_REPEAT) {
                lastMove = now
                moveCursor(state.cursor + if (k == TvKey.LEFT) -1 else 1, f)
            }
            TvKey.OK -> if (first) { val i = state.cursor; go(TvLayer.PLAYING, now); emit(TvAct.Jump(i)) }
            TvKey.UP -> if (first) go(TvLayer.PICKER, now)
            TvKey.DOWN -> if (first) go(TvLayer.PLAYING, now)
            else -> {}
        }
    }

    private fun progress(k: TvKey, first: Boolean, now: Long, f: TvFacts) {
        when (k) {
            TvKey.LEFT, TvKey.RIGHT -> if (f.durationMs > 0 && (first || now - lastMove >= SEEK_REPEAT)) {
                lastMove = now
                val age = now - heldSince
                val step = if (age < 1500) 10_000L else if (age < 4000) 20_000L else 30_000L
                // 刚跳过去时播放器报的还是旧位置，连点要接着上一次的目标算
                val from = state.seekMs ?: if (now - seekAt < SEEK_SETTLE) seekBase else f.positionMs
                val to = (from + if (k == TvKey.LEFT) -step else step).coerceIn(0L, (f.durationMs - 1000).coerceAtLeast(0L))
                set(state.copy(seekMs = to))
            }
            TvKey.OK -> if (first) emit(TvAct.Toggle)
            TvKey.UP -> if (first) go(TvLayer.PLAYING, now)
            TvKey.DOWN -> if (first) go(TvLayer.BUTTONS, now)
            else -> {}
        }
    }

    private fun buttons(k: TvKey, first: Boolean, now: Long) {
        if (!first) return
        when (k) {
            TvKey.LEFT -> set(state.copy(button = (state.button - 1).coerceAtLeast(0)))
            TvKey.RIGHT -> set(state.copy(button = (state.button + 1).coerceAtMost(buttons - 1)))
            TvKey.OK -> emit(TvAct.Press(state.button))
            TvKey.UP -> go(TvLayer.PROGRESS, now)
            else -> {}
        }
    }

    companion object {
        const val HOLD_SHELF = 450L
        const val HOLD_MENU = 600L
        const val SHELF_REPEAT = 110L
        const val SEEK_REPEAT = 180L
        const val SEEK_SETTLE = 800L
        const val SHELF_IDLE = 6000L
        const val BAR_IDLE = 5000L
    }
}
