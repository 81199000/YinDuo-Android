package me.rrmm.yinduo.net

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 全 App 共用一个 OkHttp：连接池、DNS 缓存只建一份。不自动管 Cookie，各平台自己管。 */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}

class ApiException(message: String, val code: Int = -1) : Exception(message)
class NeedLoginException(platform: String) : Exception("$platform 需要登录")
