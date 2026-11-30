package com.tvbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream

private val VIDEO_EXT = Regex("\\.(mp4|m3u8|webm|mkv|mpd|avi|mov|ts|m4v)([?#].*)?$", RegexOption.IGNORE_CASE)

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var wv: WebView
    private lateinit var cursor: CursorView
    private lateinit var bar: TextView
    private lateinit var input: EditText
    private var video: View? = null
    private var exitVideo: WebChromeClient.CustomViewCallback? = null
    private var lastBack = 0L
    @Volatile private var currentUrl = ""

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
                bar.text = short(url)
                applyCosmetics(url)
            }

            override fun onPageFinished(v: WebView, url: String) {
                cursor.refresh()
                probeGeneric(url)
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (video != null) { cb.onCustomViewHidden(); return }
                video = view; exitVideo = cb
                wv.visibility = View.GONE; cursor.visibility = View.GONE; bar.visibility = View.GONE
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
            }

            override fun onHideCustomView() {
                video?.let { root.removeView(it) }
                video = null; exitVideo = null
                wv.visibility = View.VISIBLE; cursor.visibility = View.VISIBLE; bar.visibility = View.VISIBLE
                cursor.refresh()
            }
        }

        cursor.web = wv

        bar = TextView(this)
        bar.setTextColor(Color.WHITE)
        bar.setBackgroundColor(0x88000000.toInt())
        bar.setPadding(dp(12), dp(6), dp(12), dp(6))
        bar.textSize = 13f

        input = EditText(this)
        input.setSingleLine(true)
        input.hint = "Buscar ou digitar endereço"
        input.imeOptions = EditorInfo.IME_ACTION_GO
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        input.visibility = View.GONE
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) { go(input.text.toString()); true } else false
        }

        root.addView(wv, FrameLayout.LayoutParams(-1, -1))
        root.addView(cursor, FrameLayout.LayoutParams(-1, -1))
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.LEFT; setMargins(dp(10), dp(10), dp(10), 0)
        })
        root.addView(input, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), dp(8), dp(8), 0) })
        setContentView(root)

        wv.loadUrl("file:///android_asset/home.html")
        Adblock.start(this)
    }

    // ---------- navegação ----------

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

    private fun go(q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        val url = if (t.contains('.') && !t.contains(' '))
            (if (t.startsWith("http")) t else "https://$t")
        else "https://www.google.com/search?q=${Uri.encode(t)}"
        hideAddress()
        wv.loadUrl(url)
    }

    private fun showAddress() {
        input.visibility = View.VISIBLE
        input.setText(if (wv.url?.startsWith("file:") != false) "" else wv.url)
        input.requestFocus()
    }

    private fun hideAddress() {
        input.visibility = View.GONE
        input.clearFocus()
        cursor.refresh()
    }

    private fun short(u: String) = u.substringAfter("://").substringBefore('/').ifEmpty { u }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- teclas do controle ----------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (video != null) return videoKey(keyCode)
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (input.visibility == View.VISIBLE) { hideAddress(); return true }
                if (wv.canGoBack()) { wv.goBack(); return true }
                val now = System.currentTimeMillis()
                if (now - lastBack < 2000) finish()
                else { lastBack = now; Toast.makeText(this, "Pressione BACK de novo para sair", Toast.LENGTH_SHORT).show() }
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH -> {
                if (input.visibility == View.VISIBLE) hideAddress() else showAddress()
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
            KeyEvent.KEYCODE_BACK -> { exitVideo?.onCustomViewHidden(); return true }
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
