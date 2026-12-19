package com.tvbrowser

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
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
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.leanback.LeanbackPlayerAdapter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.hypot

/**
 * Player nativo oficial Android TV usando Media3 + Leanback:
 * - Tela cheia imersiva + sensorLandscape no celular
 * - Auto-ocultação dos controles + toque para mostrar/esconder
 * - Botão flutuante "Pular Abertura (+01:20)" nos primeiros 3 minutos
 */
@OptIn(UnstableApi::class)
class PlayerActivity : FragmentActivity() {

    private var containerId = 0
    private lateinit var fragContainer: FrameLayout
    private lateinit var skipIntroBtn: Button

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMoved = false

    private var introExpired = false
    private val skipHandler = Handler(Looper.getMainLooper())
    private val skipAutoHideRunnable = Runnable {
        if (!isFinishing && ::skipIntroBtn.isInitialized) {
            skipIntroBtn.clearFocus()
            skipIntroBtn.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(androidx.leanback.R.style.Theme_Leanback)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        PlayerSession.active = true

        val uri = intent.data
        val hasVideoId = !intent.getStringExtra("video_id").isNullOrBlank()
        if (uri == null && !hasVideoId) {
            finish()
            return
        }

        containerId = savedInstanceState?.getInt("cid") ?: View.generateViewId()
        introExpired = savedInstanceState?.getBoolean("intro_expired") ?: false

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        fragContainer = FrameLayout(this).apply { id = containerId }
        skipIntroBtn = buildSkipIntroButton()

        root.addView(fragContainer, FrameLayout.LayoutParams(-1, -1))
        root.addView(skipIntroBtn, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(28)
            bottomMargin = dp(128)
        })
        setContentView(root)

        if (savedInstanceState == null) {
            val args = Bundle().apply {
                putString("url", uri?.toString() ?: "")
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
                .replace(containerId, frag)
                .commit()
        }

        window.decorView.post { enterImmersive() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("cid", containerId)
        outState.putBoolean("intro_expired", introExpired)
    }

    private fun buildSkipIntroButton(): Button = Button(this).apply {
        text = "Pular Abertura"
        textSize = 14f
        isAllCaps = false
        setTextColor(Color.WHITE)
        isFocusable = true
        isFocusableInTouchMode = false
        nextFocusDownId = containerId
        visibility = View.GONE
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = skipBtnBg(focused = false)
        setOnFocusChangeListener { v, hasFocus ->
            v.background = skipBtnBg(hasFocus)
            if (hasFocus) scheduleSkipHide()
        }
        setOnClickListener {
            val frag = currentFragment()
            if (frag != null) {
                frag.skipIntro(INTRO_SKIP_MS)
                Toast.makeText(this@PlayerActivity, "Abertura pulada (+01:20)", Toast.LENGTH_SHORT).show()
            }
            expireSkipIntro()
        }
    }

    private fun skipBtnBg(focused: Boolean) = GradientDrawable().apply {
        setColor(if (focused) 0xF01E293B.toInt() else 0xD90F172A.toInt())
        cornerRadius = dp(24).toFloat()
        setStroke(dp(if (focused) 2 else 1), if (focused) 0xFF3DDC84.toInt() else 0x88FFFFFF.toInt())
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun currentFragment(): TvVideoFragment? =
        supportFragmentManager.findFragmentById(containerId) as? TvVideoFragment

    internal fun onPlaybackProgress(positionMs: Long, durationMs: Long, isLive: Boolean, firstStart: Boolean) {
        if (introExpired) return
        if (isLive || (durationMs > 0L && durationMs <= 90_000L)) {
            skipIntroBtn.visibility = View.GONE
            return
        }
        if (positionMs >= INTRO_WINDOW_MS) {
            expireSkipIntro()
            return
        }
        if (firstStart) {
            showSkipIntroTemporarily()
        }
    }

    private fun showSkipIntroTemporarily() {
        val frag = currentFragment() ?: return
        if (introExpired || !frag.isIntroWindowEligible()) return
        skipIntroBtn.visibility = View.VISIBLE
        scheduleSkipHide()
    }

    private fun scheduleSkipHide() {
        skipHandler.removeCallbacks(skipAutoHideRunnable)
        skipHandler.postDelayed(skipAutoHideRunnable, INTRO_INACTIVITY_HIDE_MS)
    }

    private fun expireSkipIntro() {
        introExpired = true
        skipHandler.removeCallbacks(skipAutoHideRunnable)
        if (::skipIntroBtn.isInitialized) {
            skipIntroBtn.clearFocus()
            skipIntroBtn.visibility = View.GONE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    private fun enterImmersive() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                val ic = window.insetsController
                if (ic != null) {
                    window.setDecorFitsSystemWindows(false)
                    ic.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    ic.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    return
                }
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::skipIntroBtn.isInitialized && skipIntroBtn.visibility == View.VISIBLE) {
            val loc = IntArray(2)
            skipIntroBtn.getLocationOnScreen(loc)
            val inSkipBtn = ev.rawX >= loc[0] && ev.rawX <= loc[0] + skipIntroBtn.width &&
                ev.rawY >= loc[1] && ev.rawY <= loc[1] + skipIntroBtn.height
            if (inSkipBtn) {
                scheduleSkipHide()
                return super.dispatchTouchEvent(ev)
            }
        }

        val frag = currentFragment()
        if (frag != null) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = ev.x
                    touchDownY = ev.y
                    touchMoved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(ev.x - touchDownX, ev.y - touchDownY) > 24f) {
                        touchMoved = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!touchMoved) {
                        showSkipIntroTemporarily()
                        val h = window.decorView.height
                        if (!frag.isControlsOverlayVisible) {
                            frag.showControlsWithAutoHide()
                            return true
                        } else if (h > 0 && ev.y < h * 0.62f) {
                            frag.hideControlsNow()
                            return true
                        }
                    }
                    frag.rescheduleAutoHide()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val frag = currentFragment()
        if (frag != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                showSkipIntroTemporarily()

                if (::skipIntroBtn.isInitialized && skipIntroBtn.hasFocus()) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            skipIntroBtn.performClick()
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            skipIntroBtn.clearFocus()
                            frag.showControlsWithAutoHide()
                            return true
                        }
                        KeyEvent.KEYCODE_BACK -> {
                            skipIntroBtn.clearFocus()
                            skipAutoHideRunnable.run()
                            return true
                        }
                    }
                }

                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    !frag.isControlsOverlayVisible &&
                    ::skipIntroBtn.isInitialized &&
                    skipIntroBtn.visibility == View.VISIBLE &&
                    !skipIntroBtn.hasFocus()
                ) {
                    skipIntroBtn.requestFocus()
                    scheduleSkipHide()
                    return true
                }

