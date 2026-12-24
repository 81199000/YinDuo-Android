package me.rrmm.yinduo.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * App 在不在前台（MainActivity onResume / onPause 更新），扫码轮询用，照 iOS QRLoginForeground：
 * 切去别的 App 时停轮询；一回来立刻查一次，而不是等满这一轮间隔。
 */
object AppForeground {
    @Volatile var active = true

    /** 请求进行中切走又回来：丢掉这次请求马上重问（被挂起的请求否则要等到超时）。 */
    class Away : CancellationException("app went to background")

    suspend fun waitActive() { while (!active) delay(300) }

    suspend fun pause(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        var away = false
        while (System.currentTimeMillis() < deadline) {
            delay(250)
            if (!active) away = true else if (away) break
        }
        waitActive()
    }

    suspend fun <T> request(op: suspend () -> T): T = coroutineScope {
        val job = async { op() }
        val watch = launch {
            var away = !active
            while (true) { delay(250); if (!active) away = true else if (away) { job.cancel(Away()); break } }
        }
        try { job.await() } finally { watch.cancel() }
    }
}
