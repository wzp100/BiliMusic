package com.hanversion.bilimusic.android

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.hanversion.bilimusic.android.core.BiliSession
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient

@HiltAndroidApp
class BiliMusicApp : Application(), ImageLoaderFactory {

    /**
     * B 站图片 CDN 对缺少 Referer 的请求有时会返回 403，
     * 这里给 Coil 配一个带站点请求头的 OkHttp 客户端。
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val request = chain.request().newBuilder()
                        .header("Referer", "https://www.bilibili.com")
                        .header("User-Agent", BiliSession.USER_AGENT)
                        .build()
                    chain.proceed(request)
                }
                .build()
        }
        .crossfade(true)
        .build()
}
