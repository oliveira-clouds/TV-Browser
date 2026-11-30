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
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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

private val VIDEO_EXT = Regex("\\.(mp4|m3u8|webm|mkv|mpd|avi|mov|ts|m4v)([?#].*)?$", RegexOption.IGNORE_CASE)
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
    private var video: View? = null
    private var exitVideo: WebChromeClient.CustomViewCallback? = null
    private var pseudoVideo = false
    private var lastBack = 0L
    @Volatile private var currentUrl = ""
    private var currentTitle = ""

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
            runOnUiThread { showToolbar() }
        }

        @JavascriptInterface
        fun onVideoPlay() {
            runOnUiThread {
                if (video == null) {
                    pseudoVideo = true
                    bar.visibility = View.GONE
                    toolbar.visibility = View.GONE
                    cursor.visibility = View.GONE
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
        wv.setBackgroundColor(Color.BLACK)
        wv.addJavascriptInterface(WebBridge(), "TVB")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url.toString()
                if (r.isForMainFrame) {
                    currentUrl = u
                    return null
                }
                val source = r.requestHeaders?.get("Referer") ?: currentUrl.ifEmpty { u }
                return if (Adblock.check(u, source, Adblock.typeOf(u)))
                    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                else null
            }

            override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean = openVideo(url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                openVideo(r.url.toString())

            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                currentUrl = url
                currentTitle = ""
                pseudoVideo = false
                updateBarAndStar()
                applyCosmetics(url)
            }

            override fun onPageFinished(v: WebView, url: String) {
                currentTitle = v.title ?: ""
                updateBarAndStar()
                cursor.refresh()
                probeGeneric(url)
                installVideoWatcher()
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (video != null) { cb.onCustomViewHidden(); return }
                pseudoVideo = false
                video = view; exitVideo = cb
                wv.visibility = View.GONE; cursor.visibility = View.GONE
                bar.visibility = View.GONE; toolbar.visibility = View.GONE
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
            }

            override fun onHideCustomView() {
                video?.let { root.removeView(it) }
                video = null; exitVideo = null
                wv.visibility = View.VISIBLE; cursor.visibility = View.VISIBLE
                bar.visibility = View.VISIBLE
                cursor.refresh()
            }
        }

        cursor.web = wv
        cursor.onTopEdge = { showToolbar() }

        bar = TextView(this).apply {
            setTextColor(Color.WHITE)
            background = pillBg(0xAA10182A.toInt(), 0x55FFFFFF)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { showToolbar() }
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

        val btnHome = navBtn("⌂") {
            hideToolbar()
            wv.loadUrl(HOME_URL)
        }
        val btnBack = navBtn("←") {
            hideToolbar()
            if (wv.canGoBack()) wv.goBack()
        }

        input = EditText(this).apply {
            setSingleLine(true)
            hint = "Digite o endereço ou pesquise..."
            setHintTextColor(0xFF8892A6.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            setSelectAllOnFocus(true)
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = pillBg(0xFF0B1120.toInt(), 0x663DDC84)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnFocusChangeListener { v, has ->
                v.background = pillBg(0xFF0B1120.toInt(), if (has) 0xFF3DDC84.toInt() else 0x44FFFFFF)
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
        box.addView(btnHome, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
        box.addView(btnBack, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = gap })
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
        bar.text = if (isHome) "TV Browser  •  ↑ ou clique para URL" else "${if (isFav) "★ " else ""}${short(u)}"
        if (::favBtn.isInitialized) {
            favBtn.text = if (isFav) "★" else "☆"
            favBtn.setTextColor(if (isFav) 0xFFFFD54F.toInt() else Color.WHITE)
        }
    }

    // ---------- navegação e vídeo ----------

    private fun openVideo(url: String): Boolean {
        if (!VIDEO_EXT.containsMatchIn(url)) return false
        startActivity(Intent(this, PlayerActivity::class.java).setData(Uri.parse(url)))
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

    /** Detecta reprodução de <video> na página e coloca em tela cheia automaticamente. */
    private fun installVideoWatcher() {
        wv.evaluateJavascript(
            "(function(){if(window.__tvbVidInit)return;window.__tvbVidInit=1;" +
                "var st=document.createElement('style');" +
                "st.textContent='video.__tvb_fs{position:fixed!important;inset:0!important;top:0!important;left:0!important;" +
                "width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;" +
                "z-index:2147483647!important;background:#000!important;object-fit:contain!important}';" +
                "(document.head||document.documentElement).appendChild(st);" +
                "window.__tvbExitFs=function(){document.querySelectorAll('video.__tvb_fs').forEach(function(v){v.classList.remove('__tvb_fs')})};" +
                "function goFs(v){if(!v||v.tagName!=='VIDEO'||v.dataset.tvbFs)return;" +
                "if(v.videoWidth<200||v.videoHeight<120)return;" +
                "if(v.muted&&!v.controls&&v.duration>0&&v.duration<15)return;" +
                "if(document.fullscreenElement||document.webkitFullscreenElement)return;" +
                "v.dataset.tvbFs='1';" +
                "try{var p=v.requestFullscreen?v.requestFullscreen():(v.webkitRequestFullscreen?v.webkitRequestFullscreen():null);" +
                "if(p&&p.catch){p.catch(function(){v.classList.add('__tvb_fs');if(window.TVB)TVB.onVideoPlay()})}" +
                "else if(!document.fullscreenElement&&!document.webkitFullscreenElement){v.classList.add('__tvb_fs');if(window.TVB)TVB.onVideoPlay()}}" +
                "catch(e){v.classList.add('__tvb_fs');if(window.TVB)TVB.onVideoPlay()}}" +
                "document.addEventListener('playing',function(e){goFs(e.target)},true);" +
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

    private fun showToolbar() {
        updateBarAndStar()
        toolbar.visibility = View.VISIBLE
        bar.visibility = View.GONE
        val u = wv.url
        input.setText(if (u == null || u.startsWith("file:")) "" else u)
        input.requestFocus()
        input.selectAll()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        input.post { imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun hideToolbar() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        toolbar.visibility = View.GONE
        if (video == null && !pseudoVideo) bar.visibility = View.VISIBLE
        input.clearFocus()
        cursor.refresh()
    }

    private fun exitPseudoVideo() {
        pseudoVideo = false
        wv.evaluateJavascript("window.__tvbExitFs&&window.__tvbExitFs()", null)
        bar.visibility = View.VISIBLE
        cursor.visibility = View.VISIBLE
        cursor.refresh()
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('/').ifEmpty { u }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- teclas do controle ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && toolbar.visibility == View.VISIBLE) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH -> {
                    hideToolbar()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (video != null || pseudoVideo) return videoKey(keyCode)
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (toolbar.visibility == View.VISIBLE) { hideToolbar(); return true }
                if (wv.canGoBack()) { wv.goBack(); return true }
                val now = System.currentTimeMillis()
                if (now - lastBack < 2000) finish()
                else { lastBack = now; Toast.makeText(this, "Pressione BACK de novo para sair", Toast.LENGTH_SHORT).show() }
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_BOOKMARK -> {
                if (toolbar.visibility == View.VISIBLE) hideToolbar() else showToolbar()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { cursor.click(); return true }
            KeyEvent.KEYCODE_DPAD_UP -> return cursor.move(CursorView.UP)
            KeyEvent.KEYCODE_DPAD_DOWN -> return cursor.move(CursorView.DOWN)
            KeyEvent.KEYCODE_DPAD_LEFT -> return cursor.move(CursorView.LEFT)
            KeyEvent.KEYCODE_DPAD_RIGHT -> return cursor.move(CursorView.RIGHT)
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Vídeo em tela cheia (HTML5 do WebView): OK pausa, setas buscam/velocidade. */
    private fun videoKey(k: Int): Boolean {
        val js = when (k) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE ->
                "(function(){var v=document.querySelector('video');if(v){v.paused?v.play():v.pause()}})()"
            KeyEvent.KEYCODE_DPAD_LEFT ->
                "(function(){var v=document.querySelector('video');if(v)v.currentTime-=10})()"
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                "(function(){var v=document.querySelector('video');if(v)v.currentTime+=10})()"
            KeyEvent.KEYCODE_DPAD_UP ->
                "(function(){var v=document.querySelector('video');if(v)v.playbackRate=Math.min(3,v.playbackRate+.25)})()"
            KeyEvent.KEYCODE_DPAD_DOWN ->
                "(function(){var v=document.querySelector('video');if(v)v.playbackRate=Math.max(.5,v.playbackRate-.25)})()"
            KeyEvent.KEYCODE_BACK -> {
                if (video != null) exitVideo?.onCustomViewHidden() else exitPseudoVideo()
                return true
            }
            else -> return false
        }
        wv.evaluateJavascript(js, null)
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        wv.destroy()
    }
}
