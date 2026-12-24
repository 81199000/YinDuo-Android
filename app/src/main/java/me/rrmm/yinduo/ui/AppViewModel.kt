package me.rrmm.yinduo.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import me.rrmm.yinduo.YinDuoApp
import me.rrmm.yinduo.model.Account
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerController

data class ListState(val loading: Boolean = false, val songs: List<Song> = emptyList(), val error: String? = null)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as YinDuoApp).repo
    val player: PlayerController = (app as YinDuoApp).player

    val platform = MutableStateFlow(Platform.NETEASE)
    val daily = MutableStateFlow(ListState())
    val search = MutableStateFlow(ListState())
    val playlists = MutableStateFlow<List<PlaylistInfo>>(emptyList())
    val openedPlaylist = MutableStateFlow<Pair<PlaylistInfo, ListState>?>(null)
    private val _accounts = MutableStateFlow<Map<Platform, Account?>>(emptyMap())
    val accounts: StateFlow<Map<Platform, Account?>> = _accounts

    /** 刚查出登录失效、已自动退出的平台（弹窗提醒重新登录，看完 ackExpired）。同 iOS YDPlatforms.expired。 */
    val expired = MutableStateFlow<List<Platform>>(emptyList())
    /** 「重新登录」：面板拉开到「我的」并展开这家的登录块（iOS ReloginNav）。 */
    val reloginOpen = MutableStateFlow(0)
    val reloginPending = MutableStateFlow<String?>(null)
    private val checking = HashSet<Platform>()
    private var qqRenewal: kotlinx.coroutines.Job? = null

    init {
        player.connect()
        refreshAll()
        viewModelScope.launch { bootstrapLogins() }
    }

    fun ackExpired() { expired.value = emptyList() }
    fun relogin(p: Platform?) { ackExpired(); reloginPending.value = p?.tag; reloginOpen.value++ }

    /** 启动：QQ 快过期先续期并起续期循环；网易云每天续一次 Cookie（iOS AccountStore.bootstrapPlatform / refreshCookieIfNeeded）。 */
    private suspend fun bootstrapLogins() {
        if (repo.qq.isLoggedIn) { repo.qq.refreshCredentialIfNeeded(); scheduleQQRenewal() }
        if (repo.netease.client.isLoggedIn) {
            val sp = getApplication<Application>().getSharedPreferences("yd_settings", 0)
            val today = java.time.LocalDate.now().toEpochDay()
            if (sp.getLong("auth.lastCookieRefresh", -1) < today) {
                sp.edit().putLong("auth.lastCookieRefresh", today).apply()
                repo.netease.refreshLogin()
            }
        }
    }

    /** App 开着时一直守着 QQ 登录：到点（过期前 6 小时）续 musickey。 */
    fun scheduleQQRenewal() {
        qqRenewal?.cancel()
        qqRenewal = viewModelScope.launch {
            while (true) {
                val wait = repo.qq.nextRenewalCheckDelay() ?: return@launch
                kotlinx.coroutines.delay(wait)
                if (!repo.qq.isLoggedIn) return@launch
                repo.qq.refreshCredentialIfNeeded()
            }
        }
    }

    /** 扫码 / 手机号登录成功后（iOS qqLoginDidUpdate）。 */
    fun loggedIn(p: Platform) { if (p == Platform.QQ) scheduleQQRenewal(); refreshAll() }

    /** 逐家向官方核对登录还在不在；确认失效（不是网络不通）就退出并记进 expired（iOS checkLogins）。 */
    fun checkLogins(only: Platform? = null) = viewModelScope.launch {
        for (p in listOf(Platform.QISHUI, Platform.NETEASE, Platform.QQ, Platform.KUGOU, Platform.BODIAN)) {
            if (only != null && only != p) continue
            if (!repo.isLoggedIn(p) || !checking.add(p)) continue
            try {
                val v = when (p) { Platform.NETEASE -> repo.netease.validity(); Platform.QQ -> repo.qq.validity(); Platform.QISHUI -> repo.qishui.validity(); Platform.KUGOU -> repo.kugou.validity(); Platform.BODIAN -> repo.bodian.validity() }
                if (v != false) continue
                repo.logout(p)
                if (p !in expired.value) expired.value = expired.value + p
                refreshAll()
            } finally { checking.remove(p) }
        }
    }

    fun switchPlatform(p: Platform) { if (platform.value != p) { platform.value = p; search.value = ListState(); refreshAll() } }

    fun refreshAll() {
        loadDaily(); loadPlaylists(); refreshAccounts()
    }

    fun refreshAccounts() = viewModelScope.launch {
        val m = HashMap<Platform, Account?>()
        if (repo.qishui.isLoggedIn) runCatching { repo.qishui.refreshProfile() }
        for (p in listOf(Platform.QISHUI, Platform.NETEASE, Platform.QQ, Platform.KUGOU, Platform.BODIAN)) m[p] = runCatching { repo.account(p) }.getOrNull()
        _accounts.value = m
    }

    fun loadDaily() = viewModelScope.launch {
        val p = platform.value
        daily.value = ListState(loading = true)
        daily.value = runCatching { ListState(songs = repo.daily(p)) }
            .getOrElse { ListState(error = it.message ?: "加载失败") }
    }

    fun doSearch(keyword: String) = viewModelScope.launch {
        if (keyword.isBlank()) return@launch
        search.value = ListState(loading = true)
        search.value = runCatching { ListState(songs = repo.search(platform.value, keyword.trim())) }
            .getOrElse { ListState(error = it.message ?: "搜索失败") }
    }

    fun loadPlaylists() = viewModelScope.launch {
        playlists.value = runCatching { repo.playlists(platform.value) }.getOrDefault(emptyList())
    }

    fun openPlaylist(pl: PlaylistInfo?) {
        if (pl == null) { openedPlaylist.value = null; return }
        openedPlaylist.value = pl to ListState(loading = true)
        viewModelScope.launch {
            val st = runCatching { ListState(songs = repo.playlistSongs(pl)) }.getOrElse { ListState(error = it.message) }
            if (openedPlaylist.value?.first == pl) openedPlaylist.value = pl to st
        }
    }

    fun logout(p: Platform) = viewModelScope.launch { repo.logout(p); refreshAll() }

}
