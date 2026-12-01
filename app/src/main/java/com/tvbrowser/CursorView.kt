package com.tvbrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView

/**
 * Cursor de mouse virtual a 60fps para controle remoto de TV:
 * - Toque curto na seta: passo preciso.
 * - Segurar a seta: movimento contínuo com aceleração suave.
 * - Nas bordas da tela: rola a página automaticamente.
 * - No topo (scrollY == 0 e y == 0), apertar UP novamente abre a barra de URL.
 */
class CursorView(ctx: Context) : View(ctx) {
    companion object {
        const val UP = 0
        const val DOWN = 1
        const val LEFT = 2
        const val RIGHT = 3
    }

    var web: WebView? = null
    var onTopEdge: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var cx = 0f
    private var cy = 0f
    private var cursorVisible = true

    private var upHeld = false
    private var downHeld = false
    private var leftHeld = false
    private var rightHeld = false
    private var holdStartMs = 0L
    private var lastFrameMs = 0L
    private var running = false

    private val arrow = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
    }

    init {
        buildArrowPath()
    }

    private fun dp(v: Float) = v * density

    private fun buildArrowPath() {
        val s = density
        arrow.reset()
        arrow.moveTo(0f, 0f)
        arrow.lineTo(0f, 22f * s)
        arrow.lineTo(5.5f * s, 17f * s)
        arrow.lineTo(10f * s, 25f * s)
        arrow.lineTo(13f * s, 23.5f * s)
        arrow.lineTo(8.5f * s, 15.5f * s)
        arrow.lineTo(15.5f * s, 15.5f * s)
        arrow.close()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (cx == 0f && cy == 0f && w > 0 && h > 0) {
            cx = w / 2f
            cy = h / 2f
        } else if (w > 0 && h > 0) {
            cx = cx.coerceIn(0f, w.toFloat())
            cy = cy.coerceIn(0f, h.toFloat())
        }
    }

    override fun onDraw(c: Canvas) {
        if (!cursorVisible || width == 0 || height == 0) return
        c.save()
        c.translate(cx, cy)
        c.drawPath(arrow, fill)
        c.drawPath(arrow, stroke)
        c.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && cursorVisible) {
            cursorVisible = false
            stopAll()
            invalidate()
        }
        return false
    }

    fun startMove(dir: Int) {
        if (!cursorVisible) {
            cursorVisible = true
            invalidate()
        }

        // Já encostado no topo com scroll zerado: novo toque em UP abre a barra
        if (dir == UP && cy <= dp(4f) && (web?.scrollY ?: 0) <= 0) {
            stopAll()
            onTopEdge?.invoke()
            return
        }

        val wasHeld = anyHeld()
        when (dir) {
            UP -> upHeld = true
            DOWN -> downHeld = true
            LEFT -> leftHeld = true
            RIGHT -> rightHeld = true
        }

        if (!wasHeld) {
            val now = SystemClock.uptimeMillis()
            holdStartMs = now
            lastFrameMs = now
            step(dir, dp(7f)) // resposta instantânea para cliques curtos
        }

        if (!running) {
            running = true
            postOnAnimation(tick)
        }
    }

    fun stopMove(dir: Int) {
        when (dir) {
            UP -> upHeld = false
            DOWN -> downHeld = false
            LEFT -> leftHeld = false
            RIGHT -> rightHeld = false
        }
        if (!anyHeld()) running = false
    }

    fun stopAll() {
        upHeld = false
        downHeld = false
        leftHeld = false
        rightHeld = false
        running = false
    }

    private fun anyHeld() = upHeld || downHeld || leftHeld || rightHeld

    private val tick = object : Runnable {
        override fun run() {
            if (!running || !anyHeld()) {
                running = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(1L, 50L)) / 1000f
            lastFrameMs = now

            val heldSec = ((now - holdStartMs) / 1000f).coerceAtLeast(0f)
            // Começa suave (~240 dp/s) e acelera progressivamente até ~1150 dp/s
            val t = ((heldSec - 0.12f) / 0.75f).coerceIn(0f, 1f)
            val speedDp = 240f + t * t * 910f
            val dist = dp(speedDp) * dt

            var dx = 0f
            var dy = 0f
            if (leftHeld) dx -= dist
            if (rightHeld) dx += dist
            if (upHeld) dy -= dist
            if (downHeld) dy += dist

            moveBy(dx, dy)
            postOnAnimation(this)
        }
    }

    private fun step(dir: Int, px: Float) {
        when (dir) {
            UP -> moveBy(0f, -px)
            DOWN -> moveBy(0f, px)
            LEFT -> moveBy(-px, 0f)
            RIGHT -> moveBy(px, 0f)
        }
    }

    private fun moveBy(dx: Float, dy: Float) {
        if (width <= 0 || height <= 0) return
        val edge = dp(36f)
        val w = web

        val nx = (cx + dx).coerceIn(0f, (width - 1).toFloat())
        val ny = (cy + dy).coerceIn(0f, (height - 1).toFloat())

        // Auto-scroll suave quando o cursor empurra as bordas
        if (w != null) {
            var sx = 0
            var sy = 0
            if (dy > 0 && ny >= height - edge) sy = dy.toInt().coerceAtLeast(dp(4f).toInt())
            else if (dy < 0 && ny <= edge && w.scrollY > 0) sy = dy.toInt().coerceAtMost(-dp(4f).toInt())
            if (dx > 0 && nx >= width - edge) sx = dx.toInt().coerceAtLeast(dp(4f).toInt())
            else if (dx < 0 && nx <= edge && w.scrollX > 0) sx = dx.toInt().coerceAtMost(-dp(4f).toInt())
            if (sx != 0 || sy != 0) w.scrollBy(sx, sy)
        }

        if (nx != cx || ny != cy) {
            cx = nx
            cy = ny
            dispatchHover()
            invalidate()
        }
    }

    private fun dispatchHover() {
        val w = web ?: return
        val now = SystemClock.uptimeMillis()
        val hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, cx, cy, 0)
        runCatching { w.dispatchGenericMotionEvent(hover) }
        hover.recycle()
    }

    fun click() {
        if (!cursorVisible) {
            cursorVisible = true
            invalidate()
        }
        val w = web ?: return
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cx, cy, 0)
        val up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, cx, cy, 0)
        w.dispatchTouchEvent(down)
        w.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }
}