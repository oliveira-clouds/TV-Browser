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
 * Cursor de mouse virtual a 60fps para controle remoto de TV.
 * Converte coordenadas de tela para a View alvo (barra do topo, WebView ou player em tela cheia).
 */
class CursorView(ctx: Context) : View(ctx) {
    companion object {
        const val UP = 0
        const val DOWN = 1
        const val LEFT = 2
        const val RIGHT = 3
    }

    var web: WebView? = null
    var topBar: View? = null
    var targetView: View? = null
    var onTopEdge: (() -> Unit)? = null
    var onBeforeWebClick: (() -> Unit)? = null
    var onAfterWebClick: (() -> Unit)? = null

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

    private val myLoc = IntArray(2)
    private val targetLoc = IntArray(2)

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

    private fun activeTarget(): View? = targetView ?: web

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
            cx = cx.coerceIn(0f, (w - 1).toFloat())
            cy = cy.coerceIn(0f, (h - 1).toFloat())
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

        if (dir == UP && cy <= dp(4f) && targetView == null && (web?.scrollY ?: 0) <= 0) {
            onTopEdge?.let { cb ->
                stopAll()
                cb.invoke()
                return
            }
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
            step(dir, dp(7f))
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
        val w = if (targetView == null) web else null

        val nx = (cx + dx).coerceIn(0f, (width - 1).toFloat())
        val ny = (cy + dy).coerceIn(0f, (height - 1).toFloat())

        if (w != null && w.visibility == VISIBLE) {
            getLocationOnScreen(myLoc)
            w.getLocationOnScreen(targetLoc)
            val webTop = (targetLoc[1] - myLoc[1]).toFloat().coerceAtLeast(0f)

            var sx = 0
            var sy = 0
            if (dy > 0 && ny >= height - edge) sy = dy.toInt().coerceAtLeast(dp(4f).toInt())
            else if (dy < 0 && ny >= webTop && ny <= webTop + edge && w.scrollY > 0) sy = dy.toInt().coerceAtMost(-dp(4f).toInt())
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

    private fun localCoordsFor(target: View): Pair<Float, Float>? {
        if (target.visibility != VISIBLE || target.width <= 0 || target.height <= 0) return null
        getLocationOnScreen(myLoc)
        target.getLocationOnScreen(targetLoc)
        val lx = cx + myLoc[0] - targetLoc[0]
        val ly = cy + myLoc[1] - targetLoc[1]
        if (lx < 0f || ly < 0f || lx >= target.width || ly >= target.height) return null
        return lx to ly
    }

    private fun dispatchHover() {
        val bar = if (targetView == null) topBar else null
        if (bar != null) {
            val barPos = localCoordsFor(bar)
            if (barPos != null) {
                val now = SystemClock.uptimeMillis()
                val hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, barPos.first, barPos.second, 0)
                runCatching { bar.dispatchGenericMotionEvent(hover) }
                hover.recycle()
                return
            }
        }

        val target = activeTarget() ?: return
        val pos = localCoordsFor(target) ?: return
        val now = SystemClock.uptimeMillis()
        val hover = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, pos.first, pos.second, 0)
        runCatching { target.dispatchGenericMotionEvent(hover) }
        hover.recycle()
    }

    fun click() {
        if (!cursorVisible) {
            cursorVisible = true
            invalidate()
        }

        val bar = if (targetView == null) topBar else null
        if (bar != null) {
            val barPos = localCoordsFor(bar)
            if (barPos != null) {
                val now = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, barPos.first, barPos.second, 0)
                val up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, barPos.first, barPos.second, 0)
                bar.dispatchTouchEvent(down)
                bar.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
                return
            }
        }

        if (targetView == null) onBeforeWebClick?.invoke()

        val target = activeTarget() ?: return
        val pos = localCoordsFor(target) ?: return
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, pos.first, pos.second, 0)
        val up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, pos.first, pos.second, 0)
        target.dispatchTouchEvent(down)
        target.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()

        if (targetView == null) onAfterWebClick?.invoke()
    }
}