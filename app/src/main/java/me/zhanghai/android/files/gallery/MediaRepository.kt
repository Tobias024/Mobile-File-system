package me.zhanghai.android.files.gallery

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val path: String,
    val mimeType: String,
    val isVideo: Boolean,
    /** Milliseconds since epoch: date taken, falling back to date modified. */
    val date: Long,
    val durationMillis: Long,
    val bucketId: Long,
    val bucketName: String,
    val size: Long
)

data class Album(val bucketId: Long, val name: String, val cover: MediaItem, val count: Int)

object MediaRepository {
    // These are plain column names of the MediaStore "files" table and exist on all API levels.
    private const val COLUMN_DATE_TAKEN = "datetaken"
    private const val COLUMN_DURATION = "duration"
    private const val COLUMN_BUCKET_ID = "bucket_id"
    private const val COLUMN_BUCKET_DISPLAY_NAME = "bucket_display_name"

    suspend fun query(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            COLUMN_DATE_TAKEN,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            COLUMN_DURATION,
            COLUMN_BUCKET_ID,
            COLUMN_BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"
        val items = ArrayList<MediaItem>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"), projection, selection, null, null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val dataIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val mimeIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            val typeIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val takenIndex = cursor.getColumnIndexOrThrow(COLUMN_DATE_TAKEN)
            val modifiedIndex =
                cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val durationIndex = cursor.getColumnIndexOrThrow(COLUMN_DURATION)
            val bucketIdIndex = cursor.getColumnIndexOrThrow(COLUMN_BUCKET_ID)
            val bucketNameIndex = cursor.getColumnIndexOrThrow(COLUMN_BUCKET_DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            items.ensureCapacity(cursor.count)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataIndex) ?: continue
                val id = cursor.getLong(idIndex)
                val isVideo =
                    cursor.getInt(typeIndex) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val baseUri = if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                val taken = if (cursor.isNull(takenIndex)) 0L else cursor.getLong(takenIndex)
                val date = if (taken > 0) taken else cursor.getLong(modifiedIndex) * 1000
                items += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(baseUri, id),
                    path = path,
                    mimeType = cursor.getString(mimeIndex)
                        ?: if (isVideo) "video/*" else "image/*",
                    isVideo = isVideo,
                    date = date,
                    durationMillis = if (cursor.isNull(durationIndex)) {
                        0L
                    } else {
                        cursor.getLong(durationIndex)
                    },
                    bucketId = cursor.getLong(bucketIdIndex),
                    bucketName = cursor.getString(bucketNameIndex) ?: "",
                    size = cursor.getLong(sizeIndex)
                )
            }
        }
        // Sorting here instead of in SQL: MediaProvider restricts expressions in sortOrder.
        items.sortByDescending { it.date }
        items
    }

    fun albums(items: List<MediaItem>): List<Album> {
        val groups = LinkedHashMap<Long, MutableList<MediaItem>>()
        // Items are sorted newest first, so the first item of each bucket is its cover.
        for (item in items) {
            groups.getOrPut(item.bucketId) { ArrayList() } += item
        }
        return groups.map { (bucketId, list) ->
            Album(bucketId, list.first().bucketName, list.first(), list.size)
        }
    }
}
