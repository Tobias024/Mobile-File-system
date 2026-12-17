package me.zhanghai.android.files.coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import coil.size.pxOrElse
import java.io.IOException

/** A MediaStore item whose thumbnail comes from the system thumbnail cache (fast path). */
data class MediaThumbnail(val uri: Uri, val id: Long, val isVideo: Boolean)

class MediaThumbnailKeyer : Keyer<MediaThumbnail> {
    override fun key(data: MediaThumbnail, options: Options): String = "media-thumbnail:${data.uri}"
}

class MediaThumbnailFetcher(
    private val data: MediaThumbnail,
    private val options: Options,
    private val context: Context
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val width = options.size.width.pxOrElse { DEFAULT_SIZE }.coerceAtMost(MAX_SIZE)
        val height = options.size.height.pxOrElse { DEFAULT_SIZE }.coerceAtMost(MAX_SIZE)
        val contentResolver = context.contentResolver
        val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentResolver.loadThumbnail(data.uri, android.util.Size(width, height), null)
        } else {
            @Suppress("DEPRECATION")
            if (data.isVideo) {
                MediaStore.Video.Thumbnails.getThumbnail(
                    contentResolver, data.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            } else {
                MediaStore.Images.Thumbnails.getThumbnail(
                    contentResolver, data.id, MediaStore.Images.Thumbnails.MINI_KIND, null
                )
            }
        }
        bitmap ?: throw IOException("No thumbnail for ${data.uri}")
        return DrawableResult(BitmapDrawable(context.resources, bitmap), true, DataSource.DISK)
    }

    class Factory(private val context: Context) : Fetcher.Factory<MediaThumbnail> {
        override fun create(data: MediaThumbnail, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbnailFetcher(data, options, context)
    }

    companion object {
        private const val DEFAULT_SIZE = 384
        private const val MAX_SIZE = 1024
    }
}
