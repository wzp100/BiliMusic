package com.hanversion.bilimusic.android.player

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * 在打开数据源时把 `bilimusic://track?...` 占位地址替换为真实音源。
 *
 * 这样队列可以整批交给 ExoPlayer，音源在真正播放到该曲目时才解析，
 * 起播、切歌与自动连播共用同一条链路。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class BiliResolvingDataSource(
    private val upstream: DataSource,
    private val resolver: TrackResolver,
) : DataSource {

    private var resolvedUri: Uri? = null

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        if (uri.scheme != TrackResolver.SCHEME) {
            resolvedUri = uri
            return upstream.open(dataSpec)
        }
        val target = try {
            resolver.resolveBlocking(uri)
        } catch (error: Exception) {
            throw IOException(error.message ?: "音源解析失败", error)
        }
        resolvedUri = target
        return upstream.open(dataSpec.withUri(target))
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = resolvedUri ?: upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    @Throws(IOException::class)
    override fun close() {
        upstream.close()
    }

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val resolver: TrackResolver,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            BiliResolvingDataSource(upstreamFactory.createDataSource(), resolver)
    }
}
