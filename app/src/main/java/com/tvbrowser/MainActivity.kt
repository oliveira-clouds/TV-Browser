package com.tvbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private val VIDEO_EXT = Regex("\\.(mp4|m3u8|webm|mkv|mpd|avi|mov|ts|m4v)([?#].*)?$", RegexOption.IGNORE_CASE)
private val STREAM_EXT = Regex("\\.(m3u8|mpd|mp4|mkv|webm)([?#].*)?$", RegexOption.IGNORE_CASE)
private val SEGMENT_OR_STATIC = Regex("\\.(ts|m4s|aac|vtt|srt|js|mjs|css|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|json|xml|html?)([?#].*)?$", RegexOption.IGNORE_CASE)
private val CANDIDATE_HINT = Regex("(m3u8|mpd|hls|dash|manifest|master|playlist|stream|live|vod|chunklist)", RegexOption.IGNORE_CASE)
private val KNOWN_AD_HOST_OR_PATH = Regex("(doubleclick\\.net|googlesyndication\\.com|googleadservices\\.com|adservice\\.google|popads\\.net|popcash\\.net|propellerads|exoclick|juicyads|trafficjunky|adsterra|monetag|taboola\\.com|outbrain\\.com|/pagead/|/vast|/vmap)", RegexOption.IGNORE_CASE)
private const val HOME_URL = "file:///android_asset/home.html"

internal object PlayerSession {
    val failedUrls = ConcurrentHashMap.newKeySet<String>()
    @Volatile var active = false
    @Volatile var cooldownUntil = 0L

    fun hasFailed(url: String?): Boolean = !url.isNullOrEmpty() && failedUrls.contains(url)
}

private data class CapturedStream(
    val url: String,
    val mime: String,
    val referer: String,
    val origin: String,
    val capturedAt: Long,
    val audioUrl: String? = null
)

private object Favorites {
    private const val PREF = "tvb_prefs"
    private const val KEY = "favorites"
    private val DEFAULTS = listOf(
        "YouTube" to "https://www.youtube.com",
        "Globo" to "https://globo.com",
        "Globoplay" to "https://globoplay.globo.com",
        "Globo Esporte" to "https://ge.globo.com",
        "G1" to "https://g1.globo.com",
        "UOL" to "https://www.uol.com.br",
        "Terra" to "https://www.terra.com.br",
        "Mercado Livre" to "https://www.mercadolivre.com.br"
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun list(ctx: Context): JSONArray {
        val p = prefs(ctx)
        val raw = p.getString(KEY, null)
        if (raw == null) {
            val arr = JSONArray()
            DEFAULTS.forEach { (t, u) -> arr.put(JSONObject().put("title", t).put("url", u)) }
            p.edit().putString(KEY, arr.toString()).apply()
            return arr
        }
        return try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
    }

    fun has(ctx: Context, url: String): Boolean {
        val norm = norm(url)
        val arr = list(ctx)
        for (i in 0 until arr.length()) {
            if (norm(arr.getJSONObject(i).optString("url")) == norm) return true
        }
        return false
    }

    fun toggle(ctx: Context, title: String, url: String): Boolean {
        val norm = norm(url)
        val arr = list(ctx)
        val out = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            if (norm(item.optString("url")) == norm) removed = true else out.put(item)
        }
        if (!removed) {
            val cleanTitle = title.trim().ifEmpty { url.substringAfter("://").substringBefore('/') }
            out.put(JSONObject().put("title", cleanTitle).put("url", url))
        }
        prefs(ctx).edit().putString(KEY, out.toString()).apply()
        return !removed
    }

