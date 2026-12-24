package me.rrmm.yinduo

import android.app.Application
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.net.PrefsStore

class YinDuoApp : Application() {
    lateinit var repo: MusicRepository
        private set

    /** 播放器跟着 App 走，不跟界面：按返回退出界面后歌还在放，再打开要接得上队列和进度。 */
    val player by lazy { me.rrmm.yinduo.player.PlayerController(this, repo) }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        repo = MusicRepository(PrefsStore(this, "yinduo"))
        me.rrmm.yinduo.player.CacheLimit.startMonitoring(this)
    }
}
