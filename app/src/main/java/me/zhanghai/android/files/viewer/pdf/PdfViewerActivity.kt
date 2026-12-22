package me.zhanghai.android.files.viewer.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.chrisbanes.photoview.PhotoView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import java.util.concurrent.Executors

/**
 * Lightweight PDF viewer on top of the platform PdfRenderer: no extra libraries, fully offline.
 * PdfRenderer is not thread-safe, so every access goes through a single-thread dispatcher.
 */
class PdfViewerActivity : AppActivity() {
    private val renderExecutor = Executors.newSingleThreadExecutor()
    private val renderDispatcher = renderExecutor.asCoroutineDispatcher()

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    /** Page aspect ratios (height / width), read once so placeholders have the right size. */
    private var pageRatios = FloatArray(0)

    private val pageCache = object : LruCache<Int, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var recyclerView: RecyclerView
    private lateinit var pageIndicator: TextView
    private lateinit var zoomView: PhotoView
    private var zoomJob: Job? = null

    private val closeZoomCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            hideZoom()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }
        setContentView(R.layout.pdf_viewer_activity)
        toolbar = findViewById(R.id.toolbar)
        recyclerView = findViewById(R.id.recyclerView)
        pageIndicator = findViewById(R.id.pageIndicator)
        zoomView = findViewById(R.id.zoomView)
        setSupportActionBar(toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        toolbar.title = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: Uri.decode(uri.lastPathSegment ?: "").substringAfterLast('/')
            .ifEmpty { getString(R.string.pdf_viewer_title) }
        zoomView.maximumScale = 6f
        onBackPressedDispatcher.addCallback(this, closeZoomCallback)

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.setItemViewCacheSize(4)
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updatePageIndicator()
            }
        })

        lifecycleScope.launch {
            val ratios = try {
                withContext(renderDispatcher) {
                    val descriptor = contentResolver.openFileDescriptor(uri, "r")
                        ?: throw IllegalStateException("Cannot open $uri")
                    fileDescriptor = descriptor
                    val pdfRenderer = PdfRenderer(descriptor)
                    renderer = pdfRenderer
                    FloatArray(pdfRenderer.pageCount) { index ->
                        pdfRenderer.openPage(index).use { it.height.toFloat() / it.width }
                    }
                }
            } catch (e: Exception) {
                // SecurityException for password-protected files, IOException for corrupt ones.
                e.printStackTrace()
                Toast.makeText(
                    this@PdfViewerActivity,
                    getString(R.string.pdf_viewer_error, e.localizedMessage ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }
            pageRatios = ratios
            recyclerView.adapter = PageAdapter()
            updatePageIndicator()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        renderExecutor.execute {
            renderer?.close()
            fileDescriptor?.close()
        }
        renderExecutor.shutdown()
        pageCache.evictAll()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun updatePageIndicator() {
        val layoutManager = recyclerView.layoutManager as LinearLayoutManager
        val position = layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0)
        pageIndicator.text = getString(R.string.pdf_viewer_page_format, position + 1, pageRatios.size)
    }

    /** Renders a page at [width] pixels wide, on the render thread. */
    private suspend fun renderPage(index: Int, width: Int): Bitmap =
        withContext(renderDispatcher) {
            val pdfRenderer = renderer!!
            pdfRenderer.openPage(index).use { page ->
                val height = (width * page.height.toFloat() / page.width).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }

    private fun showZoom(index: Int) {
        zoomJob?.cancel()
        zoomView.setImageBitmap(pageCache.get(index))
        zoomView.visibility = View.VISIBLE
        closeZoomCallback.isEnabled = true
        zoomJob = lifecycleScope.launch {
            // Higher resolution render so zooming in stays sharp; capped to keep memory bounded.
            val ratio = pageRatios[index]
            var width = (recyclerView.width * ZOOM_RENDER_SCALE).toInt()
            if (width * ratio > MAX_ZOOM_DIMENSION) {
                width = (MAX_ZOOM_DIMENSION / ratio).toInt()
            }
            width = width.coerceAtMost(MAX_ZOOM_DIMENSION)
            val bitmap = renderPage(index, width)
            zoomView.setImageBitmap(bitmap)
        }
    }

    private fun hideZoom() {
        zoomJob?.cancel()
        zoomView.visibility = View.GONE
        zoomView.setImageDrawable(null)
        closeZoomCallback.isEnabled = false
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount(): Int = pageRatios.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder =
            PageHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.pdf_viewer_page_item, parent, false)
            )

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.bind(position)
        }

        override fun onViewRecycled(holder: PageHolder) {
            holder.unbind()
        }
    }

    private inner class PageHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val image: ImageView = view.findViewById(R.id.image)
        private var job: Job? = null
        private var index = -1

        init {
            view.setOnClickListener { if (index >= 0) showZoom(index) }
        }

        fun bind(index: Int) {
            this.index = index
            val width = recyclerView.width - recyclerView.paddingLeft - recyclerView.paddingRight -
                (itemView.layoutParams as ViewGroup.MarginLayoutParams).let {
                    it.leftMargin + it.rightMargin
                }
            image.layoutParams.height = (width * pageRatios[index]).toInt()
            image.requestLayout()
            val cached = pageCache.get(index)
            if (cached != null) {
                image.setImageBitmap(cached)
                return
            }
            image.setImageDrawable(null)
            job?.cancel()
            job = lifecycleScope.launch {
                val bitmap = renderPage(index, width.coerceAtLeast(1))
                pageCache.put(index, bitmap)
                if (this@PageHolder.index == index) {
                    image.setImageBitmap(bitmap)
                }
            }
        }

        fun unbind() {
            job?.cancel()
            job = null
            index = -1
            image.setImageDrawable(null)
        }
    }

    companion object {
        private const val ZOOM_RENDER_SCALE = 2.5f
        private const val MAX_ZOOM_DIMENSION = 4096
    }
}
