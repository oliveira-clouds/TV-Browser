package com.tvbrowser

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.min

/**
 * Player de vídeo integrado (ExoPlayer) com controles de controle remoto:
 * OK pausa/retoma, ←/→ ±10 s, ↑/↓ velocidade, BACK sai.
 * Buffer curto para aparelhos com pouca RAM.
 */
class PlayerActivity : Activity() {
    private lateinit var player: ExoPlayer
    private lateinit var surface: SurfaceView
    private lateinit var hud: TextView
    private val hideHud = Runnable { hud.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri = intent.data ?: run { finish(); return }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        hud = TextView(this)
        hud.setTextColor(Color.WHITE)
        hud.setBackgroundColor(0x99000000.toInt())
        hud.setPadding(24, 12, 24, 12)
        hud.textSize = 15f
        hud.visibility = View.GONE
        root.addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(0, 0, 0, 48)
        })
        setContentView(root)

        val url = uri.toString()
        val mime = when {
            url.endsWith(".m3u8", true) -> MimeTypes.APPLICATION_M3U8
            url.endsWith(".mpd", true) -> MimeTypes.APPLICATION_MPD
            else -> null
        }
        player = ExoPlayer.Builder(this)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 25000, 1500, 1500).build())
            .build()
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) { fit(size.width, size.height, size.pixelWidthHeightRatio) }
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@PlayerActivity, "Erro ao reproduzir o vídeo", Toast.LENGTH_SHORT).show()
                finish()
            }
        })
        player.setMediaItem(MediaItem.Builder().setUri(uri).setMimeType(mime).build())
        player.prepare()
        player.playWhenReady = true
        showHud()
    }

    /** Mantém a proporção da imagem (letterbox) sem depender do media3-ui. */
    private fun fit(w: Int, h: Int, par: Float) {
        if (w <= 0 || h <= 0) return
        val dw = window.decorView.width.toFloat()
        val dh = window.decorView.height.toFloat()
        if (dw < 50 || dh < 50) return
        val scale = min(dw / (w * par), dh / h)
        surface.layoutParams = FrameLayout.LayoutParams((w * par * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
    }

    private fun showHud() {
        val fmt = { s: Long -> "%02d:%02d".format(s / 60, s % 60) }
        val d = if (player.duration > 0) fmt(player.duration / 1000) else "--:--"
        hud.text = "${fmt(player.currentPosition / 1000)} / $d   %.2fx".format(player.playbackParameters.speed)
        hud.visibility = View.VISIBLE
        hud.removeCallbacks(hideHud)
        hud.postDelayed(hideHud, 2500)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE ->
                player.playWhenReady = !player.playWhenReady
            KeyEvent.KEYCODE_DPAD_LEFT -> player.seekTo((player.currentPosition - 10000).coerceAtLeast(0))
            KeyEvent.KEYCODE_DPAD_RIGHT -> player.seekTo(player.currentPosition + 10000)
            KeyEvent.KEYCODE_DPAD_UP -> player.setPlaybackSpeed((player.playbackParameters.speed + 0.25f).coerceAtMost(3f))
            KeyEvent.KEYCODE_DPAD_DOWN -> player.setPlaybackSpeed((player.playbackParameters.speed - 0.25f).coerceAtLeast(0.5f))
            KeyEvent.KEYCODE_BACK -> { finish(); return true }
            else -> return super.onKeyDown(keyCode, event)
        }
        showHud()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::player.isInitialized) player.release()
    }
}
