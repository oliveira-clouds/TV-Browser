package com.tvbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

private val VIDEO_EXT = Regex("\\.(mp4|m3u8|webm|mkv|mpd|avi|mov|ts|m4v)([?#].*)?$", RegexOption.IGNORE_CASE)
private val STREAM_EXT = Regex("\\.(mp4|m3u8|mpd|webm|mkv)([?#].*)?$", RegexOption.IGNORE_CASE)
private const val HOME_URL = "file:///android_asset/home.html"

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

    private lateinit var videoHud: LinearLayout
    private lateinit var videoHudInfo: TextView
    private lateinit var videoHudProgress: ProgressBar

    private var video: View? = null
    private var exitVideo: WebChromeClient.CustomViewCallback? = null
    private var pseudoVideo = false
    private var lastBack = 0L

    @Volatile private var currentUrl = ""
    @Volatile private var lastStreamUrl: String? = null
    @Volatile private var lastStreamReferer: String? = null
    @Volatile private var lastStreamAt = 0L
    private var ignoreAutoPlayerUntil = 0L
    private var currentTitle = ""
    private var userAgent = ""

    private val handler = Handler(Looper.getMainLooper())
    private val hideVideoHud = Runnable { videoHud.visibility = View.GONE }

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
                if (System.currentTimeMillis() < ignoreAutoPlayerUntil) return@runOnUiThread
                val page = currentUrl
                val isMseSite = page.contains("youtube.com", true) ||
                    page.contains("youtu.be", true) ||
                    page.contains("globoplay", true) ||
                    page.contains("twitch.tv", true)

                val directSrc = videoSrc.takeIf {
                    it.startsWith("http", true) && STREAM_EXT.containsMatchIn(it) && !it.contains("googlevideo.com", true)
                }
                val sniffedSrc = lastStreamUrl?.takeIf {
                    !isMseSite && System.currentTimeMillis() - lastStreamAt < 15_000L
                }
                val target = directSrc ?: sniffedSrc

                if (target != null) {
                    wv.evaluateJavascript("window.__tvbPauseAll&&window.__tvbPauseAll()", null)
                    launchNativePlayer(target, lastStreamReferer ?: page)
                    return@runOnUiThread
                }

                // Fallback: vídeo fica no WebView em tela cheia + HUD da TV
                wv.evaluateJavascript("window.__tvbTryFs&&window.__tvbTryFs()", null)
            }
        }

        @JavascriptInterface
        fun onPseudoFullscreen() {
            runOnUiThread {
                if (video == null) {
                    pseudoVideo = true
                    enterVideoUi()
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
                    lastStreamUrl = null
                    return null
                }
                val source = r.requestHeaders?.get("Referer") ?: currentUrl.ifEmpty { u }
                if (Adblock.check(u, source, Adblock.typeOf(u))) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (STREAM_EXT.containsMatchIn(u) && !u.contains("googlevideo.com", true)) {
                    lastStreamUrl = u
                    lastStreamReferer = source
                    lastStreamAt = System.currentTimeMillis()
                }
                return null
            }

            override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean = openVideo(url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                openVideo(r.url.toString())

            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                currentUrl = url
                currentTitle = ""
                lastStreamUrl = null
                if (pseudoVideo) exitPseudoVideo()
                updateBarAndStar()
                applyCosmetics(url)
            }

            override fun onPageFinished(v: WebView, url: String) {
                currentTitle = v.title ?: ""
                updateBarAndStar()
                probeGeneric(url)
                installVideoWatcher()
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (video != null) { cb.onCustomViewHidden(); return }
                pseudoVideo = false
                video = view; exitVideo = cb
                wv.visibility = View.GONE
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
                enterVideoUi()
            }

            override fun onHideCustomView() {
                video?.let { root.removeView(it) }
                video = null; exitVideo = null
                leaveVideoUi()
                wv.visibility = View.VISIBLE
            }
        }

        cursor.web = wv
        cursor.onTopEdge = { showToolbar(openKeyboard = false) }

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

        videoHud = buildVideoHud()
        videoHud.visibility = View.GONE

        root.addView(wv, FrameLayout.LayoutParams(-1, -1))
        root.addView(cursor, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.LEFT; setMargins(dp(10), dp(10), dp(10), 0)
        })
        root.addView(toolbar, FrameLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(10), dp(10), dp(10), 0)
        })
        root.addView(videoHud, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(36), 0, dp(36), dp(28))
        })
        setContentView(root)

        wv.loadUrl(HOME_URL)
        Adblock.start(this)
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

    private fun buildVideoHud(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg(0xCC0E1525.toInt(), 0x44FFFFFF)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        videoHudProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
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
        videoHudInfo = TextView(this).apply {
            text = "▶ Vídeo em tela cheia"
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        val hint = TextView(this).apply {
            text = "OK: Play/Pause  •  ←/→: ±10s  •  ↑/↓: Velocidade  •  BACK: Sair"
            setTextColor(0xFF94A3B8.toInt())
            textSize = 12f
        }
        box.addView(videoHudInfo)
        box.addView(videoHudProgress, LinearLayout.LayoutParams(-1, dp(7)).apply {
            topMargin = dp(8); bottomMargin = dp(6)
        })
        box.addView(hint)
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

    // ---------- navegação e vídeo ----------

    private fun openVideo(url: String): Boolean {
        if (!VIDEO_EXT.containsMatchIn(url)) return false
        launchNativePlayer(url, currentUrl)
        return true
    }

    private fun launchNativePlayer(url: String, referer: String) {
        ignoreAutoPlayerUntil = System.currentTimeMillis() + 4000L
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        val intent = Intent(this, PlayerActivity::class.java)
            .setData(Uri.parse(url))
            .putExtra("referer", referer)
            .putExtra("ua", userAgent)
            .putExtra("title", currentTitle.ifBlank { short(referer) })
        if (!cookie.isNullOrBlank()) intent.putExtra("cookie", cookie)
        startActivity(intent)
    }

    private fun enterVideoUi() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cursor.stopAll()
        cursor.visibility = View.GONE
        bar.visibility = View.GONE
        toolbar.visibility = View.GONE
        videoHud.bringToFront()
        showVideoHud("▶ Controle da TV ativo", 0)
    }

    private fun leaveVideoUi() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(hideVideoHud)
        videoHud.visibility = View.GONE
        cursor.visibility = View.VISIBLE
        bar.visibility = View.VISIBLE
    }

    private fun showVideoHud(info: String, permille: Int) {
        videoHudInfo.text = info
        videoHudProgress.progress = permille.coerceIn(0, 1000)
        videoHud.visibility = View.VISIBLE
        videoHud.bringToFront()
        handler.removeCallbacks(hideVideoHud)
        handler.postDelayed(hideVideoHud, 3500)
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

    /** Coleta classes/ids da página para o motor aplicar as regras genéricas (##.classe). */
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

    /** Observa vídeos HTML5, tenta abrir stream no ExoPlayer e esconde controles web na tela cheia. */
    private fun installVideoWatcher() {
        wv.evaluateJavascript(
            "(function(){if(window.__tvbVidInit)return;window.__tvbVidInit=1;" +
                "var st=document.createElement('style');" +
                "st.textContent='video.__tvb_fs{position:fixed!important;inset:0!important;top:0!important;left:0!important;" +
                "width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;" +
                "z-index:2147483647!important;background:#000!important;object-fit:contain!important}" +
                "video::-webkit-media-controls,video::-webkit-media-controls-enclosure{display:none!important}" +
                ":fullscreen .ytp-chrome-top,:fullscreen .ytp-chrome-bottom,:fullscreen .ytp-gradient-top,:fullscreen .ytp-gradient-bottom," +
                ":-webkit-full-screen .ytp-chrome-top,:-webkit-full-screen .ytp-chrome-bottom{opacity:0!important;pointer-events:none!important}';" +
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
        leaveVideoUi()
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('/').ifEmpty { u }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- teclas do controle (intercepta antes da WebView!) ----------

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

        if (video != null || pseudoVideo) {
            if (down && videoKey(code, event.repeatCount)) return true
            if (up && isDpadOrBack(code)) return true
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
                if (down && event.repeatCount == 0) cursor.click()
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (down) wv.scrollBy(0, -dp(360))
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down) wv.scrollBy(0, dp(360))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (down) wv.evaluateJavascript("(function(){var v=window.__tvbFindVid&&window.__tvbFindVid();if(v){v.paused?v.play():v.pause()}})()", null)
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_BOOKMARK -> {
                if (down) showToolbar(openKeyboard = true)
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (down) {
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

    private fun isDpadOrBack(code: Int) = code == KeyEvent.KEYCODE_DPAD_UP ||
        code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_LEFT ||
        code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_CENTER ||
        code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BACK ||
        code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_MEDIA_REWIND ||
        code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD

    /** Controla vídeo HTML5 em tela cheia e atualiza o HUD nativo da TV. */
    private fun videoKey(k: Int, repeat: Int): Boolean {
        val step = if (repeat > 2) 30 else 10
        val actionJs = when (k) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                "if(v.paused){v.play()}else{v.pause()}"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "v.play()"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "v.pause()"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND ->
                "v.currentTime=Math.max(0,(v.currentTime||0)-$step)"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                "v.currentTime=(v.currentTime||0)+$step"
            KeyEvent.KEYCODE_DPAD_UP ->
                "v.playbackRate=Math.min(3,(v.playbackRate||1)+0.25)"
            KeyEvent.KEYCODE_DPAD_DOWN ->
                "v.playbackRate=Math.max(0.5,(v.playbackRate||1)-0.25)"
            KeyEvent.KEYCODE_BACK -> {
                if (video != null) exitVideo?.onCustomViewHidden() else exitPseudoVideo()
                return true
            }
            else -> return false
        }

        val js = "(function(){var v=window.__tvbFindVid?window.__tvbFindVid():document.querySelector('video');" +
            "if(!v)return 'NO_VID';" +
            actionJs + ";" +
            "var d=isFinite(v.duration)?v.duration:0,c=v.currentTime||0,r=v.playbackRate||1;" +
            "return (v.paused?'0':'1')+'|'+Math.floor(c)+'|'+Math.floor(d)+'|'+r.toFixed(2)})()"

        wv.evaluateJavascript(js) { res ->
            val raw = res?.trim('"') ?: ""
            if (raw == "NO_VID" || raw == "null" || raw.isEmpty()) {
                // Fallback para iframe cross-origin: simula toque central no play/pause
                if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    val target = video ?: wv
                    val now = SystemClock.uptimeMillis()
                    val cx = target.width / 2f
                    val cy = target.height / 2f
                    val d = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0)
                    val u = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, cx, cy, 0)
                    target.dispatchTouchEvent(d); target.dispatchTouchEvent(u)
                    d.recycle(); u.recycle()
                }
                showVideoHud("▶ Controle enviado ao player", 0)
                return@evaluateJavascript
            }
            val p = raw.split('|')
            if (p.size == 4) {
                val playing = p[0] == "1"
                val cur = p[1].toLongOrNull() ?: 0L
                val dur = p[2].toLongOrNull() ?: 0L
                val spd = p[3]
                val fmt = { s: Long ->
                    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
                    if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
                }
                val timeStr = if (dur > 0) "${fmt(cur)} / ${fmt(dur)}" else fmt(cur)
                val pct = if (dur > 0) ((cur * 1000L) / dur).toInt() else 0
                showVideoHud("${if (playing) "▶ Reproduzindo" else "⏸ Pausado"}    $timeStr    ${spd}x", pct)
            }
        }
        return true
    }

    override fun onPause() {
        super.onPause()
        cursor.stopAll()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        cursor.stopAll()
        wv.destroy()
    }
}