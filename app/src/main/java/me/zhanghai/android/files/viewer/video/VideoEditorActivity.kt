package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SpeedParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.RangeSlider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.extraPath
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Video editor v1 on Media3 Transformer (hardware encoders, offline): trim, rotate, crop to an
 * aspect ratio, speed and mute. Every preview is done on the player/views, so nothing is encoded
 * until export. Export always writes a new file next to the original.
 */
@OptIn(UnstableApi::class)
class VideoEditorActivity : AppActivity() {
    private lateinit var toolbar: MaterialToolbar
    private lateinit var playerView: PlayerView
    private lateinit var cropOverlay: CropOverlayView
    private lateinit var playButton: MaterialButton
    private lateinit var rangeLabel: TextView
    private lateinit var thumbnailStrip: LinearLayout
    private lateinit var rangeSlider: RangeSlider
    private lateinit var rotateButton: MaterialButton
    private lateinit var muteSwitch: MaterialSwitch

    private lateinit var sourceUri: Uri
    private var sourcePath: String? = null
    private var displayName = "video.mp4"
    private var player: ExoPlayer? = null

    private var durationMs = 0L
    private var videoWidth = 0
    private var videoHeight = 0
    private var startMs = 0L
    private var endMs = 0L
    private var rotationDegrees = 0
    private var aspectRatio: Float? = null
    private var speed = 1f

    private var transformer: Transformer? = null
    private var outputFile: File? = null
    private var progressDialog: AlertDialog? = null
    private var progressIndicator: LinearProgressIndicator? = null

    private val handler = Handler(Looper.getMainLooper())
    private val loopChecker = object : Runnable {
        override fun run() {
            player?.let {
                // Keep the preview inside the trimmed range.
                if (it.isPlaying && it.currentPosition >= endMs) {
                    it.seekTo(startMs)
                }
            }
            handler.postDelayed(this, LOOP_CHECK_INTERVAL_MILLIS)
        }
    }
    private val progressPoller = object : Runnable {
        private val holder = ProgressHolder()
        override fun run() {
            val transformer = transformer ?: return
            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                progressIndicator?.setProgressCompat(holder.progress, true)
            }
            handler.postDelayed(this, PROGRESS_POLL_INTERVAL_MILLIS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }
        sourceUri = uri
        setContentView(R.layout.video_editor_activity)
        toolbar = findViewById(R.id.toolbar)
        playerView = findViewById(R.id.playerView)
        cropOverlay = findViewById(R.id.cropOverlay)
        playButton = findViewById(R.id.playButton)
        rangeLabel = findViewById(R.id.rangeLabel)
        thumbnailStrip = findViewById(R.id.thumbnailStrip)
        rangeSlider = findViewById(R.id.rangeSlider)
        rotateButton = findViewById(R.id.rotateButton)
        muteSwitch = findViewById(R.id.muteSwitch)
        setSupportActionBar(toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        displayName = queryDisplayName(uri) ?: displayName
        sourcePath = resolveFilePath(uri)
        toolbar.title = getString(R.string.video_editor_title_format, displayName)

        playButton.setOnClickListener { togglePlayback() }
        playerView.setOnClickListener { togglePlayback() }
        rotateButton.setOnClickListener {
            rotationDegrees = (rotationDegrees + 90) % 360
            updateRotationPreview()
        }
        findViewById<ChipGroup>(R.id.cropChips).setOnCheckedStateChangeListener { _, ids ->
            aspectRatio = when (ids.firstOrNull()) {
                R.id.crop1x1 -> 1f
                R.id.crop4x5 -> 4f / 5f
                R.id.crop9x16 -> 9f / 16f
                R.id.crop16x9 -> 16f / 9f
                else -> null
            }
            cropOverlay.aspectRatio = aspectRatio
        }
        findViewById<ChipGroup>(R.id.speedChips).setOnCheckedStateChangeListener { _, ids ->
            speed = when (ids.firstOrNull()) {
                R.id.speed05 -> 0.5f
                R.id.speed15 -> 1.5f
                R.id.speed2 -> 2f
                else -> 1f
            }
            player?.setPlaybackSpeed(speed)
            updateRangeLabel()
        }
        muteSwitch.setOnCheckedChangeListener { _, isChecked ->
            player?.volume = if (isChecked) 0f else 1f
        }
        rangeSlider.values = listOf(0f, 1f)
        rangeSlider.setLabelFormatter { formatTime(it.toLong()) }
        rangeSlider.addOnChangeListener { slider, _, fromUser ->
            val newStart = slider.values[0].toLong()
            val newEnd = slider.values[1].toLong()
            if (fromUser) {
                // Show the frame at the handle being dragged.
                player?.seekTo(if (newStart != startMs) newStart else newEnd)
            }
            startMs = newStart
            endMs = newEnd
            updateRangeLabel()
        }
        playerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateRotationPreview()
        }

        setupPlayer()
        loadMetadata()
    }

