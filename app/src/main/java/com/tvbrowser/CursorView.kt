package com.tvbrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import org.json.JSONArray
import kotlin.math.abs

/**
 * Cursor de TV: as setas movem um ponteiro que salta para o elemento clicável
 * mais próximo naquela direção; quando não há nada adiante, rola a página.
 * No topo da página, apertar UP abre a barra de endereço.
 */
class CursorView(ctx: Context) : View(ctx) {
    companion object {
        const val UP = 0; const val DOWN = 1; const val LEFT = 2; const val RIGHT = 3
        private const val STEP = 260f
    }

    var web: WebView? = null
    var onTopEdge: (() -> Unit)? = null
    private var cx = 0f; private var cy = 0f
    private var pts = FloatArray(0)   // pares x,y em px de view
    private var lastEnum = 0L
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f; color = -0x1  // branco
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3DDC84.toInt() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (cx == 0f && cy == 0f && w > 0) { cx = w / 2f; cy = h / 2f }
    }

    override fun onDraw(c: Canvas) {
        c.drawCircle(cx, cy, 16f, ring)
        c.drawCircle(cx, cy, 4f, dot)
    }

    fun move(dir: Int): Boolean {
        if (pts.size < 2) {
            val now = SystemClock.uptimeMillis()
            if (lastEnum == 0L || now - lastEnum < 700) { refresh(); return true }
        }
        var best = Float.MAX_VALUE; var bx = -1f; var by = -1f
        var i = 0
        while (i < pts.size) {
            val x = pts[i]; val y = pts[i + 1]; i += 2
            val dx = x - cx; val dy = y - cy
            val fwd = when (dir) { RIGHT -> dx; LEFT -> -dx; DOWN -> dy; else -> -dy }
            val side = if (dir == LEFT || dir == RIGHT) dy else dx
            if (fwd < 12f || abs(side) > fwd * 1.4f) continue   // fora do cone
            val score = fwd + 2f * abs(side)
            if (score < best) { best = score; bx = x; by = y }
        }
        if (bx >= 0) { cx = bx; cy = by; invalidate(); return true }
        if (dir == UP && (web?.scrollY ?: 0) <= 0) {
            onTopEdge?.invoke()
            return true
        }
        // nada adiante: rola a página e re-enumera
        when (dir) {
            DOWN -> web?.scrollBy(0, STEP.toInt())
            UP -> web?.scrollBy(0, -STEP.toInt())
            RIGHT -> web?.scrollBy(STEP.toInt(), 0)
            LEFT -> web?.scrollBy(-STEP.toInt(), 0)
        }
        postDelayed({ refresh() }, 350)
        return true
    }

    fun click() {
        val w = web ?: return
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cx, cy, 0)
        w.dispatchTouchEvent(down); w.dispatchTouchEvent(up)
        down.recycle(); up.recycle()
    }

    /** Enumera centros dos elementos clicáveis visíveis. */
    fun refresh() {
        val w = web ?: return
        lastEnum = SystemClock.uptimeMillis()
        val d = resources.displayMetrics.density
        w.evaluateJavascript(
            "(function(){var o=[],e=document.querySelectorAll('a,button,input,select,textarea,video,[onclick],[role=button],[role=link]');" +
            "for(var i=0;i<e.length&&i<400;i++){var r=e[i].getBoundingClientRect();" +
            "if(r.width>2&&r.height>2&&r.bottom>0&&r.top<innerHeight&&r.right>0&&r.left<innerWidth)" +
            "o.push([r.left+r.width/2,r.top+r.height/2])}return o})()"
        ) { r ->
            try {
                val arr = JSONArray(r)
                val out = FloatArray(arr.length() * 2)
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONArray(i)
                    out[i * 2] = (p.getDouble(0) * d).toFloat()
                    out[i * 2 + 1] = (p.getDouble(1) * d).toFloat()
                }
                pts = out
            } catch (t: Throwable) { }
        }
    }
}
