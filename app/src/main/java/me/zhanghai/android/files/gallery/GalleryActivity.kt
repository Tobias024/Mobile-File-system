package me.zhanghai.android.files.gallery

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.ChipGroup
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.createManageAppAllFilesAccessPermissionIntent
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.viewer.image.ImageViewerActivity
import me.zhanghai.android.files.viewer.video.VideoPlayerActivity
import java.util.Calendar

class GalleryActivity : AppActivity() {
    private enum class Filter { ALL, PHOTOS, VIDEOS }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView
    private lateinit var grantButton: View
    private var hadAccess = false
    private lateinit var layoutManager: GridLayoutManager
    private lateinit var adapter: GalleryAdapter

    private var allItems: List<MediaItem> = emptyList()
    private var filter = Filter.ALL
    private var albumMode = false
    private var currentAlbum: Album? = null
    private var spanCount = DEFAULT_SPAN_COUNT
    private var loadJob: Job? = null

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            reload(debounce = true)
        }
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            currentAlbum = null
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.gallery_activity)
        toolbar = findViewById(R.id.toolbar)
        recyclerView = findViewById(R.id.recyclerView)
        emptyView = findViewById(R.id.emptyView)
        emptyText = findViewById(R.id.emptyText)
        grantButton = findViewById(R.id.grantButton)
        grantButton.setOnClickListener { requestAccess() }
        hadAccess = hasAccess()
        setSupportActionBar(toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(isTaskRoot.not())

        spanCount = getPreferences(MODE_PRIVATE).getInt(KEY_SPAN_COUNT, DEFAULT_SPAN_COUNT)
        adapter = GalleryAdapter(::openMedia) { album ->
            currentAlbum = album
            render()
            recyclerView.scrollToPosition(0)
        }
        layoutManager = GridLayoutManager(this, spanCount).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isFullSpan(position)) layoutManager.spanCount else 1
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.adapter = adapter
        recyclerView.setHasFixedSize(true)
        recyclerView.setItemViewCacheSize(spanCount * 4)
        recyclerView.itemAnimator = null

        findViewById<ChipGroup>(R.id.filterChips).setOnCheckedStateChangeListener { _, ids ->
            filter = when (ids.firstOrNull()) {
                R.id.chipPhotos -> Filter.PHOTOS
                R.id.chipVideos -> Filter.VIDEOS
                else -> Filter.ALL
            }
            render()
        }
        findViewById<ChipGroup>(R.id.modeChips).setOnCheckedStateChangeListener { _, ids ->
            albumMode = ids.firstOrNull() == R.id.chipAlbums
            currentAlbum = null
            render()
            recyclerView.scrollToPosition(0)
        }
        onBackPressedDispatcher.addCallback(this, backCallback)

        contentResolver.registerContentObserver(
            MediaStore.Files.getContentUri("external"), true, mediaObserver
        )
        reload(debounce = false)
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the system "All files access" screen.
        val access = hasAccess()
        if (access != hadAccess) {
            hadAccess = access
            reload(debounce = false)
        }
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            hadAccess = hasAccess()
            reload(debounce = false)
        }

    private fun hasAccess(): Boolean =
        if (Environment::class.supportsExternalStorageManager()) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun requestAccess() {
        if (Environment::class.supportsExternalStorageManager()) {
            try {
                startActivity(
                    Environment::class.createManageAppAllFilesAccessPermissionIntent(packageName)
                )
            } catch (e: ActivityNotFoundException) {
                e.printStackTrace()
            }
        } else {
            requestPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        contentResolver.unregisterContentObserver(mediaObserver)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.gallery, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }
            R.id.action_columns -> {
                spanCount = if (spanCount >= MAX_SPAN_COUNT) MIN_SPAN_COUNT else spanCount + 1
                getPreferences(MODE_PRIVATE).edit().putInt(KEY_SPAN_COUNT, spanCount).apply()
                render()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun isAlbumGrid(): Boolean = albumMode && currentAlbum == null

    private fun reload(debounce: Boolean) {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            if (debounce) {
                delay(RELOAD_DEBOUNCE_MILLIS)
            }
            allItems = try {
                MediaRepository.query(this@GalleryActivity)
            } catch (e: SecurityException) {
                e.printStackTrace()
                emptyList()
            }
            render()
        }
    }

    private fun filteredItems(): List<MediaItem> {
        val album = currentAlbum
        return allItems.filter {
            (album == null || it.bucketId == album.bucketId) && when (filter) {
                Filter.ALL -> true
                Filter.PHOTOS -> !it.isVideo
                Filter.VIDEOS -> it.isVideo
            }
        }
    }

    private fun render() {
        val items = filteredItems()
        val album = currentAlbum
        backCallback.isEnabled = album != null
        val targetSpanCount = if (isAlbumGrid()) ALBUM_COLUMNS else spanCount
        if (layoutManager.spanCount != targetSpanCount) {
            layoutManager.spanCount = targetSpanCount
        }
        val rows = if (isAlbumGrid()) {
            MediaRepository.albums(items).map { GalleryRow.AlbumRow(it) }
        } else {
            buildTimeline(items)
        }
        adapter.submitList(rows)
        toolbar.title = if (album != null) {
            "~/" + album.name
        } else {
            getString(R.string.gallery_title)
        }
        toolbar.subtitle = resources.getQuantityString(
            R.plurals.gallery_item_count, items.size, items.size
        )
        emptyView.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        val access = hasAccess()
        emptyText.setText(if (access) R.string.gallery_empty else R.string.gallery_no_access)
        grantButton.visibility = if (access) View.GONE else View.VISIBLE
    }

    private fun buildTimeline(items: List<MediaItem>): List<GalleryRow> {
        val rows = ArrayList<GalleryRow>(items.size + items.size / 8)
        val calendar = Calendar.getInstance()
        var currentDay = -1L
        var headerIndex = -1
        var headerCount = 0
        for (item in items) {
            calendar.timeInMillis = item.date
            val day = calendar.get(Calendar.YEAR) * 1000L + calendar.get(Calendar.DAY_OF_YEAR)
            if (day != currentDay) {
                if (headerIndex >= 0) {
                    rows[headerIndex] = (rows[headerIndex] as GalleryRow.Header)
                        .copy(count = headerCount)
                }
                currentDay = day
                headerIndex = rows.size
                headerCount = 0
                rows += GalleryRow.Header(formatDay(item.date), 0)
            }
            rows += GalleryRow.Media(item)
            ++headerCount
        }
        if (headerIndex >= 0) {
            rows[headerIndex] = (rows[headerIndex] as GalleryRow.Header).copy(count = headerCount)
        }
        return rows
    }

    private fun formatDay(millis: Long): String =
        when {
            DateUtils.isToday(millis) -> getString(R.string.gallery_today)
            DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) ->
                getString(R.string.gallery_yesterday)
            else -> DateUtils.formatDateTime(
                this, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or
                    DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_YEAR
            )
        }

    private fun openMedia(item: MediaItem) {
        if (item.isVideo) {
            startActivity(
                Intent(this, VideoPlayerActivity::class.java)
                    .setDataAndType(item.uri, item.mimeType)
                    .putExtra(Intent.EXTRA_TITLE, item.path.substringAfterLast('/'))
            )
            return
        }
        // Swipe through the photos of the current view, in the same order.
        var images = filteredItems().filter { !it.isVideo }
        var position = images.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        if (images.size > IMAGE_VIEWER_PATH_LIST_SIZE_MAX) {
            val start = (position - IMAGE_VIEWER_PATH_LIST_SIZE_MAX / 2)
                .coerceIn(0, images.size - IMAGE_VIEWER_PATH_LIST_SIZE_MAX)
            images = images.subList(start, start + IMAGE_VIEWER_PATH_LIST_SIZE_MAX)
            position -= start
        }
        val paths: List<Path> = images.map { Paths.get(it.path) }
        val intent = Intent(this, ImageViewerActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(item.uri, item.mimeType)
        ImageViewerActivity.putExtras(intent, paths, position)
        startActivity(intent)
    }

    companion object {
        private const val KEY_SPAN_COUNT = "span_count"
        private const val DEFAULT_SPAN_COUNT = 4
        private const val MIN_SPAN_COUNT = 2
        private const val MAX_SPAN_COUNT = 6
        private const val ALBUM_COLUMNS = 2
        private const val RELOAD_DEBOUNCE_MILLIS = 500L
        private const val IMAGE_VIEWER_PATH_LIST_SIZE_MAX = 1000
    }
}
