package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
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

class VideoPlayerActivity : AppActivity() {
    private lateinit var playerView: PlayerView
    private lateinit var titleView: TextView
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
        titleView.text = intent.getStringExtra(Intent.EXTRA_TITLE)
            ?: uri.lastPathSegment?.substringAfterLast('/')
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                titleView.visibility = visibility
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
