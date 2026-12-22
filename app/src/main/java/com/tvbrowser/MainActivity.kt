package com.tvbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.res.ColorStateList
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private val VIDEO_EXT = Regex("\\.(mp4|m3u8|webm|mkv|mpd|avi|mov|ts|m4v)([?#].*)?$", RegexOption.IGNORE_CASE)
private val STREAM_EXT = Regex("\\.(m3u8|mpd|mp4|mkv|webm)([?#].*)?$", RegexOption.IGNORE_CASE)
private val SEGMENT_OR_STATIC = Regex("\\.(ts|m4s|aac|vtt|srt|js|mjs|css|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|json|xml|html?)([?#].*)?$", RegexOption.IGNORE_CASE)
private val CANDIDATE_HINT = Regex("(m3u8|mpd|hls|dash|manifest|master|playlist|stream|live|vod|chunklist)", RegexOption.IGNORE_CASE)
private val KNOWN_AD_HOST_OR_PATH = Regex("(doubleclick\\.net|googlesyndication\\.com|googleadservices\\.com|adservice\\.google|popads\\.net|popcash\\.net|propellerads|exoclick|juicyads|trafficjunky|adsterra|monetag|taboola\\.com|outbrain\\.com|/pagead/|/api/stats/ads|/get_midroll_info|/ptracking|/player_204|adformat=)", RegexOption.IGNORE_CASE)
private val YT_HOST_RE = Regex("(^|\\.)(youtube\\.com|youtube-nocookie\\.com|youtu\\.be)$", RegexOption.IGNORE_CASE)
private val DOCTYPE_RE = Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE)
private val EMPTY_BYTES = ByteArray(0)
private const val HOME_URL = "file:///android_asset/home.html"
private const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

internal object PlayerSession {
    val failedUrls = ConcurrentHashMap.newKeySet<String>()
    @Volatile var active = false
    @Volatile var cooldownUntil = 0L
    @Volatile var confirmedPlaying = false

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

private object BrowserPrefs {
    private const val PREF = "tvb_prefs"
    private const val KEY_ADBLOCK = "adblock_enabled"
    private const val KEY_NATIVE_PLAYER = "native_player_enabled"
    private const val KEY_DESKTOP = "desktop_mode"
    private const val KEY_ANON = "anonymous_mode"
    private const val KEY_CLEAR_EXIT = "clear_cache_on_exit"
    val ioExecutor = Executors.newSingleThreadExecutor()

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isAdblockEnabled(ctx: Context) = p(ctx).getBoolean(KEY_ADBLOCK, true)
    fun setAdblockEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_ADBLOCK, v).apply()

    fun isNativePlayerEnabled(ctx: Context) = p(ctx).getBoolean(KEY_NATIVE_PLAYER, true)
    fun setNativePlayerEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_NATIVE_PLAYER, v).apply()

    fun isDesktopMode(ctx: Context) = p(ctx).getBoolean(KEY_DESKTOP, false)
    fun setDesktopMode(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_DESKTOP, v).apply()

    fun isAnonymous(ctx: Context) = p(ctx).getBoolean(KEY_ANON, false)
    fun setAnonymous(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_ANON, v).apply()

    fun isClearOnExit(ctx: Context) = p(ctx).getBoolean(KEY_CLEAR_EXIT, true)
    fun setClearOnExit(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_CLEAR_EXIT, v).apply()
}

private object IconStore {
    private const val PREF = "tvb_prefs"
    private const val KEY = "host_icons"
    private const val MAX_HOSTS = 50
    private val map = linkedMapOf<String, String>()
    private var loaded = false

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: "" }.getOrDefault("")

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) map[k] = v
            }
        }
    }

    @Synchronized
    fun get(ctx: Context, url: String): String {
        ensureLoaded(ctx)
        val h = hostOf(url)
        return if (h.isNotEmpty()) map[h].orEmpty() else ""
    }

    @Synchronized
    fun put(ctx: Context, url: String, icon: String) {
        if (icon.isBlank()) return
        val h = hostOf(url)
        if (h.isEmpty()) return
        ensureLoaded(ctx)
        if (map[h] == icon) return
        map.remove(h)
        map[h] = icon
        while (map.size > MAX_HOSTS) {
            val firstKey = map.keys.firstOrNull() ?: break
            map.remove(firstKey)
        }
        val snapshot = JSONObject(map as Map<*, *>).toString()
        val appCtx = ctx.applicationContext
        BrowserPrefs.ioExecutor.execute {
            appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, snapshot).apply()
        }
    }
}

private data class HistItem(val title: String, val url: String, val ts: Long)

private object HistoryStore {
    private const val PREF = "tvb_prefs"
    private const val KEY = "history"
    private const val MAX_ITEMS = 60
    private val items = ArrayList<HistItem>()
    private var loaded = false

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.startsWith("http", true)) {
                    items.add(HistItem(o.optString("title"), u, o.optLong("ts")))
                    val legacyIcon = o.optString("icon")
                    if (legacyIcon.isNotBlank()) IconStore.put(ctx, u, legacyIcon)
                }
            }
        }
    }

    @Synchronized
    fun snapshot(ctx: Context): List<HistItem> {
        ensureLoaded(ctx)
        return items.toList()
    }

    @Synchronized
    fun list(ctx: Context): JSONArray {
        ensureLoaded(ctx)
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("title", it.title)
                    .put("url", it.url)
                    .put("ts", it.ts)
                    .put("icon", IconStore.get(ctx, it.url))
            )
        }
        return arr
    }

    @Synchronized
    fun add(ctx: Context, title: String, url: String) {
        if (!url.startsWith("http", true)) return
        ensureLoaded(ctx)
        val cleanUrl = url.trim()
        val cleanTitle = title.trim().ifEmpty { cleanUrl.substringAfter("://").substringBefore('/') }
        val now = System.currentTimeMillis()
        val first = items.firstOrNull()
        if (first != null && first.url == cleanUrl && first.title == cleanTitle && now - first.ts < 8000L) {
            return
        }
        items.removeAll { it.url == cleanUrl }
        items.add(0, HistItem(cleanTitle, cleanUrl, now))
        while (items.size > MAX_ITEMS) items.removeAt(items.lastIndex)
        persistAsync(ctx)
    }

    @Synchronized
    fun clear(ctx: Context) {
        ensureLoaded(ctx)
        items.clear()
        val appCtx = ctx.applicationContext
        BrowserPrefs.ioExecutor.execute {
            appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        }
    }

    private fun persistAsync(ctx: Context) {
        val arr = JSONArray()
        for (it in items) {
            arr.put(JSONObject().put("title", it.title).put("url", it.url).put("ts", it.ts))
        }
        val json = arr.toString()
        val appCtx = ctx.applicationContext
        BrowserPrefs.ioExecutor.execute {
            appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, json).apply()
        }
    }
}

private data class FavItem(val title: String, val url: String)

private object Favorites {
    private const val PREF = "tvb_prefs"
    private const val KEY = "favorites"
    private val DEFAULTS = listOf(
        "YouTube" to "https://www.youtube.com",
        "Google" to "https://www.google.com",
        "Animes Digital" to "https://animesdigital.org",
        "Animes Online" to "https://animesonlinecc.to",
        "PobreFlix" to "https://www.pobreflixtv.gold",
        "Canais Online" to "https://www.cxtv.com.br",
        "G1" to "https://g1.globo.com"
    )
    private val items = ArrayList<FavItem>()
    private var loaded = false

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = p.getString(KEY, null)
        if (raw == null) {
            DEFAULTS.forEach { (t, u) -> items.add(FavItem(t, u)) }
            persistAsync(ctx)
            return
        }
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.isNotBlank()) {
                    items.add(FavItem(o.optString("title"), u))
                    val legacyIcon = o.optString("icon")
                    if (legacyIcon.isNotBlank()) IconStore.put(ctx, u, legacyIcon)
                }
            }
        }
    }

    @Synchronized
    fun snapshot(ctx: Context): List<FavItem> {
        ensureLoaded(ctx)
        return items.toList()
    }

    @Synchronized
    fun list(ctx: Context): JSONArray {
        ensureLoaded(ctx)
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("title", it.title)
                    .put("url", it.url)
                    .put("icon", IconStore.get(ctx, it.url))
            )
        }
        return arr
    }

    @Synchronized
    fun has(ctx: Context, url: String): Boolean {
        ensureLoaded(ctx)
        val n = norm(url)
        return items.any { norm(it.url) == n }
    }

    @Synchronized
    fun toggle(ctx: Context, title: String, url: String, icon: String = ""): Boolean {
        ensureLoaded(ctx)
        val n = norm(url)
        val idx = items.indexOfFirst { norm(it.url) == n }
        return if (idx >= 0) {
            items.removeAt(idx)
            persistAsync(ctx)
            false
        } else {
            val cleanTitle = title.trim().ifEmpty { url.substringAfter("://").substringBefore('/') }
            items.add(FavItem(cleanTitle, url))
            if (icon.isNotBlank()) IconStore.put(ctx, url, icon)
            persistAsync(ctx)
            true
        }
    }

    @Synchronized
    fun remove(ctx: Context, url: String) {
        ensureLoaded(ctx)
        val n = norm(url)
        if (items.removeAll { norm(it.url) == n }) {
            persistAsync(ctx)
        }
    }

    private fun persistAsync(ctx: Context) {
        val arr = JSONArray()
        for (it in items) arr.put(JSONObject().put("title", it.title).put("url", it.url))
        val json = arr.toString()
        val appCtx = ctx.applicationContext
        BrowserPrefs.ioExecutor.execute {
            appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, json).apply()
        }
    }

    private fun norm(u: String) = u.trim().trimEnd('/')
}