                if (event.keyCode == KeyEvent.KEYCODE_BACK && frag.isControlsOverlayVisible) {
                    frag.hideControlsNow()
                    return true
                }
            }

            if (frag.handleMediaKey(event)) return true
            val handled = super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN && frag.isControlsOverlayVisible) {
                frag.rescheduleAutoHide()
            }
            return handled
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        skipHandler.removeCallbacksAndMessages(null)
        PlayerSession.active = false
        PlayerSession.cooldownUntil = System.currentTimeMillis() + 5000L
    }

    companion object {
        private const val INTRO_SKIP_MS = 80_000L       // 01:20
        private const val INTRO_WINDOW_MS = 180_000L    // 03:00
        private const val INTRO_INACTIVITY_HIDE_MS = 7_000L

        // Buscas do usuário (±15 s, pular abertura) com tolerância de ±0,75 s:
        // o ExoPlayer cai no keyframe dentro da tolerância (instantâneo em TVs
        // fracas, principalmente HLS); fora da tolerância busca exato como antes.
        private val snappySeek = SeekParameters(750_000L, 750_000L)
    }

    class TvVideoFragment : VideoSupportFragment() {
        private data class Quality(val label: String, val url: String, val height: Int)

        private var player: ExoPlayer? = null
        private var adapter: LeanbackPlayerAdapter? = null
        private var glue: TvTransportGlue? = null
        private var audioManager: AudioManager? = null
        private var focusRequest: AudioFocusRequest? = null
        private var streamUrl: String = ""
        private var started = false
        private var videoId = ""
        private var pageUrl = ""
        private var startMs = 0L
        private var qualities: List<Quality> = emptyList()
        private var currentHeight = 0
        private var audioFallback = ""
        private lateinit var httpFactory: DefaultHttpDataSource.Factory

        private var vidWidth = 0
        private var vidHeight = 0
        private var vidRatio = 1f
        private var cropToFill = false

        private val uiHandler = Handler(Looper.getMainLooper())
        private val autoHideRunnable = Runnable {
            if (isAdded && player?.isPlaying == true) {
                hideControlsOverlay(true)
            }
        }
        private val progressTickRunnable = object : Runnable {
            override fun run() {
                val p = player ?: return
                if (!isAdded) return
                (activity as? PlayerActivity)?.onPlaybackProgress(
                    positionMs = p.currentPosition,
                    durationMs = p.duration,
                    isLive = p.isCurrentMediaItemLive,
                    firstStart = false
                )
                if (p.isPlaying && p.currentPosition < INTRO_WINDOW_MS) {
                    uiHandler.postDelayed(this, 1000L)
                }
            }
        }

        private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
            val p = player ?: return@OnAudioFocusChangeListener
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> p.pause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> p.volume = 0.3f
                AudioManager.AUDIOFOCUS_GAIN -> p.volume = 1.0f
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            isControlsOverlayAutoHideEnabled = true
            view.setBackgroundColor(Color.BLACK)
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateVideoSurfaceSize()
            }
            view.post { updateVideoSurfaceSize() }
        }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val ctx = requireContext()
            val args = arguments ?: run { requireActivity().finish(); return }
            streamUrl = args.getString("url").orEmpty()
            videoId = args.getString("video_id").orEmpty()
            pageUrl = args.getString("page_url").orEmpty()
            startMs = args.getLong("start_ms")
            if (streamUrl.isBlank() && videoId.isBlank()) { requireActivity().finish(); return }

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

            httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)
            if (!ua.isNullOrBlank()) httpFactory.setUserAgent(ua)
            if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)

            var mediaSource: MediaSource? = null
            if (streamUrl.isNotBlank()) {
                mediaSource = runCatching { buildSource(streamUrl, audioUrl, mimeHint) }.getOrElse {
                    failAndReturn()
                    return
                }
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
                    if (isPlaying) {
                        val firstStart = !started
                        started = true
                        PlayerSession.confirmedPlaying = true
                        scheduleAutoHide(if (firstStart) 2500L else 3500L)
                        (activity as? PlayerActivity)?.onPlaybackProgress(
                            exo.currentPosition, exo.duration, exo.isCurrentMediaItemLive, firstStart
                        )
                        uiHandler.removeCallbacks(progressTickRunnable)
                        uiHandler.postDelayed(progressTickRunnable, 1000L)
                    } else {
                        cancelAutoHide()
                        uiHandler.removeCallbacks(progressTickRunnable)
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        vidWidth = videoSize.width
                        vidHeight = videoSize.height
                        vidRatio = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
                        updateVideoSurfaceSize()
                    }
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

            glue = TvTransportGlue(
                ctx,
                leanbackAdapter,
                exo,
                onToggleAspect = {
                    cropToFill = !cropToFill
                    updateVideoSurfaceSize()
                    Toast.makeText(
                        ctx,
                        if (cropToFill) "Tela: Preencher" else "Tela: Ajustar",
                        Toast.LENGTH_SHORT
                    ).show()
                    scheduleAutoHide(2500L)
                    cropToFill
                },
                onQuality = { showQualityDialog() }
            ).apply {
                host = VideoSupportFragmentGlueHost(this@TvVideoFragment)
                isControlsOverlayAutoHideEnabled = true
                isSeekEnabled = true
                title = titleText
                subtitle = "Player Nativo Android TV"
            }

            if (mediaSource != null) {
                exo.setMediaSource(mediaSource)
                exo.prepare()
                exo.playWhenReady = true
                if (startMs > 0) exo.seekTo(startMs)
                startMs = 0
            }
            if (videoId.isNotBlank()) fetchQualities()
        }

        private fun buildSource(url: String, audio: String?, mimeHint: String): MediaSource {
            val uri = Uri.parse(url)
            val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
            val isHls = mimeHint == "hls" || cleanPath.endsWith(".m3u8") || url.contains(".m3u8", true)
            val isDash = mimeHint == "dash" || cleanPath.endsWith(".mpd") || url.contains(".mpd", true)
            return when {
                !audio.isNullOrBlank() && !isHls && !isDash -> {
                    val vSrc = ProgressiveMediaSource.Factory(httpFactory)
                        .createMediaSource(MediaItem.fromUri(uri))
                    val aSrc = ProgressiveMediaSource.Factory(httpFactory)
                        .createMediaSource(MediaItem.fromUri(Uri.parse(audio)))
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
                    DefaultMediaSourceFactory(requireContext())
                        .setDataSourceFactory(httpFactory)
                        .createMediaSource(MediaItem.fromUri(uri))
                }
            }
        }

        /**
         * YouTube: pede o player response pelo cliente ANDROID_VR, que ainda
         * devolve URLs de stream direto (sem decifrar) para todas as
         * qualidades. So formatos avc1/H.264 (compativeis com TVs antigas) e
         * audio AAC. Sem isso, a selecao de qualidade dependeria de capturar
         * streams anuncios do player web (fonte dos bugs antigos).
         */
        private fun fetchVrStreams(vid: String): Pair<List<Quality>, String?>? {
            try {
                val body = JSONObject()
                    .put("videoId", vid)
                    .put("contentCheckOk", true)
                    .put("racyCheckOk", true)
                    .put("context", JSONObject().put("client", JSONObject()
                        .put("clientName", "ANDROID_VR")
                        .put("clientVersion", "1.60.19")
                        .put("deviceMake", "Oculus")
                        .put("deviceModel", "Quest 3")
                        .put("osName", "Android")
                        .put("osVersion", "5.1.1")
                        .put("hl", "pt-BR")
                        .put("gl", "BR")))
                val conn = URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty(
                    "User-Agent",
                    "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 5.1.1; eureka-user Build/LMY48G) gpu:Adreno"
                )
                conn.setRequestProperty("Content-Type", "application/json")
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                if (code !in 200..299) { conn.disconnect(); return null }
                val j = JSONObject(conn.inputStream.bufferedReader().readText())
                conn.disconnect()
                if (j.optJSONObject("playabilityStatus")?.optString("status") != "OK") return null
                val sd = j.optJSONObject("streamingData") ?: return null
                val vids = ArrayList<Quality>()
                val auds = ArrayList<Pair<Long, String>>()
                val adp = sd.optJSONArray("adaptiveFormats")
                if (adp != null) {
                    for (i in 0 until adp.length()) {
                        val f = adp.getJSONObject(i)
                        val mt = f.optString("mimeType", "")
                        val u = f.optString("url", "")
                        if (u.isBlank()) continue
                        when {
                            mt.startsWith("video/mp4") && mt.contains("avc1") -> {
                                val h = f.optInt("height", 0)
                                if (h > 0) vids.add(Quality("${h}p", u, h))
                            }
                            mt.startsWith("audio/") -> auds.add(Pair(f.optLong("bitrate", 0L), u))
                        }
                    }
                }
                if (vids.isNotEmpty()) {
                    vids.sortByDescending { it.height }
                    val list = vids.distinctBy { it.height }
                    val audio = auds.filter { it.second.contains("mp4a") }.maxByOrNull { it.first }?.second
                        ?: auds.maxByOrNull { it.first }?.second
                    return Pair(list, audio)
                }
                // Sem adaptativos: usa os formatos progressivos (video+audio)
                val fmts = sd.optJSONArray("formats")
                if (fmts != null) {
                    for (i in 0 until fmts.length()) {
                        val f = fmts.getJSONObject(i)
                        val u = f.optString("url", "")
                        val h = f.optInt("height", 0)
                        if (u.isNotBlank() && h > 0) {
                            return Pair(listOf(Quality("${h}p", u, h)), null)
                        }
                    }
                }
                return null
            } catch (t: Throwable) {
                return null
            }
        }

        private fun fetchQualities() {
            Thread {
                val res = fetchVrStreams(videoId)
                uiHandler.post {
                    if (!isAdded) return@post
                    if (res == null) {
                        // Lancamento direto sem stream capturado: volta ao site
                        if (!started) failAndReturn()
                        return@post
                    }
                    qualities = res.first
                    audioFallback = res.second ?: ""
                    if (qualities.isNotEmpty() && !started) {
                        val first = qualities[0]
                        playQuality(first, startMs)
                        startMs = 0
                    }
                }
            }.start()
        }

        /** Troca/define a qualidade mantendo a posicao atual do video. */
        private fun playQuality(q: Quality, posMs: Long) {
            val exo = player ?: return
            currentHeight = q.height
            val src = buildSource(q.url, audioFallback, "mp4")
            exo.setMediaSource(src, posMs)
            exo.prepare()
            exo.playWhenReady = true
            glue?.subtitle = "${q.label} · Player Nativo"
        }

        fun showQualityDialog() {
            if (!isAdded) return
            if (qualities.isEmpty()) {
                Toast.makeText(
                    requireContext(),
                    "Lista de qualidades indisponível — reproduzindo a melhor disponível",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            val labels = qualities.map { q ->
                if (q.height == currentHeight) "${q.label} (atual)" else q.label
            }.toTypedArray()
            android.app.AlertDialog.Builder(requireContext())
                .setTitle("Qualidade do vídeo")
                .setItems(labels) { _, which ->
                    playQuality(qualities[which], player?.currentPosition ?: 0L)
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        fun isIntroWindowEligible(): Boolean {
            val p = player ?: return false
            if (p.isCurrentMediaItemLive) return false
            if (p.duration > 0L && p.duration <= 90_000L) return false
            return p.currentPosition < INTRO_WINDOW_MS
        }

        fun skipIntro(deltaMs: Long) {
            val p = player ?: return
            val target = p.currentPosition + deltaMs
            p.seekTo(if (p.duration > 0L) target.coerceAtMost((p.duration - 2_000L).coerceAtLeast(0L)) else target, snappySeek)
        }

        fun showControlsWithAutoHide() {
            showControlsOverlay(true)
            scheduleAutoHide(3500L)
        }

        fun hideControlsNow() {
            cancelAutoHide()
            hideControlsOverlay(true)
        }

        fun rescheduleAutoHide() {
            if (player?.isPlaying == true) {
                scheduleAutoHide(3500L)
            }
        }

        private fun scheduleAutoHide(delayMs: Long) {
            uiHandler.removeCallbacks(autoHideRunnable)
            uiHandler.postDelayed(autoHideRunnable, delayMs)
        }

        private fun cancelAutoHide() {
            uiHandler.removeCallbacks(autoHideRunnable)
        }

        override fun onVideoSizeChanged(width: Int, height: Int) {
            if (width > 0 && height > 0 && vidWidth == 0) {
                vidWidth = width
                vidHeight = height
            }
            updateVideoSurfaceSize()
        }

        private fun updateVideoSurfaceSize() {
            val root = view ?: return
            val sv = surfaceView ?: return
            val sw = root.width
            val sh = root.height
            if (sw <= 0 || sh <= 0) return

            val lp = (sv.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(sw, sh, Gravity.CENTER)

            if (vidWidth <= 0 || vidHeight <= 0) {
                if (lp.width != sw || lp.height != sh || lp.gravity != Gravity.CENTER) {
                    lp.width = sw
                    lp.height = sh
                    lp.gravity = Gravity.CENTER
                    sv.layoutParams = lp
                }
                return
            }

            val effectiveW = vidWidth * vidRatio
            val effectiveH = vidHeight.toFloat()
            val videoAspect = effectiveW / effectiveH
            val screenAspect = sw.toFloat() / sh.toFloat()

            val targetW: Int
            val targetH: Int
            if (cropToFill) {
                if (screenAspect > videoAspect) {
                    targetW = sw
                    targetH = (sw / videoAspect).toInt().coerceAtLeast(1)
                } else {
                    targetH = sh
                    targetW = (sh * videoAspect).toInt().coerceAtLeast(1)
                }
            } else {
                if (screenAspect > videoAspect) {
                    targetH = sh
                    targetW = (sh * videoAspect).toInt().coerceAtLeast(1)
                }
                else {
                    targetW = sw
                    targetH = (sw / videoAspect).toInt().coerceAtLeast(1)
                }
            }

            if (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER) {
                lp.width = targetW
                lp.height = targetH
                lp.gravity = Gravity.CENTER
                sv.layoutParams = lp
            }
        }

        private fun failAndReturn() {
            if (!isAdded) return
            PlayerSession.failedUrls.add(streamUrl)
            if (!started && pageUrl.isNotBlank()) {
                // Lancamento direto por navegacao (YouTube): devolve a URL para
                // o MainActivity carregar no player web como fallback.
                requireActivity().setResult(
                    android.app.Activity.RESULT_FIRST_USER,
                    android.content.Intent().putExtra("page_url", pageUrl)
                )
            }
            Toast.makeText(
                requireContext(),
                if (started) "Stream interrompido, voltando ao site" else "Não foi possível abrir no player nativo, usando o player do site",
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
                    if (p.isPlaying) {
                        g.pause()
                        cancelAutoHide()
                        showControlsOverlay(true)
                    } else {
                        g.play()
                        showControlsWithAutoHide()
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { g.play(); showControlsWithAutoHide(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { g.pause(); cancelAutoHide(); showControlsOverlay(true); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    p.seekTo((p.currentPosition - 15_000L).coerceAtLeast(0), snappySeek)
                    showControlsWithAutoHide()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    val target = p.currentPosition + 15_000L
                    p.seekTo(if (p.duration > 0) target.coerceAtMost(p.duration) else target, snappySeek)
                    showControlsWithAutoHide()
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
            cancelAutoHide()
            uiHandler.removeCallbacks(progressTickRunnable)
            glue?.pause()
        }

        override fun onDestroyView() {
            super.onDestroyView()
            cancelAutoHide()
            uiHandler.removeCallbacksAndMessages(null)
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
        private val exo: ExoPlayer,
        private val onToggleAspect: () -> Boolean,
        private val onQuality: () -> Unit
    ) : PlaybackTransportControlGlue<LeanbackPlayerAdapter>(context, adapter) {

        private val rewindAction = PlaybackControlsRow.RewindAction(context)
        private val fastForwardAction = PlaybackControlsRow.FastForwardAction(context)
        private val aspectAction = Action(9001L, "Tela: Ajustar")
        private val qualityAction = Action(9002L, "Qualidade")
        private var secAdapter: ArrayObjectAdapter? = null

        override fun onCreatePrimaryActions(primaryActionsAdapter: ArrayObjectAdapter) {
            super.onCreatePrimaryActions(primaryActionsAdapter)
            primaryActionsAdapter.add(rewindAction)
            primaryActionsAdapter.add(fastForwardAction)
        }

        override fun onCreateSecondaryActions(secondaryActionsAdapter: ArrayObjectAdapter) {
            super.onCreateSecondaryActions(secondaryActionsAdapter)
            secAdapter = secondaryActionsAdapter
            secondaryActionsAdapter.add(qualityAction)
            secondaryActionsAdapter.add(aspectAction)
        }

        override fun onActionClicked(action: Action) {
            when (action) {
                rewindAction -> exo.seekTo((exo.currentPosition - 15_000L).coerceAtLeast(0), snappySeek)
                fastForwardAction -> {
                    val target = exo.currentPosition + 15_000L
                    exo.seekTo(if (exo.duration > 0) target.coerceAtMost(exo.duration) else target, snappySeek)
                }
                qualityAction -> onQuality()
                aspectAction -> {
                    val filled = onToggleAspect()
                    aspectAction.label1 = if (filled) "Tela: Preencher" else "Tela: Ajustar"
                    secAdapter?.let { sa ->
                        val idx = sa.indexOf(aspectAction)
                        if (idx >= 0) sa.replace(idx, aspectAction)
                    }
                }
                else -> super.onActionClicked(action)
            }
        }
    }
}
