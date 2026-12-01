package com.tvbrowser

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.VideoSupportFragment
import androidx.leanback.app.VideoSupportFragmentGlueHost
import androidx.leanback.media.PlaybackTransportControlGlue
import androidx.leanback.widget.Action
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.PlaybackControlsRow
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.leanback.LeanbackPlayerAdapter

/**
 * Player nativo oficial Android TV usando Media3 + Leanback:
 * - VideoSupportFragment + PlaybackTransportControlGlue + LeanbackPlayerAdapter
 * - Suporte a HLS, DASH, MP4 e faixas combinadas (MergingMediaSource)
 */
@OptIn(UnstableApi::class)
class PlayerActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(androidx.leanback.R.style.Theme_Leanback)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        PlayerSession.active = true

        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }

        if (savedInstanceState == null) {
            val args = Bundle().apply {
                putString("url", uri.toString())
                putString("audio_url", intent.getStringExtra("audio_url"))
                putString("mime", intent.getStringExtra("mime"))
                putString("referer", intent.getStringExtra("referer"))
                putString("origin", intent.getStringExtra("origin"))
                putString("ua", intent.getStringExtra("ua"))
                putString("cookie", intent.getStringExtra("cookie"))
                putString("title", intent.getStringExtra("title"))
            }
            val frag = TvVideoFragment().apply { arguments = args }
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, frag)
                .commit()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val frag = supportFragmentManager.findFragmentById(android.R.id.content) as? TvVideoFragment
        if (frag != null && frag.handleMediaKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        PlayerSession.active = false
        PlayerSession.cooldownUntil = System.currentTimeMillis() + 5000L
    }

    class TvVideoFragment : VideoSupportFragment() {
        private var player: ExoPlayer? = null
        private var adapter: LeanbackPlayerAdapter? = null
        private var glue: TvTransportGlue? = null
        private var audioManager: AudioManager? = null
        private var focusRequest: AudioFocusRequest? = null
        private var streamUrl: String = ""
        private var started = false

        private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            val p = player ?: return@OnAudioFocusChangeListener
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> p.pause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> p.volume = 0.3f
                AudioManager.AUDIOFOCUS_GAIN -> p.volume = 1.0f
            }
        }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val ctx = requireContext()
            val args = arguments ?: run { requireActivity().finish(); return }
            streamUrl = args.getString("url").orEmpty()
            if (streamUrl.isBlank()) { requireActivity().finish(); return }

            val audioUrl = args.getString("audio_url")
            val mimeHint = args.getString("mime").orEmpty()
            val referer = args.getString("referer")
            val origin = args.getString("origin")
            val ua = args.getString("ua")
            val cookie = args.getString("cookie")
            val titleText = args.getString("title")?.takeIf { it.isNotBlank() } ?: "TV Browser Player"

            audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            requestAudioFocus()

            val headers = linkedMapOf<String, String>()
            if (!referer.isNullOrBlank()) headers["Referer"] = referer
            if (!origin.isNullOrBlank()) headers["Origin"] = origin
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)
            if (!ua.isNullOrBlank()) httpFactory.setUserAgent(ua)
            if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)

            val uri = Uri.parse(streamUrl)
            val cleanPath = streamUrl.substringBefore('?').substringBefore('#').lowercase()
            val isHls = mimeHint == "hls" || cleanPath.endsWith(".m3u8") || streamUrl.contains(".m3u8", true)
            val isDash = mimeHint == "dash" || cleanPath.endsWith(".mpd") || streamUrl.contains(".mpd", true)

            val mediaSource = runCatching {
                when {
                    !audioUrl.isNullOrBlank() -> {
                        val vSrc = ProgressiveMediaSource.Factory(httpFactory)
                            .createMediaSource(MediaItem.fromUri(uri))
                        val aSrc = ProgressiveMediaSource.Factory(httpFactory)
                            .createMediaSource(MediaItem.fromUri(Uri.parse(audioUrl)))
                        MergingMediaSource(true, vSrc, aSrc)
                    }
                    isHls -> {
                        HlsMediaSource.Factory(httpFactory)
                            .setAllowChunklessPreparation(true)
                            .createMediaSource(
                                MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                            )
                    }
                    isDash -> {
                        DashMediaSource.Factory(httpFactory)
                            .createMediaSource(
                                MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build()
                            )
                    }
                    else -> {
                        DefaultMediaSourceFactory(ctx)
                            .setDataSourceFactory(httpFactory)
                            .createMediaSource(MediaItem.fromUri(uri))
                    }
                }
            }.getOrElse {
                failAndReturn()
                return
            }

            val exo = ExoPlayer.Builder(ctx)
                .setLoadControl(
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15000, 30000, 1500, 2000)
                        .build()
                )
                .build()
            player = exo

            exo.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) started = true
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && isAdded) {
                        requireActivity().finish()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    failAndReturn()
                }
            })

            val leanbackAdapter = LeanbackPlayerAdapter(ctx, exo, 250)
            adapter = leanbackAdapter

            glue = TvTransportGlue(ctx, leanbackAdapter, exo).apply {
                host = VideoSupportFragmentGlueHost(this@TvVideoFragment)
                isControlsOverlayAutoHideEnabled = true
                isSeekEnabled = true
                title = titleText
                subtitle = if (isHls) "HLS" else if (isDash) "DASH" else "Player Nativo Android TV"
            }

            exo.setMediaSource(mediaSource)
            exo.prepare()
            exo.playWhenReady = true
        }

        private fun failAndReturn() {
            if (!isAdded) return
            PlayerSession.failedUrls.add(streamUrl)
            Toast.makeText(
                requireContext(),
                if (started) "Stream interrompido, voltando ao site" else "Stream protegido/incompatível, usando player do site",
                Toast.LENGTH_SHORT
            ).show()
            requireActivity().finish()
        }

        fun handleMediaKey(event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN) return false
            val p = player ?: return false
            val g = glue ?: return false
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (p.isPlaying) g.pause() else g.play()
                    showControlsOverlay(true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { g.play(); showControlsOverlay(true); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { g.pause(); showControlsOverlay(true); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    p.seekTo((p.currentPosition - 15_000L).coerceAtLeast(0))
                    showControlsOverlay(true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    val target = p.currentPosition + 15_000L
                    p.seekTo(if (p.duration > 0) target.coerceAtMost(p.duration) else target)
                    showControlsOverlay(true)
                    return true
                }
            }
            return false
        }

        private fun requestAudioFocus() {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }

        private fun abandonAudioFocus() {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
        }

        override fun onPause() {
            super.onPause()
            glue?.pause()
        }

        override fun onDestroyView() {
            super.onDestroyView()
            abandonAudioFocus()
            glue = null
            adapter = null
            player?.release()
            player = null
        }
    }

    class TvTransportGlue(
        context: Context,
        adapter: LeanbackPlayerAdapter,
        private val exo: ExoPlayer
    ) : PlaybackTransportControlGlue<LeanbackPlayerAdapter>(context, adapter) {

        private val rewindAction = PlaybackControlsRow.RewindAction(context)
        private val fastForwardAction = PlaybackControlsRow.FastForwardAction(context)

        override fun onCreatePrimaryActions(primaryActionsAdapter: ArrayObjectAdapter) {
            super.onCreatePrimaryActions(primaryActionsAdapter)
            primaryActionsAdapter.add(rewindAction)
            primaryActionsAdapter.add(fastForwardAction)
        }

        override fun onActionClicked(action: Action) {
            when (action) {
                rewindAction -> exo.seekTo((exo.currentPosition - 15_000L).coerceAtLeast(0))
                fastForwardAction -> {
                    val target = exo.currentPosition + 15_000L
                    exo.seekTo(if (exo.duration > 0) target.coerceAtMost(exo.duration) else target)
                }
                else -> super.onActionClicked(action)
            }
        }
    }
}