private class TvWebView(ctx: Context) : WebView(ctx) {
    @Volatile var suppressSystemIme = false

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        return if (suppressSystemIme) null else super.onCreateInputConnection(outAttrs)
    }
}

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var browserColumn: LinearLayout
    private lateinit var wv: TvWebView
    private lateinit var cursor: CursorView
    private lateinit var topBar: LinearLayout
    private lateinit var btnBack: Button
    private lateinit var btnFwd: Button
    private lateinit var urlBox: LinearLayout
    private lateinit var lockIcon: TextView
    private lateinit var input: EditText
    private lateinit var favBtn: Button
    private lateinit var tvKeyboard: TvKeyboardView
    private lateinit var menuPanel: FrameLayout
    private lateinit var menuList: LinearLayout
    private lateinit var tabHistBtn: Button
    private lateinit var tabCleanBtn: Button
    private lateinit var tabSettingsBtn: Button
    private lateinit var tabAboutBtn: Button
    private lateinit var tabCloseBtn: Button
    private lateinit var loadProgress: ProgressBar

    private var video: View? = null
    private var exitVideo: WebChromeClient.CustomViewCallback? = null
    private var pseudoVideo = false
    private var lastBack = 0L
    private var activeMenuTab = 0
    private var barDpadActive = false
    private var isTvHardware = false
    private var lastInteractionWasDpad = false
    private var kbTargetWeb = false
    private var reportedDrawn = false

    @Volatile private var currentUrl = ""
    @Volatile private var currentIconData = ""
    @Volatile private var currentIconUrl = ""
    @Volatile private var lastStream: CapturedStream? = null
    @Volatile private var ytVideoUrl: String? = null
    @Volatile private var ytAudioUrl: String? = null
    @Volatile private var ytStreamAt = 0L
    @Volatile private var lastUserActionAt = 0L
    @Volatile private var adblockEnabled = true
    @Volatile private var nativePlayerEnabled = true
    @Volatile private var desktopMode = false
    @Volatile private var anonymousMode = false
    @Volatile private var activeAutocompleteQuery = ""

    private var currentTitle = ""
    private var defaultUserAgent = ""
    private var userAgent = ""

    // Bloqueio estilo Brave no WebView antigo (TV): sem DOCUMENT_START_SCRIPT
    // (WebView < 107), o script de anuncios e embutido no HTML principal
    // devolvido pelo shouldInterceptRequest — roda ANTES de qualquer script
    // da pagina em qualquer versao de WebView. docStartScriptSupported evita
    // duplicar a injecao onde a API moderna (celular) ja cobre.
    @Volatile private var docStartScriptSupported = true
    @Volatile private var ytDocStartCache = ""

    private val probedUrls = ConcurrentHashMap.newKeySet<String>()
    private val probeExecutor = Executors.newFixedThreadPool(2)
    private val suggestCache = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > 50
    }
    private var suggestRunnable: Runnable? = null
    private val blockedCount = AtomicInteger()
    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

    private val REQ_VOICE = 7001

    inner class WebBridge {
        @JavascriptInterface
        fun getFavorites(): String = Favorites.list(this@MainActivity).toString()

        @JavascriptInterface
        fun removeFavorite(url: String) {
            Favorites.remove(this@MainActivity, url)
            runOnUiThread {
                updateTopBar()
                if (currentUrl.startsWith("file:")) wv.evaluateJavascript("renderAll&&renderAll()", null)
            }
        }

        @JavascriptInterface
        fun getHistory(): String = HistoryStore.list(this@MainActivity).toString()

        @JavascriptInterface
        fun clearHistory() {
            HistoryStore.clear(this@MainActivity)
            runOnUiThread {
                wv.clearHistory()
                if (currentUrl.startsWith("file:")) wv.evaluateJavascript("renderAll&&renderAll()", null)
            }
        }

        @JavascriptInterface
        fun clearCache() {
            runOnUiThread {
                wv.clearCache(true)
                Toast.makeText(this@MainActivity, "Cache limpo", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun clearCookies() {
            runOnUiThread {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                Toast.makeText(this@MainActivity, "Cookies e dados limpos", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun clearAll() {
            HistoryStore.clear(this@MainActivity)
            runOnUiThread {
                wv.clearHistory()
                wv.clearCache(true)
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                if (currentUrl.startsWith("file:")) wv.evaluateJavascript("renderAll&&renderAll()", null)
                Toast.makeText(this@MainActivity, "Histórico, cache e cookies limpos", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun getSettings(): String = JSONObject()
            .put("adblock", adblockEnabled)
            .put("nativePlayer", nativePlayerEnabled)
            .put("desktopMode", desktopMode)
            .put("anon", anonymousMode)
            .put("clearExit", BrowserPrefs.isClearOnExit(this@MainActivity))
            .toString()

        @JavascriptInterface
        fun toggleSetting(key: String): String {
            when (key) {
                "adblock" -> {
                    adblockEnabled = !adblockEnabled
                    BrowserPrefs.setAdblockEnabled(this@MainActivity, adblockEnabled)
                }
                "nativePlayer" -> {
                    nativePlayerEnabled = !nativePlayerEnabled
                    BrowserPrefs.setNativePlayerEnabled(this@MainActivity, nativePlayerEnabled)
                }
                "desktopMode" -> {
                    desktopMode = !desktopMode
                    BrowserPrefs.setDesktopMode(this@MainActivity, desktopMode)
                    runOnUiThread { applyUserAgent() }
                }
                "anon" -> {
                    anonymousMode = !anonymousMode
                    BrowserPrefs.setAnonymous(this@MainActivity, anonymousMode)
                    runOnUiThread {
                        applyAnonymousSettings()
                        if (!anonymousMode) {
                            runCatching {
                                CookieManager.getInstance().removeAllCookies(null)
                                CookieManager.getInstance().flush()
                                WebStorage.getInstance().deleteAllData()
                                wv.clearCache(true)
                            }
                            Toast.makeText(this@MainActivity, "Dados da sessão anônima descartados", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                "clearExit" -> BrowserPrefs.setClearOnExit(this@MainActivity, !BrowserPrefs.isClearOnExit(this@MainActivity))
            }
            return getSettings()
        }

        @JavascriptInterface
        fun navigate(queryOrUrl: String) {
            runOnUiThread { go(queryOrUrl) }
        }

        @JavascriptInterface
        fun getAppVersion(): String = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")

        @JavascriptInterface
        fun checkAppUpdate() {
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Verificando atualizações…", Toast.LENGTH_SHORT).show()
                Updater.check(this@MainActivity) { msg, apkUrl ->
                    if (apkUrl != null) {
                        Updater.downloadAndInstall(this@MainActivity, apkUrl) { st ->
                            Toast.makeText(this@MainActivity, st, Toast.LENGTH_LONG).show()
                        }
                    } else {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        @JavascriptInterface
        fun openToolbar() {
            runOnUiThread {
                if (topBar.visibility == View.VISIBLE) focusUrlInput(openKeyboard = true)
            }
        }

        @JavascriptInterface
        fun openMenu() {
            runOnUiThread { showMenu(0) }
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

                // YouTube: reproduz inline no proprio player da pagina, sem tela
                // cheia forcada. requestFullscreen sem gesto do usuario rejeita
                // e cai no pseudo fullscreen CSS (video 100vw/100vh dentro do
                // container do player) — zoom esquisito e tela cheia sem
                // controles no celular. O usuario abre tela cheia pelo botao do
                // proprio player, que passa pelo onShowCustomView com controles.
                if (isYoutubePage(currentUrl)) return@runOnUiThread

                // Outros sites: tela cheia web quando o player nativo nao capturou.
                wv.evaluateJavascript("window.__tvbTryFs&&window.__tvbTryFs()", null)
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
        window.statusBarColor = 0xFF060D1C.toInt()
        window.navigationBarColor = 0xFF060D1C.toInt()

        isTvHardware = detectTvDevice()
        lastInteractionWasDpad = isTvHardware

        adblockEnabled = BrowserPrefs.isAdblockEnabled(this)
        nativePlayerEnabled = BrowserPrefs.isNativePlayerEnabled(this)
        desktopMode = BrowserPrefs.isDesktopMode(this)
        anonymousMode = BrowserPrefs.isAnonymous(this)

        root = FrameLayout(this).apply { setBackgroundColor(0xFF060D1C.toInt()) }
        browserColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wv = TvWebView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            suppressSystemIme = isTvHardware
            if (Build.VERSION.SDK_INT >= 26) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
        }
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
            cacheMode = WebSettings.LOAD_DEFAULT
            // Desempenho/renderização (item 4): o WebView da TV inflava o texto
            // com a escala de fonte do sistema — “zoom esquisito”. Trava em 100%.
            textZoom = 100
            setGeolocationEnabled(false)
            if (Build.VERSION.SDK_INT >= 27) safeBrowsingEnabled = false
        }
        defaultUserAgent = wv.settings.userAgentString ?: ""
        applyUserAgent()
        applyAnonymousSettings()

        wv.setBackgroundColor(0xFF060D1C.toInt())
        wv.addJavascriptInterface(WebBridge(), "TVB")

        // Estrategia Brave: injeta o script de anuncios do YouTube no document
        // start (antes dos scripts da pagina) quando o WebView suporta (107+).
        // Em WebViews antigos (TV) o mesmo script e embutido na resposta do
        // HTML principal pelo shouldInterceptRequest — veja ytRewriteMainframe.
        docStartScriptSupported = runCatching {
            androidx.webkit.WebViewFeature.isFeatureSupported(
                androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT
            )
        }.getOrDefault(false)
        // Desempenho de abertura: o trecho que estava aqui carregava a
        // biblioteca nativa do motor de bloqueio (loadLibrary — caro em TV
        // fraca) e lia o scriptlet na main thread, ANTES do 1º frame. Agora
        // tudo isso roda em background (prefetchAdEngine) e o registro
        // document-start volta para a UI thread quando pronto — qualquer
        // navegação real acontece muito depois disso.
        prefetchAdEngine()
        // CookieManager segue na UI thread (exigência do WebView), só que
        // depois do onCreate: o ytRewriteMainframe só o usa ao abrir o
        // YouTube, segundos depois — fora do caminho crítico de abertura.
        handler.post { runCatching { CookieManager.getInstance().setAcceptCookie(true) } }

        // Downloads: delega ao gerenciador do sistema (sem permissões extras) —
        // notificação de progresso e arquivo salvo na pasta Download.
        wv.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (!url.startsWith("http", true)) {
                Toast.makeText(this, "Tipo de download não suportado", Toast.LENGTH_SHORT).show()
                return@setDownloadListener
            }
            runCatching {
                val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val req = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setDescription("TV Browser")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                Toast.makeText(this, "Download iniciado: $name", Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(this, "Não foi possível iniciar o download", Toast.LENGTH_SHORT).show()
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                if (!u.startsWith("http", true)) return null
                if (r.isForMainFrame) {
                    currentUrl = u
                    resetPageStreams()
                    // WebView antigo (TV): intercepta o HTML principal e devolve
                    // o documento com o script de anuncios embutido no topo —
                    // o bloqueio passa a valer desde o primeiro script da pagina,
                    // igual ao celular. Falha (rede, charset, etc.) = carrega normal.
                    if (adblockEnabled && !docStartScriptSupported && r.method.equals("GET", true)) {
                        val rewritten = runCatching { ytRewriteMainframe(u, r) }.getOrNull()
                        if (rewritten != null) return rewritten
                    }
                    return null
                }
                val referer = r.requestHeaders?.get("Referer") ?: currentUrl.ifEmpty { u }
                if (adblockEnabled &&
                    (Adblock.check(u, referer, Adblock.typeOf(u)) || KNOWN_AD_HOST_OR_PATH.containsMatchIn(u))
                ) {
                    blockedCount.incrementAndGet()
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(EMPTY_BYTES))
                }
                if (nativePlayerEnabled && r.method.equals("GET", ignoreCase = true)) {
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
                currentIconData = ""
                currentIconUrl = ""
                loadProgress.progress = 5
                loadProgress.visibility = View.VISIBLE
                favicon?.let { cacheFaviconBitmap(it) }
                resetPageStreams()
                if (pseudoVideo) exitPseudoVideo()
                hideTvKeyboard()
                updateTopBar()
                if (adblockEnabled && url.startsWith("http", true)) applyCosmetics(url)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    currentTitle = view?.title ?: currentTitle
                    updateTopBar()
                    if (!anonymousMode && !isReload && url.startsWith("http", true) && !isAdNavigation(url)) {
                        HistoryStore.add(this@MainActivity, currentTitle, url)
                    }
                }
            }

            override fun onPageFinished(v: WebView, url: String) {
                currentTitle = v.title ?: ""
                updateTopBar()
                loadProgress.visibility = View.GONE
                // Sinaliza ao sistema o fim da inicialização real (métricas de
                // lançamento do Android) — só a 1ª chamada tem efeito.
                if (!reportedDrawn) {
                    reportedDrawn = true
                    runCatching { reportFullyDrawn() }
                }
                if (url.startsWith("http", true)) {
                    if (!anonymousMode && !isAdNavigation(url)) {
                        HistoryStore.add(this@MainActivity, currentTitle, url)
                        extractPageFaviconUrl(url)
                    }
                    if (adblockEnabled) {
                        applyCosmetics(url)
                        probeGeneric(url)
                    }
                    installVideoWatcher()
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            // Feedback de carregamento (item 5): barra fina mostra o progresso
            // real da página — o app parece mais rapido e menos travado.
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress >= 100) {
                    loadProgress.visibility = View.GONE
                } else {
                    loadProgress.progress = newProgress
                    loadProgress.visibility = View.VISIBLE
                }
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                if (icon == null) return
                cacheFaviconBitmap(icon)
                val u = currentUrl
                val fav = activeFavicon()
                if (u.startsWith("http", true) && fav.isNotBlank()) {
                    IconStore.put(this@MainActivity, u, fav)
                }
            }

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

                // Mantém o vídeo do site montado em tela cheia e tenta o player nativo
                // por cima: se o stream falhar (DRM, URL expirada), o usuário volta
                // ao player da página sem recarregar.
                pseudoVideo = false
                video = view; exitVideo = cb
                hideTvKeyboard()
                browserColumn.visibility = View.GONE
                root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))

                if (canAutoLaunchPlayer() && hasPlayableStream() && tryLaunchCapturedStream()) {
                    scheduleWebVideoHandoff()
                    return
                }
                enterWebFullscreenCursor(view)
            }

            override fun onHideCustomView() {
                video?.let { root.removeView(it) }
                video = null; exitVideo = null
                browserColumn.visibility = View.VISIBLE
                leaveWebFullscreenCursor()
            }
        }

        topBar = buildTopBar()
        topBar.visibility = View.GONE

        browserColumn.addView(topBar, LinearLayout.LayoutParams(-1, -2))
        loadProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(0xFF22D3EE.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0xFF13213D.toInt())
        }
        browserColumn.addView(loadProgress, LinearLayout.LayoutParams(-1, dp(3)))
        browserColumn.addView(wv, LinearLayout.LayoutParams(-1, 0, 1f))

        cursor.web = wv
        cursor.topBar = topBar
        cursor.onTopEdge = null
        cursor.onBeforeWebClick = {
            if (::tvKeyboard.isInitialized && tvKeyboard.visibility == View.VISIBLE) hideTvKeyboard()
            if (barDpadActive || input.hasFocus() || topBar.hasFocus()) {
                leaveTopBarFocus()
            }
        }
        cursor.onAfterWebClick = {
            if (shouldUseTvKeyboard()) {
                handler.postDelayed({ checkAndOpenTvKeyboardForWeb() }, 120L)
            }
        }

        root.addView(browserColumn, FrameLayout.LayoutParams(-1, -1))
        root.addView(cursor, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // Desempenho de abertura: teclado e menu (~60 views) saem do caminho
        // crítico — são construídos logo após o 1º frame (root.post) ou na
        // 1ª utilização (ensureUiPanels), o que acontecer primeiro.
        root.post { ensureUiPanels() }

        wv.requestFocus()
        wv.loadUrl(HOME_URL)
        handleWebSearchIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleWebSearchIntent(intent)
    }

    private fun detectTvDevice(): Boolean {
        val uiTv = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
            Configuration.UI_MODE_TYPE_TELEVISION
        val pm = packageManager
        return uiTv ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    /**
     * Desempenho de abertura: tira o motor de bloqueio da main thread. O
     * primeiro acesso ao objeto Adblock carrega a biblioteca nativa
     * (loadLibrary, caro em TVs fracas) — antes isso era pago antes do 1º
     * frame. Aqui: scriptlet + registro document-start em background (o
     * registro volta para a UI thread quando pronto) e o motor/listas
     * também sobem em 2º plano (Adblock.start).
     */
    private fun prefetchAdEngine() {
        Thread {
            val js = runCatching { Adblock.ytDocStartJs(this) }.getOrDefault("")
            ytDocStartCache = js
            if (docStartScriptSupported && js.isNotBlank()) {
                handler.post {
                    runCatching {
                        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                            wv,
                            js,
                            setOf(
                                "https://youtube.com", "https://*.youtube.com",
                                "https://youtu.be", "https://*.youtu.be"
                            )
                        )
                    }
                }
            }
            Adblock.start(this)
        }.start()
    }

    /** Constrói teclado e menu na 1ª utilização (ou após o 1º frame, via
     *  root.post no onCreate): tira a construção das ~60 views do caminho
     *  crítico de inicialização. Idempotente; sempre na UI thread. */
    private fun ensureUiPanels() {
        if (!::tvKeyboard.isInitialized) {
            tvKeyboard = buildTvKeyboard().apply { visibility = View.GONE }
            val kbWidth = dp(436).coerceAtMost((resources.displayMetrics.widthPixels * 0.64f).toInt())
            root.addView(tvKeyboard, FrameLayout.LayoutParams(kbWidth, -2).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                setMargins(dp(12), dp(12), dp(18), dp(18))
            })
        }
        if (!::menuPanel.isInitialized) {
            menuPanel = buildMenuPanel().apply { visibility = View.GONE }
            root.addView(menuPanel, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun shouldUseTvKeyboard(): Boolean = isTvHardware || lastInteractionWasDpad

    private fun updateImeSuppression() {
        wv.suppressSystemIme = shouldUseTvKeyboard()
    }

    private fun buildTvKeyboard(): TvKeyboardView = TvKeyboardView(this).apply {
        onChar = { text ->
            if (kbTargetWeb) {
                sendWebInsert(text)
            } else {
                editInputText { ed, start, end ->
                    ed.replace(start, end, text)
                    input.setSelection((start + text.length).coerceAtMost(ed.length))
                }
                requestAutocomplete(input.text.toString())
            }
        }
        onBackspace = {
            if (kbTargetWeb) {
                sendWebBackspace()
            } else {
                editInputText { ed, start, end ->
                    if (start != end) {
                        ed.delete(start, end)
                        input.setSelection(start.coerceAtMost(ed.length))
                    } else if (start > 0) {
                        ed.delete(start - 1, start)
                        input.setSelection((start - 1).coerceAtMost(ed.length))
                    }
                }
                requestAutocomplete(input.text.toString())
            }
        }
        onMoveCursor = { delta ->
            if (kbTargetWeb) sendWebMoveCursor(delta)
            else {
                val len = input.text?.length ?: 0
                val cur = input.selectionEnd.coerceIn(0, len)
                input.setSelection((cur + delta).coerceIn(0, len))
            }
        }
        onSuggestion = { chosen ->
            if (kbTargetWeb) {
                hideTvKeyboard()
                sendWebSetAndSubmit(chosen)
            } else {
                hideTvKeyboard()
                go(chosen)
            }
        }
        onSubmit = {
            if (kbTargetWeb) {
                hideTvKeyboard()
                sendWebSubmit()
            } else {
                val query = input.text.toString()
                hideTvKeyboard()
                go(query)
            }
        }
        onClose = {
            hideTvKeyboard()
            if (!kbTargetWeb) leaveTopBarFocus()
        }
    }

    private inline fun editInputText(block: (Editable, Int, Int) -> Unit) {
        val ed = input.text ?: return
        val s = input.selectionStart.coerceIn(0, ed.length)
        val e = input.selectionEnd.coerceIn(0, ed.length)
        val start = minOf(s, e)
        val end = maxOf(s, e)
        block(ed, start, end)
    }

    private fun showTvKeyboard(forWeb: Boolean, initialQuery: String = "") {
        ensureUiPanels()
        cursor.stopAll()
        kbTargetWeb = forWeb
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        tvKeyboard.visibility = View.VISIBLE
        tvKeyboard.bringToFront()
        val seed = if (forWeb) initialQuery else {
            val txt = input.text?.toString().orEmpty()
            if (txt == currentUrl) "" else txt
        }
        requestAutocomplete(seed)
        tvKeyboard.resetAndFocus()
    }

    private fun hideTvKeyboard() {
        suggestRunnable?.let { handler.removeCallbacks(it) }
        if (!::tvKeyboard.isInitialized || tvKeyboard.visibility != View.VISIBLE) return
        tvKeyboard.clearFocus()
        tvKeyboard.visibility = View.GONE
        if (!kbTargetWeb && topBar.visibility == View.VISIBLE && barDpadActive) {
            input.requestFocus()
        } else {
            wv.requestFocus()
        }
    }

    private fun requestAutocomplete(rawQuery: String) {
        val q = rawQuery.trim()
        activeAutocompleteQuery = q
        val local = buildLocalSuggestions(q)
        tvKeyboard.setSuggestions(local)

        suggestRunnable?.let { handler.removeCallbacks(it) }
        if (q.length < 2 || q.startsWith("http://", true) || q.startsWith("https://", true)) return

        val cached = synchronized(suggestCache) { suggestCache[q.lowercase()] }
        if (cached != null) {
            tvKeyboard.setSuggestions(mergeSuggestions(local, cached))
            return
        }

        val task = Runnable {
            probeExecutor.execute {
                val remote = fetchGoogleSuggestions(q)
                if (remote.isEmpty()) return@execute
                synchronized(suggestCache) { suggestCache[q.lowercase()] = remote }
                handler.post {
                    if (tvKeyboard.visibility == View.VISIBLE && activeAutocompleteQuery == q) {
                        tvKeyboard.setSuggestions(mergeSuggestions(buildLocalSuggestions(q), remote))
                    }
                }
            }
        }
        suggestRunnable = task
        handler.postDelayed(task, 160L)
    }

    private fun buildLocalSuggestions(q: String): List<String> {
        val out = LinkedHashSet<String>(6)
        val ql = q.lowercase()
        val favs = Favorites.snapshot(this)
        val hist = HistoryStore.snapshot(this)

        if (ql.isEmpty()) {
            for (h in hist) {
                val host = short(h.url)
                if (host.isNotBlank()) out.add(host)
                if (out.size >= 3) break
            }
            for (f in favs) {
                val host = short(f.url)
                if (host.isNotBlank()) out.add(host)
                if (out.size >= 5) break
            }
            return out.toList()
        }

        for (f in favs) {
            val host = short(f.url)
            if (host.contains(ql, true) || f.title.contains(ql, true)) out.add(host)
            if (out.size >= 3) break
        }
        for (h in hist) {
            val host = short(h.url)
            if (host.contains(ql, true) || h.title.contains(ql, true)) out.add(host)
            if (out.size >= 4) break
        }
        if (!q.contains(' ') && !q.contains('.') && q.length >= 2) {
            out.add("$q.com")
            out.add("$q.com.br")
        }
        return out.take(5)
    }

    private fun mergeSuggestions(local: List<String>, remote: List<String>): List<String> {
        val merged = LinkedHashSet<String>(6)
        merged.addAll(local)
        for (r in remote) {
            merged.add(r)
            if (merged.size >= 6) break
        }
        return merged.toList()
    }

    private fun fetchGoogleSuggestions(query: String): List<String> {
        var conn: HttpURLConnection? = null
        return try {
            val url = "https://suggestqueries.google.com/complete/search?client=firefox&hl=pt-BR&q=${Uri.encode(query)}"
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1200
                readTimeout = 1200
                useCaches = false
                setRequestProperty("User-Agent", userAgent.ifBlank { DESKTOP_UA })
            }
            if (conn.responseCode !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body).optJSONArray(1) ?: return emptyList()
            val res = ArrayList<String>(5)
            for (i in 0 until minOf(arr.length(), 5)) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) res.add(s)
            }
            res
        } catch (_: Throwable) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    private fun checkAndOpenTvKeyboardForWeb() {
        if (!shouldUseTvKeyboard() || video != null || pseudoVideo || (::menuPanel.isInitialized && menuPanel.visibility == View.VISIBLE)) return
        wv.evaluateJavascript(
            "(function(){var a=document.activeElement;if(!a)return '';" +
                "var t=(a.tagName||'').toUpperCase();" +
                "var ok=(t==='TEXTAREA'||a.isContentEditable);" +
                "if(!ok&&t==='INPUT'){var tp=(a.type||'text').toLowerCase();" +
                "ok=['button','submit','reset','checkbox','radio','file','image','range','color','hidden'].indexOf(tp)<0;}" +
                "if(!ok){window.__tvbTarget=null;return '';}" +
                "window.__tvbTarget=a;" +
                "return String(a.isContentEditable?(a.textContent||''):(a.value||''));})()"
        ) { res ->
            if (res == null || res == "null" || res == "\"\"") {
                if (res == "\"\"") {
                    // Verifica se realmente existe um alvo salvo (campo vazio) vs nenhum input focado
                    wv.evaluateJavascript("window.__tvbTarget?1:0") { has ->
                        if (has == "1") showTvKeyboard(forWeb = true, initialQuery = "")
                    }
                }
                return@evaluateJavascript
            }
            val currentVal = try {
                org.json.JSONTokener(res).nextValue() as? String
            } catch (_: Throwable) { null }
            if (currentVal != null) {
                showTvKeyboard(forWeb = true, initialQuery = currentVal)
            }
        }
    }

    private fun sendWebInsert(txt: String) {
        val q = JSONObject.quote(txt)
        wv.evaluateJavascript(
            "(function(){var a=window.__tvbTarget||document.activeElement;if(!a||!a.isConnected)return '';" +
                "if(a.isContentEditable){a.focus();document.execCommand('insertText',false,$q);return String(a.textContent||'');}" +
                "var s=typeof a.selectionStart==='number'?a.selectionStart:(a.value||'').length;" +
                "var e=typeof a.selectionEnd==='number'?a.selectionEnd:s;" +
                "var v=a.value||'';var nv=v.slice(0,s)+$q+v.slice(e);" +
                "var p=a.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(p,'value');" +
                "if(d&&d.set)d.set.call(a,nv);else a.value=nv;" +
                "var np=s+$q.length;try{a.setSelectionRange(np,np)}catch(ex){}" +
                "a.dispatchEvent(new Event('input',{bubbles:true}));return nv;})()"
        ) { res ->
            val v = res?.let {
                try { org.json.JSONTokener(it).nextValue() as? String } catch (_: Throwable) { null }
            }
            if (v != null && ::tvKeyboard.isInitialized && tvKeyboard.visibility == View.VISIBLE && kbTargetWeb) {
                requestAutocomplete(v)
            }
        }
    }

    private fun sendWebBackspace() {
        wv.evaluateJavascript(
            "(function(){var a=window.__tvbTarget||document.activeElement;if(!a||!a.isConnected)return '';" +
                "if(a.isContentEditable){a.focus();document.execCommand('delete',false,null);return String(a.textContent||'');}" +
                "var v=a.value||'';var s=typeof a.selectionStart==='number'?a.selectionStart:v.length;" +
                "var e=typeof a.selectionEnd==='number'?a.selectionEnd:s;" +
                "var nv=v,np=s;if(s!==e){nv=v.slice(0,s)+v.slice(e);np=s}else if(s>0){nv=v.slice(0,s-1)+v.slice(s);np=s-1}" +
                "var p=a.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(p,'value');" +
                "if(d&&d.set)d.set.call(a,nv);else a.value=nv;" +
                "try{a.setSelectionRange(np,np)}catch(ex){}" +
                "a.dispatchEvent(new Event('input',{bubbles:true}));return nv;})()"
        ) { res ->
            val v = res?.let {
                try { org.json.JSONTokener(it).nextValue() as? String } catch (_: Throwable) { null }
            }
            if (v != null && ::tvKeyboard.isInitialized && tvKeyboard.visibility == View.VISIBLE && kbTargetWeb) {
                requestAutocomplete(v)
            }
        }
    }

    private fun sendWebMoveCursor(delta: Int) {
        wv.evaluateJavascript(
            "(function(){var a=window.__tvbTarget||document.activeElement;if(!a||typeof a.selectionEnd!=='number')return;" +
                "var l=(a.value||'').length;var p=Math.max(0,Math.min(l,a.selectionEnd+($delta)));" +
                "try{a.setSelectionRange(p,p)}catch(ex){}})()", null
        )
    }

    private fun sendWebSetAndSubmit(text: String) {
        val q = JSONObject.quote(text)
        wv.evaluateJavascript(
            "(function(){var a=window.__tvbTarget||document.activeElement;if(!a||!a.isConnected)return;" +
                "if(a.id==='q'&&window.TVB){TVB.navigate($q);return;}" +
                "var p=a.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;" +
                "var d=Object.getOwnPropertyDescriptor(p,'value');" +
                "if(d&&d.set)d.set.call(a,$q);else a.value=$q;" +
                "a.dispatchEvent(new Event('input',{bubbles:true}));" +
                "window.__tvbSubmitTarget&&window.__tvbSubmitTarget(a);})()", null
        )
    }

    private fun sendWebSubmit() {
        wv.evaluateJavascript(
            "(function(){var a=window.__tvbTarget||document.activeElement;if(!a||!a.isConnected)return;" +
                "if(a.id==='q'&&window.TVB&&a.value&&a.value.trim()){TVB.navigate(a.value.trim());return;}" +
                "if(window.__tvbSubmitTarget){window.__tvbSubmitTarget(a);return;}" +
                "try{a.focus()}catch(e){}" +
                "var o={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};" +
                "a.dispatchEvent(new KeyboardEvent('keydown',o));" +
                "a.dispatchEvent(new KeyboardEvent('keypress',o));" +
                "a.dispatchEvent(new KeyboardEvent('keyup',o));" +
                "var f=a.form||(a.closest?a.closest('form'):null);" +
                "if(f){if(typeof f.requestSubmit==='function'){try{f.requestSubmit();return;}catch(e){}}" +
                "var ev=new Event('submit',{bubbles:true,cancelable:true});" +
                "if(f.dispatchEvent(ev)&&typeof f.submit==='function'){f.submit();return;}" +
                "var btn=f.querySelector('button[type=submit],input[type=submit],button:not([type=button])');" +
                "if(btn){btn.click();return;}}" +
                "var root=a.closest?a.closest('ytd-searchbox,form,[role=\"search\"]'):null;" +
                "if(root){var sb=root.querySelector('#search-icon-legacy,button[type=\"submit\"],button[aria-label]');if(sb)sb.click();}" +
                "})()", null
        )
    }

    private fun activeFavicon(): String = currentIconData.ifBlank { currentIconUrl }

    private fun cacheFaviconBitmap(bmp: Bitmap) {
        runCatching {
            val maxDim = 48
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return
            val scaled = if (w > maxDim || h > maxDim) {
                val scale = maxDim.toFloat() / maxOf(w, h)
                Bitmap.createScaledBitmap(
                    bmp,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            val fmt = if (Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            scaled.compress(fmt, 75, out)
            val bytes = out.toByteArray()
            if (bytes.size <= 8_000) {
                currentIconData = "data:image/webp;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            if (scaled !== bmp) scaled.recycle()
        }
    }

    private fun extractPageFaviconUrl(pageUrl: String) {
        wv.evaluateJavascript(
            "(function(){var l=document.querySelector(\"link[rel='apple-touch-icon'],link[rel~='icon']\");" +
                "return l&&l.href?l.href:''})()"
        ) { res ->
            val raw = res?.let {
                try { org.json.JSONTokener(it).nextValue() as? String } catch (_: Throwable) { null }
            }.orEmpty().trim()
            val resolved = if (raw.startsWith("http", true)) raw
            else originOf(pageUrl).takeIf { it.isNotEmpty() }?.let { "$it/favicon.ico" }.orEmpty()
            if (resolved.isNotBlank()) {
                currentIconUrl = resolved
                val fav = activeFavicon()
                if (fav.isNotBlank()) IconStore.put(this@MainActivity, pageUrl, fav)
            }
        }
    }

    private fun applyUserAgent() {
        val target = if (desktopMode) DESKTOP_UA else defaultUserAgent
        wv.settings.userAgentString = target
        userAgent = wv.settings.userAgentString ?: target
    }

    /** Efeitos do modo anônimo: sem cache em disco e sem salvar dados de formulário. */
    private fun applyAnonymousSettings() {
        wv.settings.cacheMode =
            if (anonymousMode) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        @Suppress("DEPRECATION")
        wv.settings.saveFormData = !anonymousMode
    }

    private fun resetPageStreams() {
        lastStream = null
        ytVideoUrl = null
        ytAudioUrl = null
        ytStreamAt = 0L
        probedUrls.clear()
        blockedCount.set(0)
    }

    private fun handleNavigation(url: String): Boolean {
        if (isAdNavigation(url)) return true
        return openVideo(url)
    }

    private fun isAdNavigation(url: String): Boolean {
        if (!url.startsWith("http", true)) return false
        if (PlayerSession.active && originOf(url) != originOf(currentUrl)) return true
        if (!adblockEnabled) return false
        return KNOWN_AD_HOST_OR_PATH.containsMatchIn(url) ||
            Adblock.check(url, currentUrl, "document") ||
            Adblock.check(url, currentUrl, "subdocument")
    }

    private fun inspectNetworkRequest(url: String, headers: Map<String, String>, referer: String) {
        if (PlayerSession.hasFailed(url)) return
        val origin = headers["Origin"] ?: originOf(referer)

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

        if (SEGMENT_OR_STATIC.containsMatchIn(url) || isAdOrPreviewUrl(url)) return

        val mime = inferMime(url)
        if (mime.isNotEmpty()) {
            registerStream(CapturedStream(url, mime, referer, origin, System.currentTimeMillis()))
            return
        }

        if ((CANDIDATE_HINT.containsMatchIn(url) ||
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
                useCaches = false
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
        nativePlayerEnabled && !PlayerSession.active && System.currentTimeMillis() >= PlayerSession.cooldownUntil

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
        // YouTube: reproducao fica sempre no player web. O sequestro nativo
        // capturava streams de anuncios e URLs que expiram/nao combinam
        // (video acelerado ou sem som, zoom esquisito e tela preta).
        if (isYoutubePage(currentUrl)) return false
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
            u.contains("/ads/") ||
            u.contains("thumbnail") || u.contains("beacon")
    }

    private fun isYoutubePage(url: String) =
        url.contains("youtube.com", true) || url.contains("youtu.be", true)

    /** Página de Shorts: CH+/CH− (e PageUp/PageDown) passam de vídeo; as setas
     *  movem o cursor do mouse normalmente e o OK clica (busca, curtir, etc.). */
    private fun isShortsPage() = currentUrl.contains("youtube.com/shorts/", true)

    /**
     * Shorts: CH+/CH− trocam de vídeo. Cadeia de tentativas porque o YouTube
     * varia o DOM conforme o modo (desktop tem botões #navigation-button-*, o
     * layout móvel não): 1) botão de navegação; 2) scrollIntoView no card atual
     * (ytd-reel-video-renderer); 3) wheel no contêiner; 4) setas sintéticas.
     */
    private fun shortsNav(dir: Int) {
        wv.evaluateJavascript(
            "(function(d){try{" +
                "var b=document.querySelector(d>0?'#navigation-button-down button':'#navigation-button-up button');" +
                "if(!b){b=document.querySelector(d>0?'#navigation-button-down':'#navigation-button-up')}" +
                "if(b){b.click();return}" +
                "var rs=document.querySelectorAll('ytd-reel-video-renderer');" +
                "if(rs.length){var cur=-1;" +
                "for(var i=0;i<rs.length;i++){var r=rs[i].getBoundingClientRect();" +
                "if(r.top>-innerHeight*0.5&&r.top<innerHeight*0.6){cur=i;break}}" +
                "if(cur<0)cur=0;" +
                "var t=rs[cur+d];" +
                "if(t){t.scrollIntoView({block:'center'});return}}" +
                "var cont=document.querySelector('#shorts-container');" +
                "if(cont){cont.dispatchEvent(new WheelEvent('wheel',{" +
                "deltaY:d>0?cont.clientHeight:-cont.clientHeight,bubbles:true,cancelable:true}))}" +
                "var k=d>0?'ArrowDown':'ArrowUp';" +
                "var el=document.querySelector('#shorts-player')||document.activeElement||document.body;" +
                "el.dispatchEvent(new KeyboardEvent('keydown',{" +
                "key:k,code:k,keyCode:d>0?40:38,which:d>0?40:38,bubbles:true,cancelable:true}));" +
                "}catch(e){}})($dir)", null
        )
    }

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
        PlayerSession.confirmedPlaying = false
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

    /**
     * Quando o player nativo confirmar que está tocando de verdade, limpa o
     * fullscreen do site que ficou montado por baixo. Se ele falhar antes,
     * o vídeo da página permanece intacto para o usuário continuar nele.
     */
    private fun scheduleWebVideoHandoff() {
        handler.postDelayed({
            if (!PlayerSession.active || !PlayerSession.confirmedPlaying) return@postDelayed
            runCatching { exitVideo?.onCustomViewHidden() }
            video = null
            exitVideo = null
        }, 4000L)
    }

    /** Mantém o cursor ativo por cima do player do site quando não for possível usar o player nativo. */
    private fun enterWebFullscreenCursor(target: View) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideTvKeyboard()
        leaveTopBarFocus()
        topBar.visibility = View.GONE
        if (::menuPanel.isInitialized) menuPanel.visibility = View.GONE
        cursor.targetView = target
        cursor.precisionMode = true
        cursor.visibility = View.VISIBLE
        cursor.bringToFront()
        Toast.makeText(this, "Use as setas e OK no player • BACK para sair", Toast.LENGTH_SHORT).show()
    }

    private fun leaveWebFullscreenCursor() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cursor.targetView = null
        cursor.precisionMode = false
        cursor.visibility = View.VISIBLE
        cursor.bringToFront()
        updateTopBar()
    }

    private fun buildTopBar(): LinearLayout {
        val barContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A1326.toInt())
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }

        fun navBtn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isAllCaps = false
            isFocusable = true
            isFocusableInTouchMode = false
            background = pillBg(0xFF162442.toInt(), 0x33FFFFFF, radiusDp = 9)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            minWidth = dp(38); minimumWidth = dp(38)
            minHeight = dp(38); minimumHeight = dp(38)
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(
                    if (has) 0xFF1F3866.toInt() else 0xFF162442.toInt(),
                    if (has) 0xFF22D3EE.toInt() else 0x33FFFFFF,
                    radiusDp = 9,
                    strokeDp = if (has) 2 else 1
                )
            }
            setOnClickListener { onClick() }
        }

        btnBack = navBtn("←") { if (wv.canGoBack()) wv.goBack() }
        btnFwd = navBtn("→") { if (wv.canGoForward()) wv.goForward() }
        val btnReload = navBtn("↻") { wv.reload() }
        val btnHome = navBtn("⌂") { leaveTopBarFocus(); wv.loadUrl(HOME_URL) }

        urlBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg(0xFF0E1A33.toInt(), 0x4438BDF8, radiusDp = 20)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }

        lockIcon = TextView(this).apply {
            text = "🔒"
            textSize = 13f
            setTextColor(0xFF3DDC84.toInt())
            setPadding(0, 0, dp(8), 0)
            isFocusable = false
        }

        input = EditText(this).apply {
            setSingleLine(true)
            hint = "Pesquisar ou digitar um endereço..."
            setHintTextColor(0xFF7D8AA4.toInt())
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(Color.TRANSPARENT)
            setSelectAllOnFocus(true)
            showSoftInputOnFocus = false
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(0, dp(4), 0, dp(4))
            setOnFocusChangeListener { _, has ->
                urlBox.background = pillBg(
                    0xFF0E1A33.toInt(),
                    if (has) 0xFF22D3EE.toInt() else 0x4438BDF8,
                    radiusDp = 20,
                    strokeDp = if (has) 2 else 1
                )
                if (has) {
                    barDpadActive = true
                    selectAll()
                }
            }
            setOnClickListener {
                barDpadActive = true
                requestFocus()
                selectAll()
                if (shouldUseTvKeyboard()) {
                    showTvKeyboard(forWeb = false)
                } else {
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            setOnEditorActionListener { _, action, ev ->
                if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE ||
                    (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                ) {
                    go(text.toString()); true
                } else false
            }
        }

        urlBox.addView(lockIcon, LinearLayout.LayoutParams(-2, -2))
        urlBox.addView(input, LinearLayout.LayoutParams(0, -2, 1f))

        favBtn = navBtn("☆") {
            val u = wv.url ?: currentUrl
            if (u.isEmpty() || u.startsWith("file:")) {
                Toast.makeText(this, "Abra um site antes de favoritar", Toast.LENGTH_SHORT).show()
                return@navBtn
            }
            val fav = activeFavicon()
            if (fav.isNotBlank()) IconStore.put(this, u, fav)
            val added = Favorites.toggle(this, wv.title ?: currentTitle, u, fav)
            updateTopBar()
            Toast.makeText(
                this,
                if (added) "Adicionado aos favoritos" else "Removido dos favoritos",
                Toast.LENGTH_SHORT
            ).show()
        }

        val btnMenu = navBtn("☰") { leaveTopBarFocus(); showMenu(0) }

        val gap = dp(6)
        row.addView(btnBack, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        row.addView(btnFwd, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        row.addView(btnReload, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        row.addView(btnHome, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })
        row.addView(urlBox, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
        row.addView(favBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        row.addView(btnMenu, LinearLayout.LayoutParams(-2, -2))

        val divider = View(this).apply { setBackgroundColor(0x26FFFFFF) }
        barContainer.addView(row, LinearLayout.LayoutParams(-1, -2))
        barContainer.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
        return barContainer
    }

    private fun buildMenuPanel(): FrameLayout {
        val backdrop = FrameLayout(this).apply {
            setBackgroundColor(0xB8050A14.toInt())
            isClickable = true
            isFocusable = false
            setOnClickListener { hideMenu() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(0xFF0D182E.toInt(), 0xFF22D3EE.toInt(), radiusDp = 14)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            isClickable = true
        }

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun tabBtn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = false
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minWidth = 0; minimumWidth = 0
            setOnFocusChangeListener { _, _ -> refreshMenuTabStyles() }
            setOnClickListener { onClick() }
        }

        tabHistBtn = tabBtn("Histórico") { activeMenuTab = 0; renderMenuContent() }
        tabCleanBtn = tabBtn("Limpeza") { activeMenuTab = 1; renderMenuContent() }
        tabSettingsBtn = tabBtn("Configurações") { activeMenuTab = 2; renderMenuContent() }
        tabAboutBtn = tabBtn("Sobre") { activeMenuTab = 3; renderMenuContent() }
        tabCloseBtn = tabBtn("✕") { hideMenu() }.apply {
            background = pillBg(0xFF1E293B.toInt(), 0x44FFFFFF)
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(
                    if (has) 0xFFEF4444.toInt() else 0xFF1E293B.toInt(),
                    if (has) 0xFFFFFFFF.toInt() else 0x44FFFFFF
                )
            }
        }

        val gap = dp(8)
        tabsRow.addView(tabHistBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = gap })
        tabsRow.addView(tabCleanBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = gap })
        tabsRow.addView(tabSettingsBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = gap })
        tabsRow.addView(tabAboutBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = gap })
        tabsRow.addView(tabCloseBtn, LinearLayout.LayoutParams(-2, -2))

        menuList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val scroll = ScrollView(this).apply {
            addView(menuList, FrameLayout.LayoutParams(-1, -2))
        }

        card.addView(tabsRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        card.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        backdrop.addView(card, FrameLayout.LayoutParams(-1, -1).apply {
            setMargins(dp(24), dp(24), dp(24), dp(24))
        })
        return backdrop
    }

    private fun refreshMenuTabStyles() {
        val tabs = listOf(tabHistBtn to 0, tabCleanBtn to 1, tabSettingsBtn to 2, tabAboutBtn to 3)
        for ((btn, idx) in tabs) {
            val active = activeMenuTab == idx
            val focused = btn.hasFocus()
            btn.background = pillBg(
                when {
                    active -> 0xFF0E4A7A.toInt()
                    focused -> 0xFF233963.toInt()
                    else -> 0xFF162442.toInt()
                },
                when {
                    focused -> 0xFF22D3EE.toInt()
                    active -> 0xAA38BDF8.toInt()
                    else -> 0x33FFFFFF
                }
            )
            btn.setTextColor(if (active) 0xFF7DD3FC.toInt() else Color.WHITE)
        }
    }

    private fun menuItemButton(title: String, subtitle: String? = null, accent: Boolean = false, onClick: () -> Unit): Button {
        val label = if (subtitle.isNullOrBlank()) title else "$title\n$subtitle"
        return Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            setTextColor(if (accent) 0xFF38BDF8.toInt() else Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = false
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = pillBg(0xFF13213D.toInt(), 0x33FFFFFF)
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(
                    if (has) 0xFF1D3563.toInt() else 0xFF13213D.toInt(),
                    if (has) 0xFF22D3EE.toInt() else 0x33FFFFFF
                )
            }
            setOnClickListener { onClick() }
        }
    }

    private fun renderMenuContent() {
        // Controle remoto: lembra em que item da lista estava o foco antes de
        // reconstruir, para restaurá-lo no fim (o foco não "pula" para as abas
        // nem se perde ao ligar/desligar uma opção).
        val indiceAntes = menuList.findFocus()?.let { menuList.indexOfChild(it) } ?: -1
        refreshMenuTabStyles()
        menuList.removeAllViews()
        val rowMargin = dp(8)

        when (activeMenuTab) {
            0 -> {
                val arr = HistoryStore.snapshot(this)
                if (arr.isEmpty()) {
                    menuList.addView(TextView(this).apply {
                        text = "Nenhum site visitado no histórico ainda."
                        setTextColor(0xFF94A3B8.toInt())
                        textSize = 15f
                        setPadding(dp(12), dp(24), dp(12), dp(24))
                        gravity = Gravity.CENTER
                    })
                } else {
                    menuList.addView(
                        menuItemButton("Limpar todo o histórico", accent = true) {
                            HistoryStore.clear(this)
                            wv.clearHistory()
                            Toast.makeText(this, "Histórico limpo", Toast.LENGTH_SHORT).show()
                            renderMenuContent()
                        },
                        LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                    )
                    for (it in arr) {
                        val t = it.title.ifBlank { short(it.url) }
                        val whenStr = if (it.ts > 0) timeFmt.format(Date(it.ts)) else ""
                        val sub = "${short(it.url)}  •  $whenStr"
                        menuList.addView(
                            menuItemButton(t, sub) {
                                hideMenu()
                                wv.loadUrl(it.url)
                            },
                            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                        )
                    }
                }
            }

            1 -> {
                menuList.addView(
                    menuItemButton("Limpar Histórico de Navegação", "Apaga a lista de páginas visitadas") {
                        HistoryStore.clear(this)
                        wv.clearHistory()
                        Toast.makeText(this, "Histórico apagado", Toast.LENGTH_SHORT).show()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton("Limpar Cache", "Remove arquivos temporários para liberar espaço") {
                        wv.clearCache(true)
                        Toast.makeText(this, "Cache limpo", Toast.LENGTH_SHORT).show()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton("Limpar Cookies e Dados de Sites", "Encerra sessões e limpa dados salvos pelos sites") {
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().flush()
                        WebStorage.getInstance().deleteAllData()
                        Toast.makeText(this, "Cookies e dados limpos", Toast.LENGTH_SHORT).show()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton("Limpar Tudo (Histórico + Cache + Cookies)", "Restaura navegação limpa sem apagar favoritos", accent = true) {
                        HistoryStore.clear(this)
                        wv.clearHistory()
                        wv.clearCache(true)
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().flush()
                        WebStorage.getInstance().deleteAllData()
                        Toast.makeText(this, "Histórico, cache e cookies limpos", Toast.LENGTH_SHORT).show()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
            }

            2 -> {
                menuList.addView(
                    TextView(this).apply {
                        val st = runCatching { JSONObject(Adblock.stats()) }.getOrNull()
                        val ok = st?.optBoolean("ok") == true
                        val rules = st?.optLong("rules") ?: 0L
                        val motor = if (ok) "OK · $rules regras" else "iniciando ou indisponível"
                        text = "Motor de bloqueio: $motor\nAnúncios bloqueados nesta página: ${blockedCount.get()}"
                        setTextColor(0xFF7DD3FC.toInt())
                        textSize = 13f
                        setPadding(dp(12), dp(4), dp(12), dp(6))
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Bloqueio de Anúncios (Adblock): ${if (adblockEnabled) "ATIVADO" else "DESATIVADO"}",
                        "Bloqueia popups, trackers e banners nos sites",
                        accent = adblockEnabled
                    ) {
                        adblockEnabled = !adblockEnabled
                        BrowserPrefs.setAdblockEnabled(this, adblockEnabled)
                        renderMenuContent()
                        if (currentUrl.startsWith("http", true)) wv.reload()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Player Nativo Automático (TV): ${if (nativePlayerEnabled) "ATIVADO" else "DESATIVADO"}",
                        "Abre streams compatíveis direto no player nativo",
                        accent = nativePlayerEnabled
                    ) {
                        nativePlayerEnabled = !nativePlayerEnabled
                        BrowserPrefs.setNativePlayerEnabled(this, nativePlayerEnabled)
                        renderMenuContent()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Modo Desktop (Versão PC): ${if (desktopMode) "ATIVADO" else "DESATIVADO"}",
                        "Solicita versão de computador aos sites",
                        accent = desktopMode
                    ) {
                        desktopMode = !desktopMode
                        BrowserPrefs.setDesktopMode(this, desktopMode)
                        applyUserAgent()
                        renderMenuContent()
                        if (currentUrl.startsWith("http", true)) wv.reload()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Modo Anônimo: ${if (anonymousMode) "ATIVADO" else "DESATIVADO"}",
                        "Não grava histórico, cookies nem cache desta sessão",
                        accent = anonymousMode
                    ) {
                        anonymousMode = !anonymousMode
                        BrowserPrefs.setAnonymous(this, anonymousMode)
                        applyAnonymousSettings()
                        if (!anonymousMode) {
                            runCatching {
                                CookieManager.getInstance().removeAllCookies(null)
                                CookieManager.getInstance().flush()
                                WebStorage.getInstance().deleteAllData()
                                wv.clearCache(true)
                            }
                            Toast.makeText(this, "Dados da sessão anônima descartados", Toast.LENGTH_SHORT).show()
                        }
                        renderMenuContent()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Limpar Cache ao Sair do App: ${if (BrowserPrefs.isClearOnExit(this)) "ATIVADO" else "DESATIVADO"}",
                        "Ao fechar, apaga arquivos temporários — login e favoritos ficam",
                        accent = BrowserPrefs.isClearOnExit(this)
                    ) {
                        BrowserPrefs.setClearOnExit(this, !BrowserPrefs.isClearOnExit(this))
                        renderMenuContent()
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton("Ir para Página Inicial", "Abre o painel principal com favoritos e histórico") {
                        hideMenu()
                        wv.loadUrl(HOME_URL)
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
            }

            3 -> {
                val versao = Updater.currentVersion(this)
                menuList.addView(
                    TextView(this).apply {
                        text = "TV Browser\nVersão $versao\n\n" +
                            "Navegador para Android TV com bloqueio de anúncios, " +
                            "player nativo, favoritos, histórico, downloads e " +
                            "teclado na tela. As atualizações saem pela release " +
                            "mais recente do GitHub."
                        setTextColor(0xFF7DD3FC.toInt())
                        textSize = 13f
                        setPadding(dp(12), dp(4), dp(12), dp(10))
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
                menuList.addView(
                    menuItemButton(
                        "Verificar Atualização do App",
                        "Busca nova versão, baixa e abre o instalador pela TV"
                    ) {
                        Toast.makeText(this, "Verificando atualizações…", Toast.LENGTH_SHORT).show()
                        Updater.check(this) { msg, apkUrl ->
                            if (apkUrl != null) {
                                Updater.downloadAndInstall(this, apkUrl) { st ->
                                    Toast.makeText(this, st, Toast.LENGTH_LONG).show()
                                }
                            } else {
                                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = rowMargin }
                )
            }
        }

        // Controle remoto: devolve o foco ao mesmo item após a lista ser
        // reconstruída (a ordem dos itens não muda nas alternâncias); se a
        // lista ficou vazia, o foco fica nas abas, como antes.
        if (indiceAntes >= 0 && menuList.childCount > 0) {
            val alvo = menuList.getChildAt(minOf(indiceAntes, menuList.childCount - 1))
            if (alvo?.isFocusable == true) {
                alvo.requestFocus()
                // Reforço após o layout: o ScrollView só consegue rolar até o
                // item focado quando já tem as medidas prontas. Sem isso o
                // foco “sumia” num item fora da área visível.
                menuList.post {
                    if (menuPanel.visibility == View.VISIBLE) alvo.requestFocus()
                }
            }
        }
    }

    /** Aba do menu correspondente à lista mostrada (para devolver o foco). */
    private fun abaAtivaMenu(): Button = when (activeMenuTab) {
        0 -> tabHistBtn
        1 -> tabCleanBtn
        2 -> tabSettingsBtn
        else -> tabAboutBtn
    }

    private fun showMenu(tab: Int) {
        ensureUiPanels()
        cursor.stopAll()
        hideTvKeyboard()
        leaveTopBarFocus()
        activeMenuTab = tab
        menuPanel.visibility = View.VISIBLE
        menuPanel.bringToFront()
        renderMenuContent()
        when (tab) {
            1 -> tabCleanBtn.requestFocus()
            2 -> tabSettingsBtn.requestFocus()
            else -> tabHistBtn.requestFocus()
        }
    }

    private fun hideMenu() {
        if (::menuPanel.isInitialized) menuPanel.visibility = View.GONE
        updateTopBar()
        wv.requestFocus()
        // Página inicial (file:): re-renderiza para refletir o que mudou no
        // menu oculto (configurações/limpeza) — nada de estado velho na tela.
        if (currentUrl.startsWith("file:")) {
            wv.evaluateJavascript("renderAll&&renderAll()", null)
        }
    }

    private fun pillBg(fill: Int, stroke: Int, radiusDp: Int = 10, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(strokeDp), stroke)
    }

    private fun updateTopBar() {
        val u = currentUrl
        val isHome = u.isEmpty() || u.startsWith("file:")
        val inFullscreen = video != null || pseudoVideo
        if (isHome || inFullscreen) {
            topBar.visibility = View.GONE
            if (isHome) leaveTopBarFocus()
            return
        }

        topBar.visibility = View.VISIBLE
        if (!barDpadActive && !input.hasFocus() && (!::tvKeyboard.isInitialized || tvKeyboard.visibility != View.VISIBLE)) {
            wv.requestFocus()
        }

        val isHttps = u.startsWith("https://", true)
        lockIcon.text = if (isHttps) "🔒" else "⚠"
        lockIcon.setTextColor(if (isHttps) 0xFF3DDC84.toInt() else 0xFFF59E0B.toInt())

        if (!input.hasFocus()) {
            input.setText(u)
        }

        val isFav = Favorites.has(this, u)
        favBtn.text = if (isFav) "★" else "☆"
        favBtn.setTextColor(if (isFav) 0xFFFFD54F.toInt() else Color.WHITE)

        btnBack.alpha = if (wv.canGoBack()) 1f else 0.45f
        btnFwd.alpha = if (wv.canGoForward()) 1f else 0.45f
    }

    private fun openVideo(url: String): Boolean {
        if (!VIDEO_EXT.containsMatchIn(url)) return false
        if (!nativePlayerEnabled || PlayerSession.hasFailed(url) || !canAutoLaunchPlayer()) return false
        launchNativePlayer(CapturedStream(url, inferMime(url), currentUrl, originOf(currentUrl), System.currentTimeMillis()))
        return true
    }

    private fun applyCosmetics(url: String) {
        // Rede de seguranca: se a injecao document-start (API 107+ no celular ou
        // reescrita do HTML principal na TV) nao rodou para esta carga, instala
        // o script de anuncios tardiamente. E idempotente (guarda __tvbYtAds):
        // no caminho normal nao faz nada; no caminho de excecao garante o laco
        // que silencia, clica em pular e salta o ad-showing.
        val ytJs = if (adblockEnabled && isYtHost(url)) ytDocStartCache else ""
        if (ytJs.isNotBlank()) runCatching { wv.evaluateJavascript(ytJs, null) }
        // Desempenho (estudo P4): a consulta de cosméticos é JNI e disputa o
        // Mutex global do engine com as verificações de rede do
        // shouldInterceptRequest — na main thread, travava o início/fim de
        // página em TVs fracas. Sai do caminho da UI (mesmo padrão do
        // autocomplete) e devolve o resultado via handler.post.
        probeExecutor.execute {
            val css = Adblock.cosmetic(url)
            handler.post {
                runCatching {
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
            }
        }
    }

    private fun isYtHost(u: String): Boolean {
        val h = runCatching { Uri.parse(u).host?.lowercase(Locale.US) ?: "" }.getOrDefault("")
        return YT_HOST_RE.containsMatchIn(h)
    }

    /** Insere o script logo apos o <!doctype> (antes do <html>): rodar antes
     *  dele entraria em quirks mode e mudaria o layout da pagina. */
    private fun injectDocStart(html: String, tag: String): String {
        val m = DOCTYPE_RE.find(html) ?: return tag + html
        val i = m.range.last + 1
        return html.substring(0, i) + tag + html.substring(i)
    }

    /**
     * Bloqueio estilo Brave para WebViews sem DOCUMENT_START_SCRIPT (TV):
     * busca o HTML principal do YouTube e devolve o mesmo documento com o
     * script de anuncios embutido no inicio. O WebView executa esse script
     * ANTES de qualquer script da pagina — a poda de adPlacements/adSlots no
     * player response acontece antes do player ler os dados, logo o anuncio
     * nunca e agendado (mesmo resultado do celular com WebView 107+).
     */
    private fun ytRewriteMainframe(u: String, r: WebResourceRequest): WebResourceResponse? {
        if (!isYtHost(u)) return null
        val js = ytDocStartCache
        if (js.isBlank()) return null
        val c = URL(u).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", userAgent)
            // Desempenho (estudo P2): sem o Accept-Encoding o servidor devolve
            // o HTML de watch do YouTube sem compressão (1,5–2,5 MB); com gzip
            // são ~300 KB — é o maior ganho individual de espera na TV.
            // (O WebView nativo sempre comprime; a interceptação não devia
            // custar mais que o caminho normal.)
            runCatching { c.setRequestProperty("Accept-Encoding", "gzip") }
            r.requestHeaders?.forEach { (k, v) ->
                if (k.equals("Accept", true) || k.equals("Accept-Language", true)) {
                    runCatching { c.setRequestProperty(k, v) }
                }
            }
            val cookie = CookieManager.getInstance().getCookie(u)
            if (!cookie.isNullOrBlank()) c.setRequestProperty("Cookie", cookie)
            c.connect()
            if (c.responseCode !in 200..299) return null
            val ctype = (c.contentType ?: "").lowercase(Locale.US)
            if (!ctype.startsWith("text/html") && !ctype.startsWith("application/xhtml")) return null
            val charsetName = Regex("charset=([\\w-]+)").find(ctype)?.groupValues?.get(1)
                ?.lowercase(Locale.US) ?: "utf-8"
            // Repõe os Set-Cookie da resposta no CookieManager — mantem login,
            // consentimento e preferencias do YouTube funcionando na TV.
            c.headerFields?.forEach { (k, vs) ->
                if (k != null && k.equals("Set-Cookie", true) && !vs.isNullOrEmpty()) {
                    vs.forEach { sc ->
                        runCatching { CookieManager.getInstance().setCookie(c.url.toString(), sc) }
                    }
                }
            }
            // Se veio comprimido, descomprime antes de ler o texto: o corpo
            // devolvido via shouldInterceptRequest não é descomprimido pelo
            // WebView. Sem Content-Encoding na resposta, nada muda.
            val html = run {
                val raw = c.inputStream
                val gz = (c.contentEncoding ?: "").equals("gzip", ignoreCase = true)
                val input = if (gz) java.util.zip.GZIPInputStream(raw) else raw
                input.bufferedReader(charset(charsetName)).use { it.readText() }
            }
            val injected = injectDocStart(html, "<script>" + js + "</script>")
            return WebResourceResponse(
                "text/html",
                charsetName,
                ByteArrayInputStream(injected.toByteArray(charset(charsetName)))
            )
        } finally {
            runCatching { c.disconnect() }
        }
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
                    // Desempenho (estudo P4): consulta JNI fora da UI thread
                    // (mesmo padrão do autocomplete) — o callback do
                    // evaluateJavascript roda na main thread e o engine tem
                    // Mutex único disputado pelas verificações de rede.
                    probeExecutor.execute {
                        val json = Adblock.generic(url, parts[0], parts[1])
                        handler.post {
                            runCatching { wv.evaluateJavascript("__tvb.inject($json)", null) }
                        }
                    }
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
                "window.__tvbSubmitTarget=function(a){if(!a)return;try{a.focus()}catch(e){}" +
                "var o={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};" +
                "a.dispatchEvent(new KeyboardEvent('keydown',o));" +
                "a.dispatchEvent(new KeyboardEvent('keypress',o));" +
                "a.dispatchEvent(new KeyboardEvent('keyup',o));" +
                "var f=a.form||(a.closest?a.closest('form'):null);" +
                "if(f){if(typeof f.requestSubmit==='function'){try{f.requestSubmit();return;}catch(e){}}" +
                "var ev=new Event('submit',{bubbles:true,cancelable:true});" +
                "if(f.dispatchEvent(ev)&&typeof f.submit==='function'){f.submit();return;}" +
                "var btn=f.querySelector('button[type=submit],input[type=submit],button:not([type=button])');" +
                "if(btn){btn.click();return;}}" +
                "var root=a.closest?a.closest('ytd-searchbox,form,[role=\"search\"]'):null;" +
                "if(root){var sb=root.querySelector('#search-icon-legacy,button[type=\"submit\"],button[aria-label]');if(sb)sb.click();}};" +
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
                "if(!v||v.tagName!=='VIDEO')return;" +
                "if(location.pathname.indexOf('/shorts/')===0)return;" +
                "if(v.videoWidth<200||v.videoHeight<120)return;" +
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
        hideTvKeyboard()
        leaveTopBarFocus()
        wv.loadUrl(url)
    }

    private fun startVoiceSearch() {
        runCatching {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            startActivityForResult(i, REQ_VOICE)
        }.onFailure {
            Toast.makeText(this, "Reconhecimento de voz indisponível neste aparelho", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) go(text)
        }
    }

    /** Controles que disparam ACTION_WEB_SEARCH (botão de voz do controle em algumas TVs). */
    private fun handleWebSearchIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_WEB_SEARCH) return
        val q = intent.getStringExtra("query")
            ?.ifBlank { intent.getStringExtra(RecognizerIntent.EXTRA_RESULTS) }
            ?.trim().orEmpty()
        if (q.isNotBlank()) go(q)
    }

    private fun focusUrlInput(openKeyboard: Boolean) {
        cursor.stopAll()
        if (topBar.visibility != View.VISIBLE) return
        barDpadActive = true
        input.requestFocus()
        input.selectAll()
        if (openKeyboard) {
            if (shouldUseTvKeyboard()) {
                showTvKeyboard(forWeb = false)
            } else {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                input.post { imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
            }
        }
    }

    private fun leaveTopBarFocus() {
        barDpadActive = false
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        topBar.clearFocus()
        wv.requestFocus()
        if (!currentUrl.startsWith("file:") && currentUrl.isNotBlank()) {
            input.setText(currentUrl)
        }
    }

    private fun exitPseudoVideo() {
        pseudoVideo = false
        wv.evaluateJavascript("window.__tvbExitFs&&window.__tvbExitFs()", null)
        leaveWebFullscreenCursor()
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('/').ifEmpty { u }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!isTvHardware) {
                lastInteractionWasDpad = false
                updateImeSuppression()
            }
            if (::tvKeyboard.isInitialized && tvKeyboard.visibility == View.VISIBLE) {
                val loc = IntArray(2)
                tvKeyboard.getLocationOnScreen(loc)
                val inKb = ev.rawX >= loc[0] && ev.rawX <= loc[0] + tvKeyboard.width &&
                    ev.rawY >= loc[1] && ev.rawY <= loc[1] + tvKeyboard.height
                if (!inKb) {
                    hideTvKeyboard()
                }
            }
        } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
            lastUserActionAt = System.currentTimeMillis()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP

        if (down && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
                code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_MENU)
        ) {
            lastInteractionWasDpad = true
            updateImeSuppression()
        }

        if (::menuPanel.isInitialized && menuPanel.visibility == View.VISIBLE) {
            if (down && (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU)) {
                hideMenu()
                return true
            }
            // Navegação determinística no controle: ABA → 1º item da lista
            // (baixo) e 1º item → ABA ATIVA (cima). Sem isso a busca de foco
            // genérica às vezes caía na aba errada ou “perdia” o foco entre a
            // lista e as abas.
            if (down && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN)) {
                val foco = window.currentFocus
                val emAba = foco === tabHistBtn || foco === tabCleanBtn ||
                    foco === tabSettingsBtn || foco === tabAboutBtn || foco === tabCloseBtn
                val idxItem = foco?.let { menuList.indexOfChild(it) } ?: -1
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (emAba) {
                        val primeiro = (0 until menuList.childCount)
                            .map { menuList.getChildAt(it) }
                            .firstOrNull { it.isFocusable }
                        primeiro?.requestFocus()
                        return true
                    }
                    // Fim da lista: fica no último item, não escapa para fora
                    if (idxItem >= 0 && idxItem >= menuList.childCount - 1) return true
                } else if (idxItem == 0) {
                    abaAtivaMenu().requestFocus()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        if (::tvKeyboard.isInitialized && tvKeyboard.visibility == View.VISIBLE) {
            if (down) {
                when (code) {
                    KeyEvent.KEYCODE_BACK -> {
                        hideTvKeyboard()
                        if (!kbTargetWeb) leaveTopBarFocus()
                        return true
                    }
                    KeyEvent.KEYCODE_DEL -> {
                        tvKeyboard.onBackspace?.invoke()
                        return true
                    }
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SEARCH -> {
                        if (event.repeatCount == 0) tvKeyboard.onSubmit?.invoke()
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        if (topBar.visibility == View.VISIBLE && (barDpadActive || input.hasFocus())) {
            if (down) {
                when (code) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        leaveTopBarFocus()
                        return true
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        leaveTopBarFocus()
                        showMenu(0)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER -> {
                        if (input.hasFocus()) {
                            if (shouldUseTvKeyboard()) {
                                showTvKeyboard(forWeb = false)
                            } else {
                                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                            }
                            return true
                        }
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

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
            // CH+/CH−: rola a página e, nos Shorts, passa de vídeo — as setas
            // ficam livres para o cursor do mouse (buscar, curtir, comentar…).
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down && video == null && !pseudoVideo) {
                    if (isShortsPage()) {
                        if (event.repeatCount == 0) shortsNav(-1)
                    } else wv.scrollBy(0, -dp(360))
                }
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down && video == null && !pseudoVideo) {
                    if (isShortsPage()) {
                        if (event.repeatCount == 0) shortsNav(1)
                    } else wv.scrollBy(0, dp(360))
                }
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
            // Botão de voz/assistente do controle remoto (KEYCODE_VOICE_SEARCH não existe no SDK)
            KeyEvent.KEYCODE_VOICE_ASSIST -> {
                if (down && event.repeatCount == 0 && video == null && !pseudoVideo) startVoiceSearch()
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_BOOKMARK -> {
                if (down && video == null && !pseudoVideo) {
                    if (topBar.visibility == View.VISIBLE) {
                        focusUrlInput(openKeyboard = true)
                    } else {
                        showMenu(0)
                    }
                }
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
        wv.resumeTimers()
        PlayerSession.active = false
        if (PlayerSession.hasFailed(lastStream?.url)) lastStream = null
        if (PlayerSession.hasFailed(ytVideoUrl) || PlayerSession.hasFailed(ytAudioUrl)) {
            ytVideoUrl = null
            ytAudioUrl = null
        }
        if (video != null) {
            Toast.makeText(this, "Player nativo indisponível — use o player do site com o cursor", Toast.LENGTH_LONG).show()
        }
        if (adblockEnabled && currentUrl.startsWith("http", true)) {
            applyCosmetics(currentUrl)
            probeGeneric(currentUrl)
        }
        if (currentUrl.startsWith("file:")) {
            wv.evaluateJavascript("renderAll&&renderAll()", null)
        }
        updateTopBar()
    }

    override fun onPause() {
        super.onPause()
        cursor.stopAll()
        wv.onPause()
        // Desempenho (item 4): pausa os timers de JS quando a tela do navegador
        // nao esta visivel (atrás do player nativo ou em segundo plano),
        // liberando CPU nas TVs de 1 GB. Volta simétrico no onResume.
        wv.pauseTimers()
    }

    /** Aparelhos com pouca RAM: libera o que dá quando o sistema pede memória. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            probedUrls.clear()
            blockedCount.set(0)
            @Suppress("DEPRECATION")
            runCatching { wv.freeMemory() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        probeExecutor.shutdownNow()
        cursor.stopAll()
        if (anonymousMode) {
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                wv.clearCache(true)
            }
        }
        wv.destroy()
    }
}
