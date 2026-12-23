package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.extraPath

class VideoPlayerActivity : AppActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var titleView: TextView
    private lateinit var titleBar: View
    private var player: ExoPlayer? = null
    private var resumePosition = 0L
    private var resumePlayWhenReady = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.video_player_activity)
        playerView = findViewById(R.id.playerView)
        titleView = findViewById(R.id.title)
        titleBar = findViewById(R.id.titleBar)
        findViewById<View>(R.id.editButton).setOnClickListener {
            startActivity(
                Intent(this, VideoEditorActivity::class.java)
                    .setDataAndType(uri, intent.type ?: "video/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .apply { intent.extraPath?.let { extraPath = it } }
            )
        }
        titleView.text = intent.getStringExtra(Intent.EXTRA_TITLE) ?: getDisplayName(uri)
        // Keep the controls clear of the status bar and the 3-button navigation bar; the video
        // itself still draws edge to edge.
        val controller = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controller)
        ViewCompat.setOnApplyWindowInsetsListener(playerView) { _, insets ->
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            controller?.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                titleBar.visibility = visibility
                setSystemBarsVisible(visibility == android.view.View.VISIBLE)
            }
        )
        if (savedInstanceState != null) {
            resumePosition = savedInstanceState.getLong(STATE_POSITION)
            resumePlayWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
        }
    }

    override fun onStart() {
        super.onStart()
        val uri = intent.data ?: return
        player = ExoPlayer.Builder(this).build().also { player ->
            playerView.player = player
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    Toast.makeText(
                        this@VideoPlayerActivity, error.localizedMessage, Toast.LENGTH_LONG
                    ).show()
                }
            })
            player.setMediaItem(MediaItem.fromUri(uri), resumePosition)
            player.playWhenReady = resumePlayWhenReady
            player.prepare()
        }
        playerView.keepScreenOn = true
    }

    override fun onStop() {
        super.onStop()
        player?.let {
            resumePosition = it.currentPosition
            resumePlayWhenReady = it.playWhenReady
            it.release()
        }
        player = null
        playerView.player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        player?.let {
            resumePosition = it.currentPosition
            resumePlayWhenReady = it.playWhenReady
        }
        outState.putLong(STATE_POSITION, resumePosition)
        outState.putBoolean(STATE_PLAY_WHEN_READY, resumePlayWhenReady)
    }

    private fun getDisplayName(uri: Uri): String? =
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: Uri.decode(uri.lastPathSegment ?: "").substringAfterLast('/')

    private fun setSystemBarsVisible(visible: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val STATE_POSITION = "position"
        private const val STATE_PLAY_WHEN_READY = "play_when_ready"
    }
}
