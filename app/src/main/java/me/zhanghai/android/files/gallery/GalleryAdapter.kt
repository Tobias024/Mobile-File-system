package me.zhanghai.android.files.gallery

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.MediaThumbnail
import java.util.Locale

sealed class GalleryRow {
    data class Header(val label: String, val count: Int) : GalleryRow()
    data class Media(val item: MediaItem) : GalleryRow()
    data class AlbumRow(val album: Album) : GalleryRow()
}

class GalleryAdapter(
    private val onMediaClick: (MediaItem) -> Unit,
    private val onAlbumClick: (Album) -> Unit
) : ListAdapter<GalleryRow, RecyclerView.ViewHolder>(DIFF) {
    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long =
        when (val row = getItem(position)) {
            is GalleryRow.Header -> row.label.hashCode().toLong() shl 32
            is GalleryRow.Media -> row.item.id
            is GalleryRow.AlbumRow -> row.album.bucketId xor ALBUM_ID_MASK
        }

    override fun getItemViewType(position: Int): Int =
        when (getItem(position)) {
            is GalleryRow.Header -> TYPE_HEADER
            is GalleryRow.Media -> TYPE_MEDIA
            is GalleryRow.AlbumRow -> TYPE_ALBUM
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(
                inflater.inflate(R.layout.gallery_header_item, parent, false)
            )
            TYPE_MEDIA -> MediaHolder(
                inflater.inflate(R.layout.gallery_media_item, parent, false)
            )
            else -> AlbumHolder(inflater.inflate(R.layout.gallery_album_item, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is GalleryRow.Header -> (holder as HeaderHolder).bind(row)
            is GalleryRow.Media -> (holder as MediaHolder).bind(row.item)
            is GalleryRow.AlbumRow -> (holder as AlbumHolder).bind(row.album)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        when (holder) {
            is MediaHolder -> holder.thumbnail.dispose()
            is AlbumHolder -> holder.cover.dispose()
        }
    }

    fun isFullSpan(position: Int): Boolean = getItem(position) is GalleryRow.Header

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val text: TextView = view.findViewById(R.id.text)
        fun bind(row: GalleryRow.Header) {
            text.text = itemView.context.getString(R.string.gallery_header_format, row.label, row.count)
        }
    }

    private inner class MediaHolder(view: View) : RecyclerView.ViewHolder(view) {
        val thumbnail: ImageView = view.findViewById(R.id.thumbnail)
        private val badge: TextView = view.findViewById(R.id.badge)
        private var item: MediaItem? = null

        init {
            view.setOnClickListener { item?.let(onMediaClick) }
        }

        fun bind(item: MediaItem) {
            this.item = item
            thumbnail.load(MediaThumbnail(item.uri, item.id, item.isVideo)) {
                crossfade(false)
                placeholder(R.color.terminal_surface_container)
                error(R.color.terminal_surface_container_high)
            }
            if (item.isVideo) {
                badge.visibility = View.VISIBLE
                badge.text = "▶ " + formatDuration(item.durationMillis)
            } else {
                badge.visibility = View.GONE
            }
        }
    }

    private inner class AlbumHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.cover)
        private val name: TextView = view.findViewById(R.id.name)
        private val count: TextView = view.findViewById(R.id.count)
        private var album: Album? = null

        init {
            view.setOnClickListener { album?.let(onAlbumClick) }
        }

        fun bind(album: Album) {
            this.album = album
            cover.load(MediaThumbnail(album.cover.uri, album.cover.id, album.cover.isVideo)) {
                crossfade(false)
                placeholder(R.color.terminal_surface_container)
                error(R.color.terminal_surface_container_high)
            }
            name.text = album.name.ifEmpty { "/" }
            count.text = itemView.context.resources.getQuantityString(
                R.plurals.gallery_item_count, album.count, album.count
            )
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_MEDIA = 1
        private const val TYPE_ALBUM = 2
        private const val ALBUM_ID_MASK = 0x5A5A5A5A00000000L

        fun formatDuration(millis: Long): String {
            val totalSeconds = millis / 1000
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
            }
        }

        private val DIFF = object : DiffUtil.ItemCallback<GalleryRow>() {
            override fun areItemsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                when {
                    oldItem is GalleryRow.Media && newItem is GalleryRow.Media ->
                        oldItem.item.id == newItem.item.id
                    oldItem is GalleryRow.Header && newItem is GalleryRow.Header ->
                        oldItem.label == newItem.label
                    oldItem is GalleryRow.AlbumRow && newItem is GalleryRow.AlbumRow ->
                        oldItem.album.bucketId == newItem.album.bucketId
                    else -> false
                }

            override fun areContentsTheSame(oldItem: GalleryRow, newItem: GalleryRow): Boolean =
                oldItem == newItem
        }
    }
}
