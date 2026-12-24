package me.rrmm.yinduo.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/** 边听边存：同一首歌第二次播放直接读本地。上限 2GB，按最近最少使用淘汰。 */
@UnstableApi
object MediaCache {
    @Volatile private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(context.cacheDir, "media"),
            LeastRecentlyUsedCacheEvictor(2L * 1024 * 1024 * 1024),
            StandaloneDatabaseProvider(context),
        ).also { cache = it }
    }

    /** 网络流 + 边听边存：播放器和秒开缓存共用（同样的请求头、同一份缓存）。 */
    fun source(context: Context): androidx.media3.datasource.cache.CacheDataSource.Factory =
        androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(get(context))
            .setUpstreamDataSourceFactory(androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(me.rrmm.yinduo.net.Http.client)
                .setUserAgent("Mozilla/5.0 (Linux; Android) YinDuo/0.1")
                .setDefaultRequestProperties(mapOf("Referer" to "https://y.qq.com/")))
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
}