    fun remove(ctx: Context, url: String) {
        val norm = norm(url)
        val arr = list(ctx)
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            if (norm(item.optString("url")) != norm) out.put(item)
        }
        prefs(ctx).edit().putString(KEY, out.toString()).apply()
    }

    private fun norm(u: String) = u.trim().trimEnd('/')
}

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var wv: WebView
    private lateinit var cursor: CursorView
    private lateinit var bar: TextView
    private lateinit var toolbar: LinearLayout
    private lateinit var input: EditText
    private lateinit var favBtn: Button

    private var video: View? = null
    private var exitVideo: WebChromeClient.CustomViewCallback? = null
    private var pseudoVideo = false
    private var lastBack = 0L

    @Volatile private var currentUrl = ""
    @Volatile private var lastStream: CapturedStream? = null
    @Volatile private var ytVideoUrl: String? = null
    @Volatile private var ytAudioUrl: String? = null
    @Volatile private var ytStreamAt = 0L
    @Volatile private var lastUserActionAt = 0L
    private var currentTitle = ""
    private var userAgent = ""

    private val probedUrls = ConcurrentHashMap.newKeySet<String>()
    private val probeExecutor = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())

    inner class WebBridge {
        @JavascriptInterface
        fun getFavorites(): String = Favorites.list(this@MainActivity).toString()

        @JavascriptInterface
        fun removeFavorite(url: String) {
            Favorites.remove(this@MainActivity, url)
            runOnUiThread {
                updateBarAndStar()
                if (currentUrl.startsWith("file:")) wv.evaluateJavascript("renderFavs&&renderFavs()", null)
            }
        }

        @JavascriptInterface
        fun openToolbar() {
            runOnUiThread { showToolbar(openKeyboard = true) }
        }

        @JavascriptInterface
        fun onVideoPlaying(videoSrc: String) {
            runOnUiThread {
                if (!canAutoLaunchPlayer()) return@runOnUiThread
                val direct = videoSrc.takeIf {
                    it.startsWith("http", true) &&
                        !it.contains("googlevideo.com", true) &&
                        !PlayerSession.hasFailed(it) &&
                        STREAM_EXT.containsMatchIn(it)
                }
                if (direct != null) {
                    val mime = inferMime(direct)
                    launchNativePlayer(CapturedStream(direct, mime, currentUrl, originOf(currentUrl), System.currentTimeMillis()))
                    return@runOnUiThread
                }

                if (tryLaunchCapturedStream()) return@runOnUiThread

                if (isYoutubePage(currentUrl)) {
                    extractYoutubeStreamAndPlay()
                } else {
                    wv.evaluateJavascript("window.__tvbTryFs&&window.__tvbTryFs()", null)
                }
            }
        }

        @JavascriptInterface
        fun onPseudoFullscreen() {
            runOnUiThread {
                if (video == null && !tryLaunchCapturedStream()) {
                    pseudoVideo = true
                    enterWebFullscreenCursor(wv)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        wv = WebView(this)
        cursor = CursorView(this)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            if (Build.VERSION.SDK_INT >= 27) safeBrowsingEnabled = false
        }
        userAgent = wv.settings.userAgentString ?: ""
        wv.setBackgroundColor(Color.BLACK)
        wv.addJavascriptInterface(WebBridge(), "TVB")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                if (r.isForMainFrame) {
                    currentUrl = u
                    resetPageStreams()
                    return null
                }
                val referer = r.requestHeaders?.get("Referer") ?: currentUrl.ifEmpty { u }
                if (Adblock.check(u, referer, Adblock.typeOf(u)) || KNOWN_AD_HOST_OR_PATH.containsMatchIn(u)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (r.method.equals("GET", ignoreCase = true)) {
                    inspectNetworkRequest(u, r.requestHeaders ?: emptyMap(), referer)
                }
                return null
            }

            override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean =
                handleNavigation(url)

            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                handleNavigation(r.url.toString())

            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                currentUrl = url
                currentTitle = ""
                resetPageStreams()
                if (pseudoVideo) exitPseudoVideo()
                updateBarAndStar()
                applyCosmetics(url)
            }

            override fun onPageFinished(v: WebView, url: String) {
                currentTitle = v.title ?: ""
                updateBarAndStar()
                applyCosmetics(url)
                probeGeneric(url)
                installVideoWatcher()
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (!isUserGesture || PlayerSession.active) return false
                val hit = view.hitTestResult
                val href = hit.extra
                if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE &&
                    !href.isNullOrBlank() &&
                    href.startsWith("http", true) &&
                    !isAdNavigation(href)
                ) {
                    view.loadUrl(href)
                }
                return false
            }

            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (video != null) { cb.onCustomViewHidden(); return }

                if (canAutoLaunchPlayer() && hasPlayableStream()) {
                    runCatching { cb.onCustomViewHidden() }
                    if (tryLaunchCapturedStream()) return
                }

                pseudoVideo = false
                video = view; exitVideo = cb
                wv.visibility = View.GONE
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
                enterWebFullscreenCursor(view)
            }

            override fun onHideCustomView() {
                video?.let { root.removeView(it) }
                video = null; exitVideo = null
                leaveWebFullscreenCursor()
                wv.visibility = View.VISIBLE
            }
        }

        cursor.web = wv
        cursor.onTopEdge = {
            if (video == null && !pseudoVideo) showToolbar(openKeyboard = false)
        }

        bar = TextView(this).apply {
            setTextColor(Color.WHITE)
            background = pillBg(0xAA10182A.toInt(), 0x55FFFFFF)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = false
            setOnClickListener { showToolbar(openKeyboard = true) }
        }

        toolbar = buildToolbar()
        toolbar.visibility = View.GONE

        root.addView(wv, FrameLayout.LayoutParams(-1, -1))
        root.addView(cursor, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.LEFT; setMargins(dp(10), dp(10), dp(10), 0)
        })
        root.addView(toolbar, FrameLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(10), dp(10), dp(10), 0)
        })
        setContentView(root)

        wv.loadUrl(HOME_URL)
        Adblock.start(this)
    }

    private fun resetPageStreams() {
        lastStream = null
        ytVideoUrl = null
        ytAudioUrl = null
        ytStreamAt = 0L
        probedUrls.clear()
    }

    private fun handleNavigation(url: String): Boolean {
        if (isAdNavigation(url)) return true
        return openVideo(url)
    }

    private fun isAdNavigation(url: String): Boolean {
        if (!url.startsWith("http", true)) return false
        if (PlayerSession.active && originOf(url) != originOf(currentUrl)) return true
        return KNOWN_AD_HOST_OR_PATH.containsMatchIn(url) ||
            Adblock.check(url, currentUrl, "document") ||
            Adblock.check(url, currentUrl, "subdocument")
    }

    private fun inspectNetworkRequest(url: String, headers: Map<String, String>, referer: String) {
        if (PlayerSession.hasFailed(url)) return
        val origin = headers["Origin"] ?: originOf(referer)

        // 1. YouTube fluxos separados (ignorando SABR/UMP)
        if (url.contains("googlevideo.com/videoplayback", true)) {
            if (url.contains("ump=1", true) || url.contains("sabr=1", true)) return
            val clean = stripRangeParams(url)
            val mime = Uri.parse(url).getQueryParameter("mime")?.lowercase() ?: ""
            if (mime.startsWith("video/")) {
                ytVideoUrl = clean
                ytStreamAt = System.currentTimeMillis()
            } else if (mime.startsWith("audio/")) {
                ytAudioUrl = clean
                ytStreamAt = System.currentTimeMillis()
            }
            if (ytVideoUrl != null && ytAudioUrl != null && recentUserAction()) {
                handler.post { if (canAutoLaunchPlayer()) tryLaunchCapturedStream() }
            }
            return
        }

        // 2. Streams diretos (.m3u8, .mpd, .mp4)
        if (!SEGMENT_OR_STATIC.containsMatchIn(url) && !isAdOrPreviewUrl(url)) {
            val mime = inferMime(url)
            if (mime.isNotEmpty()) {
                registerStream(CapturedStream(url, mime, referer, origin, System.currentTimeMillis()))
                return
            }
        }

        // 3. Sondagem leve para URLs de manifesto/stream sem extensão
        if (!SEGMENT_OR_STATIC.containsMatchIn(url) &&
            !isAdOrPreviewUrl(url) &&
            (CANDIDATE_HINT.containsMatchIn(url) ||
                (headers["Accept"]?.contains("mpegurl", true) == true) ||
                (headers["Accept"]?.contains("dash", true) == true)) &&
            probedUrls.size < 24 &&
            probedUrls.add(url)
        ) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            probeExecutor.execute { probeExtensionlessStream(url, referer, origin, cookie) }
        }
    }

    private fun probeExtensionlessStream(url: String, referer: String, origin: String, cookie: String?) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 2000
                readTimeout = 2000
                requestMethod = "GET"
                setRequestProperty("Range", "bytes=0-511")
                if (userAgent.isNotBlank()) setRequestProperty("User-Agent", userAgent)
                if (referer.isNotBlank()) setRequestProperty("Referer", referer)
                if (origin.isNotBlank()) setRequestProperty("Origin", origin)
                if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
            }
            val code = conn.responseCode
            if (code !in 200..299) return
            val ct = (conn.contentType ?: "").lowercase()
            val len = conn.contentLengthLong
            val buf = ByteArray(256)
            val n = conn.inputStream.use { it.read(buf) }
            val head = if (n > 0) String(buf, 0, n).trimStart() else ""

            val mime = when {
                ct.contains("mpegurl") || head.startsWith("#EXTM3U") -> "hls"
                ct.contains("dash+xml") || head.startsWith("<MPD") -> "dash"
                ct.startsWith("video/") && (len < 0 || len > 250_000L) -> "mp4"
                else -> ""
            }
            if (mime.isEmpty()) return
            val finalUrl = conn.url?.toString() ?: url
            if (PlayerSession.hasFailed(finalUrl)) return
            registerStream(CapturedStream(finalUrl, mime, referer, origin, System.currentTimeMillis()))
        } catch (_: Throwable) {
        } finally {
            conn?.disconnect()
        }
    }

    private fun registerStream(stream: CapturedStream) {
        val cur = lastStream
        if (cur == null ||
            stream.mime == "hls" || stream.mime == "dash" ||
            (cur.mime == "mp4" && System.currentTimeMillis() - cur.capturedAt > 3000L)
        ) {
            lastStream = stream
        }
        if (recentUserAction() && (stream.mime == "hls" || stream.mime == "dash")) {
            handler.post {
                if (canAutoLaunchPlayer() && !isYoutubePage(currentUrl)) {
                    tryLaunchCapturedStream()
                }
            }
        }
    }

    private fun recentUserAction() = System.currentTimeMillis() - lastUserActionAt < 12_000L

    private fun canAutoLaunchPlayer() =
        !PlayerSession.active && System.currentTimeMillis() >= PlayerSession.cooldownUntil

    private fun hasPlayableStream(): Boolean {
        val s = lastStream
        if (s != null && !PlayerSession.hasFailed(s.url) && System.currentTimeMillis() - s.capturedAt < 120_000L) {
            return true
        }
        val v = ytVideoUrl
        val a = ytAudioUrl
        return v != null && a != null && !PlayerSession.hasFailed(v) && !PlayerSession.hasFailed(a) && System.currentTimeMillis() - ytStreamAt < 120_000L
    }

    private fun tryLaunchCapturedStream(): Boolean {
        if (!canAutoLaunchPlayer()) return false
        val s = lastStream
        if (s != null && !PlayerSession.hasFailed(s.url) && System.currentTimeMillis() - s.capturedAt < 120_000L) {
            launchNativePlayer(s)
            return true
        }
        val v = ytVideoUrl
        val a = ytAudioUrl
        if (v != null && a != null && !PlayerSession.hasFailed(v) && !PlayerSession.hasFailed(a) && System.currentTimeMillis() - ytStreamAt < 120_000L) {
            launchNativePlayer(CapturedStream(v, "mp4", currentUrl, originOf(currentUrl), ytStreamAt, audioUrl = a))
            return true
        }
        return false
    }

    private fun extractYoutubeStreamAndPlay() {
        wv.evaluateJavascript(
            "(function(){try{var p=window.ytInitialPlayerResponse;if(!p||!p.streamingData)return '';" +
                "var sd=p.streamingData;" +
                "if(sd.hlsManifestUrl)return JSON.stringify({type:'hls',url:sd.hlsManifestUrl});" +
                "var fmts=(sd.formats||[]).filter(function(f){return f.url&&f.mimeType&&f.mimeType.indexOf('video/mp4')>=0});" +
                "fmts.sort(function(a,b){return (b.height||0)-(a.height||0)});" +
                "if(fmts.length)return JSON.stringify({type:'mp4',url:fmts[0].url});" +
                "return ''}catch(e){return ''}})()"
        ) { res ->
            val raw = res?.let {
                try { org.json.JSONTokener(it).nextValue() as? String } catch (_: Throwable) { null }
            }.orEmpty()
            if (raw.isNotBlank()) {
                try {
                    val obj = JSONObject(raw)
                    val u = obj.optString("url")
                    val t = obj.optString("type", "mp4")
                    if (u.startsWith("http") && !PlayerSession.hasFailed(u) && canAutoLaunchPlayer()) {
                        launchNativePlayer(CapturedStream(u, t, currentUrl, originOf(currentUrl), System.currentTimeMillis()))
                        return@evaluateJavascript
                    }
                } catch (_: Throwable) { }
            }
            if (!tryLaunchCapturedStream()) {
                wv.evaluateJavascript("window.__tvbTryFs&&window.__tvbTryFs()", null)
            }
        }
    }

    private fun inferMime(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            clean.endsWith(".m3u8") || url.contains(".m3u8", true) -> "hls"
            clean.endsWith(".mpd") || url.contains(".mpd", true) -> "dash"
            clean.endsWith(".mp4") || clean.endsWith(".mkv") || clean.endsWith(".webm") -> "mp4"
            else -> ""
        }
    }

    private fun isAdOrPreviewUrl(url: String): Boolean {
        val u = url.lowercase()
        return KNOWN_AD_HOST_OR_PATH.containsMatchIn(u) ||
            u.contains("/ads/") || u.contains("preview") ||
            u.contains("thumbnail") || u.contains("beacon")
    }

    private fun isYoutubePage(url: String) =
        url.contains("youtube.com", true) || url.contains("youtu.be", true)

    private fun stripRangeParams(url: String): String {
        val parsed = Uri.parse(url)
        val b = parsed.buildUpon().clearQuery()
        for (name in parsed.queryParameterNames) {
            if (name != "range" && name != "rn" && name != "rbuf") {
                parsed.getQueryParameters(name).forEach { v -> b.appendQueryParameter(name, v) }
            }
        }
        return b.build().toString()
    }

    private fun originOf(url: String): String {
        return try {
            val u = Uri.parse(url)
            if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else ""
        } catch (_: Throwable) { "" }
    }

    private fun launchNativePlayer(stream: CapturedStream) {
        if (PlayerSession.active) return
        PlayerSession.active = true
        PlayerSession.cooldownUntil = System.currentTimeMillis() + 5000L
        wv.evaluateJavascript("window.__tvbPauseAll&&window.__tvbPauseAll()", null)
        wv.onPause()

        val cookie = runCatching { CookieManager.getInstance().getCookie(stream.url) }.getOrNull()
        val intent = Intent(this, PlayerActivity::class.java)
            .setData(Uri.parse(stream.url))
            .putExtra("mime", stream.mime)
            .putExtra("referer", stream.referer)
            .putExtra("origin", stream.origin)
            .putExtra("ua", userAgent)
            .putExtra("title", currentTitle.ifBlank { short(currentUrl) })
        if (!stream.audioUrl.isNullOrBlank()) intent.putExtra("audio_url", stream.audioUrl)
        if (!cookie.isNullOrBlank()) intent.putExtra("cookie", cookie)
        startActivity(intent)
    }

    /** Mantém o cursor ativo por cima do player do site quando não for possível usar o player nativo. */
    private fun enterWebFullscreenCursor(target: View) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bar.visibility = View.GONE
        toolbar.visibility = View.GONE
        cursor.targetView = target
        cursor.visibility = View.VISIBLE
        cursor.bringToFront()
        Toast.makeText(this, "Use as setas e OK no player • BACK para sair", Toast.LENGTH_SHORT).show()
    }

    private fun leaveWebFullscreenCursor() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cursor.targetView = wv
        cursor.visibility = View.VISIBLE
        cursor.bringToFront()
        bar.visibility = View.VISIBLE
        bar.bringToFront()
    }

    private fun buildToolbar(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg(0xF2162038.toInt(), 0xFF3DDC84.toInt())
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        fun navBtn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isAllCaps = false
            isFocusable = true
            isFocusableInTouchMode = false
            background = pillBg(0xFF243252.toInt(), 0x44FFFFFF)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            minWidth = 0; minimumWidth = 0
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(
                    if (has) 0xFF2F4575.toInt() else 0xFF243252.toInt(),
                    if (has) 0xFF3DDC84.toInt() else 0x44FFFFFF
                )
            }
            setOnClickListener { onClick() }
        }

        val btnBack = navBtn("←") { hideToolbar(); if (wv.canGoBack()) wv.goBack() }
        val btnFwd = navBtn("→") { hideToolbar(); if (wv.canGoForward()) wv.goForward() }
        val btnReload = navBtn("↻") { hideToolbar(); wv.reload() }
        val btnHome = navBtn("⌂") { hideToolbar(); wv.loadUrl(HOME_URL) }

        input = EditText(this).apply {
            setSingleLine(true)
            hint = "OK para digitar URL ou buscar..."
            setHintTextColor(0xFF8892A6.toInt())
            setTextColor(Color.WHITE)
            textSize = 15f
            setSelectAllOnFocus(true)
            showSoftInputOnFocus = false
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = pillBg(0xFF0B1120.toInt(), 0x663DDC84)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(0xFF0B1120.toInt(), if (has) 0xFF3DDC84.toInt() else 0x44FFFFFF)
            }
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
            setOnEditorActionListener { _, action, ev ->
                if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE ||
                    (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                ) {
                    go(text.toString()); true
                } else false
            }
        }

        val btnGo = navBtn("Ir") { go(input.text.toString()) }

        favBtn = navBtn("☆") {
            val u = wv.url ?: currentUrl
            if (u.isEmpty() || u.startsWith("file:")) {
                Toast.makeText(this, "Abra um site antes de favoritar", Toast.LENGTH_SHORT).show()
                return@navBtn
            }
            val added = Favorites.toggle(this, wv.title ?: currentTitle, u)
            updateBarAndStar()
            Toast.makeText(
                this,
                if (added) "Adicionado aos favoritos" else "Removido dos favoritos",
                Toast.LENGTH_SHORT
            ).show()
        }

        val btnClose = navBtn("✕") { hideToolbar() }

        val gap = dp(6)
        box.addView(btnBack, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(btnFwd, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(btnReload, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(btnHome, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = gap })
        box.addView(btnGo, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(favBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(btnClose, LinearLayout.LayoutParams(-2, -2))
        return box
    }

    private fun pillBg(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun updateBarAndStar() {
        val u = currentUrl
        val isHome = u.isEmpty() || u.startsWith("file:")
        val isFav = !isHome && Favorites.has(this, u)
        bar.text = if (isHome) "TV Browser  •  ↑ no topo ou MENU" else "${if (isFav) "★ " else ""}${short(u)}"
        if (::favBtn.isInitialized) {
            favBtn.text = if (isFav) "★" else "☆"
            favBtn.setTextColor(if (isFav) 0xFFFFD54F.toInt() else Color.WHITE)
        }
    }

    private fun openVideo(url: String): Boolean {
        if (!VIDEO_EXT.containsMatchIn(url)) return false
        if (PlayerSession.hasFailed(url) || !canAutoLaunchPlayer()) return false
        launchNativePlayer(CapturedStream(url, inferMime(url), currentUrl, originOf(currentUrl), System.currentTimeMillis()))
        return true
    }

    private fun applyCosmetics(url: String) {
        val css = Adblock.cosmetic(url)
        wv.evaluateJavascript(
            "__tvb=function(d){if(d.js){try{new Function(d.js)()}catch(e){}}" +
                "if(d.hide&&d.hide.length){var s=document.createElement('style');" +
                "s.textContent=d.hide.map(function(x){return x+'{display:none!important}'}).join('');" +
                "(document.head||document.documentElement).appendChild(s)}};" +
                "__tvb.inject=function(a){if(a&&a.length){var s=document.createElement('style');" +
                "s.textContent=a.map(function(x){return x+'{display:none!important}'}).join('');" +
                "(document.head||document.documentElement).appendChild(s)}};" +
                "__tvb($css)", null)
    }

    private fun probeGeneric(url: String) {
        wv.evaluateJavascript(
            "(function(){var c=[],i=[],e=document.querySelectorAll('[class],[id]');" +
                "for(var k=0;k<e.length&&k<800;k++){var t=e[k];" +
                "if(t.className&&typeof t.className==='string'&&t.className.trim())c.push(t.className);" +
                "if(t.id&&t.id.trim())i.push(t.id)}" +
                "return c.join('\\u0001')+'\\u0002'+i.join('\\u0001')})()"
        ) { r ->
            try {
                val s = org.json.JSONTokener(r).nextValue() as? String ?: return@evaluateJavascript
                val parts = s.split('\u0002', limit = 2)
                if (parts.size == 2) {
                    val json = Adblock.generic(url, parts[0], parts[1])
                    wv.evaluateJavascript("__tvb.inject($json)", null)
                }
            } catch (t: Throwable) { }
        }
    }

    private fun installVideoWatcher() {
        wv.evaluateJavascript(
            "(function(){if(window.__tvbVidInit)return;window.__tvbVidInit=1;" +
                "var st=document.createElement('style');" +
                "st.textContent='video.__tvb_fs{position:fixed!important;inset:0!important;top:0!important;left:0!important;" +
                "width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;" +
                "z-index:2147483647!important;background:#000!important;object-fit:contain!important}';" +
                "(document.head||document.documentElement).appendChild(st);" +
                "window.__tvbFindVid=function(){var best=null,area=0;" +
                "function scan(doc){try{doc.querySelectorAll('video').forEach(function(v){" +
                "var a=(v.videoWidth||0)*(v.videoHeight||0);if(!v.paused&&a>0)a+=1e9;" +
                "if(a>=area){area=a;best=v}});" +
                "doc.querySelectorAll('iframe').forEach(function(f){if(f.contentDocument)scan(f.contentDocument)})}catch(e){}}" +
                "scan(document);return best};" +
                "window.__tvbPauseAll=function(){document.querySelectorAll('video').forEach(function(v){v.pause()})};" +
                "window.__tvbExitFs=function(){document.querySelectorAll('video.__tvb_fs').forEach(function(v){v.classList.remove('__tvb_fs');delete v.dataset.tvbFs})};" +
                "window.__tvbTryFs=function(){var v=window.__tvbFindVid();if(!v||v.dataset.tvbFs)return;" +
                "if(document.fullscreenElement||document.webkitFullscreenElement)return;v.dataset.tvbFs='1';" +
                "try{var p=v.requestFullscreen?v.requestFullscreen():(v.webkitRequestFullscreen?v.webkitRequestFullscreen():null);" +
                "if(p&&p.catch){p.catch(function(){v.classList.add('__tvb_fs');if(window.TVB)TVB.onPseudoFullscreen()})}" +
                "else if(!document.fullscreenElement&&!document.webkitFullscreenElement){v.classList.add('__tvb_fs');if(window.TVB)TVB.onPseudoFullscreen()}}" +
                "catch(e){v.classList.add('__tvb_fs');if(window.TVB)TVB.onPseudoFullscreen()}};" +
                "document.addEventListener('playing',function(e){var v=e.target;" +
                "if(!v||v.tagName!=='VIDEO')return;if(v.videoWidth<200||v.videoHeight<120)return;" +
                "if(v.muted&&!v.controls&&v.duration>0&&v.duration<15)return;" +
                "if(window.TVB)TVB.onVideoPlaying(v.currentSrc||v.src||'')},true);" +
                "})()", null
        )
    }

    private fun go(q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        val url = if (t.contains('.') && !t.contains(' '))
            (if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t")
        else "https://www.google.com/search?q=${Uri.encode(t)}"
        hideToolbar()
        wv.loadUrl(url)
    }

    private fun showToolbar(openKeyboard: Boolean) {
        cursor.stopAll()
        updateBarAndStar()
        toolbar.visibility = View.VISIBLE
        bar.visibility = View.GONE
        val u = wv.url
        input.setText(if (u == null || u.startsWith("file:")) "" else u)
        input.requestFocus()
        input.selectAll()
        if (openKeyboard) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            input.post { imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
        }
    }

    private fun hideToolbar() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        toolbar.visibility = View.GONE
        if (video == null && !pseudoVideo) bar.visibility = View.VISIBLE
        input.clearFocus()
    }

    private fun exitPseudoVideo() {
        pseudoVideo = false
        wv.evaluateJavascript("window.__tvbExitFs&&window.__tvbExitFs()", null)
        leaveWebFullscreenCursor()
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('/').ifEmpty { u }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            lastUserActionAt = System.currentTimeMillis()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP

        if (toolbar.visibility == View.VISIBLE) {
            if (down) {
                when (code) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH -> {
                        hideToolbar()
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // Navegação normal e tela cheia do player da página: cursor sempre ativo!
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (down && event.repeatCount == 0) cursor.startMove(CursorView.UP)
                else if (up) cursor.stopMove(CursorView.UP)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down && event.repeatCount == 0) cursor.startMove(CursorView.DOWN)
                else if (up) cursor.stopMove(CursorView.DOWN)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (down && event.repeatCount == 0) cursor.startMove(CursorView.LEFT)
                else if (up) cursor.stopMove(CursorView.LEFT)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down && event.repeatCount == 0) cursor.startMove(CursorView.RIGHT)
                else if (up) cursor.stopMove(CursorView.RIGHT)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (down && event.repeatCount == 0) {
                    lastUserActionAt = System.currentTimeMillis()
                    cursor.click()
                }
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down && video == null && !pseudoVideo) wv.scrollBy(0, -dp(360))
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && video == null && !pseudoVideo) wv.scrollBy(0, dp(360))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (down) {
                    lastUserActionAt = System.currentTimeMillis()
                    if (!tryLaunchCapturedStream()) {
                        wv.evaluateJavascript("(function(){var v=window.__tvbFindVid&&window.__tvbFindVid();if(v){v.paused?v.play():v.pause()}})()", null)
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_BOOKMARK -> {
                if (down && video == null && !pseudoVideo) showToolbar(openKeyboard = true)
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (down) {
                    if (video != null) { exitVideo?.onCustomViewHidden(); return true }
                    if (pseudoVideo) { exitPseudoVideo(); return true }
                    if (wv.canGoBack()) { wv.goBack(); return true }
                    val now = System.currentTimeMillis()
                    if (now - lastBack < 2000) finish()
                    else { lastBack = now; Toast.makeText(this, "Pressione BACK de novo para sair", Toast.LENGTH_SHORT).show() }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        wv.onResume()
        PlayerSession.active = false
        if (PlayerSession.hasFailed(lastStream?.url)) lastStream = null
        if (PlayerSession.hasFailed(ytVideoUrl) || PlayerSession.hasFailed(ytAudioUrl)) {
            ytVideoUrl = null
            ytAudioUrl = null
        }
        if (currentUrl.startsWith("http", true)) {
            applyCosmetics(currentUrl)
            probeGeneric(currentUrl)
        }
    }

    override fun onPause() {
        super.onPause()
        cursor.stopAll()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        probeExecutor.shutdownNow()
        cursor.stopAll()
        wv.destroy()
    }
}