    override fun onStart() {
        super.onStart()
        handler.post(loopChecker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(loopChecker)
        player?.pause()
        updatePlayButton()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        transformer?.cancel()
        outputFile?.takeIf { transformer != null }?.delete()
        player?.release()
        player = null
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.video_editor, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }
            R.id.action_export -> {
                export()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun setupPlayer() {
        val player = ExoPlayer.Builder(this).build()
        this.player = player
        playerView.player = player
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayButton()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    // The player reports the size with the file's own rotation already applied.
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    updateRotationPreview()
                }
            }
        })
        player.setMediaItem(MediaItem.fromUri(sourceUri))
        player.prepare()
    }

    private fun loadMetadata() {
        lifecycleScope.launch {
            val (duration, frames) = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this@VideoEditorActivity, sourceUri)
                    val duration = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull() ?: 0L
                    val frames = ArrayList<Bitmap?>(THUMBNAIL_COUNT)
                    val frameHeight = (resources.displayMetrics.density * 48).toInt()
                    for (i in 0 until THUMBNAIL_COUNT) {
                        val timeUs = duration * 1000 * (2 * i + 1) / (2 * THUMBNAIL_COUNT)
                        frames += getFrame(retriever, timeUs, frameHeight)
                    }
                    duration to frames
                } catch (e: Exception) {
                    e.printStackTrace()
                    0L to emptyList<Bitmap?>()
                } finally {
                    retriever.release()
                }
            }
            if (duration <= 0) {
                Toast.makeText(
                    this@VideoEditorActivity, R.string.video_editor_error_open, Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }
            durationMs = duration
            startMs = 0
            endMs = duration
            rangeSlider.valueFrom = 0f
            rangeSlider.valueTo = duration.toFloat()
            rangeSlider.values = listOf(0f, duration.toFloat())
            rangeSlider.minSeparation = minOf(MIN_CLIP_MILLIS, duration).toFloat()
            for (frame in frames) {
                thumbnailStrip.addView(
                    ImageView(this@VideoEditorActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(frame)
                        layoutParams = LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
                        )
                    }
                )
            }
            updateRangeLabel()
        }
    }

    private fun getFrame(retriever: MediaMetadataRetriever, timeUs: Long, height: Int): Bitmap? {
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, height * 2, height
            )
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.let { full ->
                    val width = (height.toFloat() * full.width / full.height).toInt()
                        .coerceAtLeast(1)
                    Bitmap.createScaledBitmap(full, width, height, true)
                        .also { if (it != full) full.recycle() }
                }
        }
        return frame
    }

    private fun togglePlayback() {
        val player = player ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.currentPosition < startMs || player.currentPosition >= endMs) {
                player.seekTo(startMs)
            }
            player.play()
        }
    }

    private fun updatePlayButton() {
        val playing = player?.isPlaying == true
        playButton.setIconResource(
            if (playing) R.drawable.pause_icon_white_24dp else R.drawable.play_icon_white_24dp
        )
    }

    private fun updateRotationPreview() {
        val quarterTurn = rotationDegrees % 180 != 0
        playerView.rotation = rotationDegrees.toFloat()
        // A rotated view keeps its bounds, so shrink it until the rotated video fits again.
        val viewWidth = playerView.width.toFloat()
        val viewHeight = playerView.height.toFloat()
        val scale = if (quarterTurn && viewWidth > 0 && viewHeight > 0 && videoWidth > 0) {
            val fitted = minOf(viewWidth / videoWidth, viewHeight / videoHeight)
            val rotatedFit = minOf(viewWidth / videoHeight, viewHeight / videoWidth)
            rotatedFit / fitted
        } else {
            1f
        }
        playerView.scaleX = scale
        playerView.scaleY = scale
        rotateButton.text = getString(R.string.video_editor_rotation_format, rotationDegrees)
        if (quarterTurn) {
            cropOverlay.setVideoSize(videoHeight, videoWidth)
        } else {
            cropOverlay.setVideoSize(videoWidth, videoHeight)
        }
    }

    private fun updateRangeLabel() {
        val length = ((endMs - startMs) / speed).toLong()
        rangeLabel.text = getString(
            R.string.video_editor_range_format, formatTime(startMs), formatTime(endMs),
            formatTime(length)
        )
    }

    private fun isTrimOnly(): Boolean =
        rotationDegrees == 0 && aspectRatio == null && speed == 1f && !muteSwitch.isChecked

    private fun export() {
        if (transformer != null || durationMs <= 0) {
            return
        }
        player?.pause()
        val output = createOutputFile()
        outputFile = output

        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .apply { if (endMs < durationMs) setEndPositionMs(endMs) }
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(clipping)
            .build()
        val videoEffects = ArrayList<Effect>()
        if (rotationDegrees != 0) {
            // Transformer rotates counter-clockwise; the preview button turns clockwise.
            videoEffects += ScaleAndRotateTransformation.Builder()
                .setRotationDegrees((360 - rotationDegrees).toFloat())
                .build()
        }
        aspectRatio?.let {
            videoEffects += Presentation.createForAspectRatio(
                it, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            )
        }
        val editedMediaItem = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(muteSwitch.isChecked)
            .setEffects(Effects(emptyList(), videoEffects))
            .apply {
                if (speed != 1f) {
                    setSpeed(SpeedParameters(ConstantSpeedProvider(speed), true))
                }
            }
            .build()

        val transformer = Transformer.Builder(this)
            // Only the edges get re-encoded, the rest is copied: near-instant and lossless.
            .experimentalSetTrimOptimizationEnabled(isTrimOnly())
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    onExportFinished(output, null)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    onExportFinished(output, exportException)
                }
            })
            .build()
        this.transformer = transformer
        showProgressDialog()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        transformer.start(editedMediaItem, output.path)
        handler.post(progressPoller)
    }

    private fun onExportFinished(output: File, error: Exception?) {
        transformer = null
        handler.removeCallbacks(progressPoller)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progressDialog?.dismiss()
        progressDialog = null
        if (error != null) {
            error.printStackTrace()
            output.delete()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.video_editor_error_title)
                .setMessage(error.localizedMessage ?: error.javaClass.simpleName)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        // Index the new file so it shows up in the gallery right away.
        MediaScannerConnection.scanFile(this, arrayOf(output.path), null) { _, uri ->
            runOnUiThread {
                if (isDestroyed) {
                    return@runOnUiThread
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.video_editor_saved_title)
                    .setMessage(output.path)
                    .setPositiveButton(R.string.video_editor_saved_open) { _, _ ->
                        val target = uri ?: return@setPositiveButton
                        startActivity(
                            Intent(this, VideoPlayerActivity::class.java)
                                .setDataAndType(target, "video/mp4")
                                .putExtra(Intent.EXTRA_TITLE, output.name)
                        )
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }
        }
    }

    private fun showProgressDialog() {
        val view = layoutInflater.inflate(R.layout.video_editor_progress_dialog, null)
        progressIndicator = view.findViewById(R.id.progress)
        view.findViewById<TextView>(R.id.message).setText(
            if (isTrimOnly()) {
                R.string.video_editor_exporting_fast
            } else {
                R.string.video_editor_exporting
            }
        )
        progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.video_editor_export)
            .setView(view)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                transformer?.cancel()
                transformer = null
                handler.removeCallbacks(progressPoller)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                outputFile?.delete()
            }
            .show()
    }

    /** "<name>_edit_<timestamp>.mp4" next to the original when writable, else in Movies/Edited. */
    private fun createOutputFile(): File {
        val baseName = displayName.substringBeforeLast('.')
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val fileName = "${baseName}_edit_$timestamp.mp4"
        val sourceDirectory = sourcePath?.let { File(it).parentFile }
        val directory = if (sourceDirectory != null && sourceDirectory.canWrite()) {
            sourceDirectory
        } else {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "Edited"
            ).apply { mkdirs() }
        }
        return File(directory, fileName)
    }

    private fun queryDisplayName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: Uri.decode(uri.lastPathSegment ?: "").substringAfterLast('/').ifEmpty { null }

    private fun resolveFilePath(uri: Uri): String? {
        intent.extraPath?.let { if (it.isLinuxPath) return it.toFile().path }
        if (uri.scheme == "file") {
            return uri.path
        }
        @Suppress("DEPRECATION")
        return try {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            null
        }
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = millis / 1000
        val tenths = (millis % 1000) / 100
        return String.format(
            Locale.ROOT, "%02d:%02d.%d", totalSeconds / 60, totalSeconds % 60, tenths
        )
    }

    private class ConstantSpeedProvider(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    companion object {
        private const val THUMBNAIL_COUNT = 10
        private const val MIN_CLIP_MILLIS = 500L
        private const val LOOP_CHECK_INTERVAL_MILLIS = 50L
        private const val PROGRESS_POLL_INTERVAL_MILLIS = 250L
    }
}
