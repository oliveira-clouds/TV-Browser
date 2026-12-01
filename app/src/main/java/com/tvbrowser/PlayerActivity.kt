package com.tvbrowser

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlin.math.min

/**
 * Player nativo (ExoPlayer) otimizado para controle remoto de TV:
 * - OK / PLAY_PAUSE: pausa ou retoma
 * - ← / →: volta ou avança 10 s (30 s se segurar)
 * - ↑ / ↓: ajusta velocidade (0.5x até 3.0x)
 * - BACK: sai do player
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private lateinit var player: ExoPlayer
    private lateinit var surface: SurfaceView
    private lateinit var hudBox: LinearLayout
    private lateinit var hudTitle: TextView
    private lateinit var hudInfo: TextView
    private lateinit var hudProgress: ProgressBar

    private val handler = Handler(Looper.getMainLooper())
    private val hideHud = Runnable {
        if (::player.isInitialized && player.playWhenReady) hudBox.visibility = View.GONE
    }
    private val tickHud = object : Runnable {
        override fun run() {
            if (hudBox.visibility == View.VISIBLE && ::player.isInitialized) {
                refreshHudText()
                handler.postDelayed(this, 500)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val uri: Uri = intent.data ?: run { finish(); return }
        val referer = intent.getStringExtra("referer")
        val ua = intent.getStringExtra("ua")
        val cookie = intent.getStringExtra("cookie")
        val title = intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: "Reproduzindo vídeo"

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener {
                if (hudBox.visibility == View.VISIBLE) {
                    player.playWhenReady = !player.playWhenReady
                }
                showHud()
            }
        }
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        hudBox = buildHud(title)
        root.addView(hudBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(36), 0, dp(36), dp(28))
        })
        setContentView(root)

        val headers = linkedMapOf<String, String>()
        if (!referer.isNullOrBlank()) headers["Referer"] = referer
        if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
        if (!ua.isNullOrBlank()) httpFactory.setUserAgent(ua)
        if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)

        val url = uri.toString().substringBefore('?').substringBefore('#')
        val mime = when {
            url.endsWith(".m3u8", true) -> MimeTypes.APPLICATION_M3U8
            url.endsWith(".mpd", true) -> MimeTypes.APPLICATION_MPD
            else -> null
        }

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(httpFactory))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15000, 30000, 1500, 2000)
                    .build()
            )
            .build()
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                fit(size.width, size.height, size.pixelWidthHeightRatio)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshHudText()
                if (!isPlaying && player.playbackState == Player.STATE_READY) showHud()
            }

            override fun onPlaybackStateChanged(state: Int) {
                refreshHudText()
                if (state == Player.STATE_ENDED) finish()
            }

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

    private fun buildHud(title: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xCC0E1525.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x44FFFFFF)
            }
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }

        hudTitle = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 1
        }

        hudProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            val bg = GradientDrawable().apply { setColor(0x44FFFFFF); cornerRadius = dp(4).toFloat() }
            val fg = ClipDrawable(
                GradientDrawable().apply { setColor(0xFF3DDC84.toInt()); cornerRadius = dp(4).toFloat() },
                Gravity.LEFT,
                ClipDrawable.HORIZONTAL
            )
            progressDrawable = LayerDrawable(arrayOf(bg, fg)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
        }

        hudInfo = TextView(this).apply {
            setTextColor(0xFFE2E8F0.toInt())
            textSize = 14f
        }

        val hint = TextView(this).apply {
            text = "OK: Play/Pause  •  ←/→: ±10s  •  ↑/↓: Velocidade  •  BACK: Sair"
            setTextColor(0xFF94A3B8.toInt())
            textSize = 12f
        }

        box.addView(hudTitle)
        box.addView(hudProgress, LinearLayout.LayoutParams(-1, dp(7)).apply {
            topMargin = dp(8); bottomMargin = dp(8)
        })
        box.addView(hudInfo)
        box.addView(hint, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        return box
    }

    private fun fit(w: Int, h: Int, par: Float) {
        if (w <= 0 || h <= 0) return
        val dw = window.decorView.width.toFloat()
        val dh = window.decorView.height.toFloat()
        if (dw < 50 || dh < 50) return
        val scale = min(dw / (w * par), dh / h)
        surface.layoutParams = FrameLayout.LayoutParams((w * par * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun refreshHudText() {
        if (!::player.isInitialized) return
        val pos = player.currentPosition.coerceAtLeast(0)
        val dur = player.duration
        val state = when {
            player.playbackState == Player.STATE_BUFFERING -> "⏳ Carregando"
            player.playWhenReady -> "▶ Reproduzindo"
            else -> "⏸ Pausado"
        }
        val timeText = if (dur > 0) "${fmt(pos)} / ${fmt(dur)}" else "${fmt(pos)} • AO VIVO"
        hudInfo.text = "$state    $timeText    %.2fx".format(player.playbackParameters.speed)
        hudProgress.progress = if (dur > 0) ((pos * 1000L) / dur).toInt().coerceIn(0, 1000) else 0
    }

    private fun showHud() {
        refreshHudText()
        hudBox.visibility = View.VISIBLE
        handler.removeCallbacks(hideHud)
        handler.removeCallbacks(tickHud)
        handler.postDelayed(tickHud, 500)
        if (player.playWhenReady) handler.postDelayed(hideHud, 3500)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        val jump = if (event.repeatCount > 2) 30_000L else 10_000L
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                player.playWhenReady = !player.playWhenReady
            KeyEvent.KEYCODE_MEDIA_PLAY -> player.playWhenReady = true
            KeyEvent.KEYCODE_MEDIA_PAUSE -> player.playWhenReady = false
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND ->
                player.seekTo((player.currentPosition - jump).coerceAtLeast(0))
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                val target = player.currentPosition + jump
                player.seekTo(if (player.duration > 0) target.coerceAtMost(player.duration) else target)
            }
            KeyEvent.KEYCODE_DPAD_UP ->
                player.setPlaybackSpeed((player.playbackParameters.speed + 0.25f).coerceAtMost(3f))
            KeyEvent.KEYCODE_DPAD_DOWN ->
                player.setPlaybackSpeed((player.playbackParameters.speed - 0.25f).coerceAtLeast(0.5f))
            KeyEvent.KEYCODE_BACK -> {
                finish()
                return true
            }
            else -> return super.dispatchKeyEvent(event)
        }
        showHud()
        return true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onPause() {
        super.onPause()
        if (::player.isInitialized) player.playWhenReady = false
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) player.release()
    }
}