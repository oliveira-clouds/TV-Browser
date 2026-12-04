package com.tvbrowser

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

/**
 * Teclado virtual compacto e leve para Android TV:
 * - Visual escuro translúcido com foco ciano e botão azul de confirmação (→)
 * - Alternância de maiúsculas (⇧) e símbolos/atalhos web (?123)
 */
class TvKeyboardView(ctx: Context) : LinearLayout(ctx) {

    var onChar: ((String) -> Unit)? = null
    var onBackspace: (() -> Unit)? = null
    var onMoveCursor: ((Int) -> Unit)? = null
    var onSubmit: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null

    private var shift = false
    private var symbols = false
    private var defaultFocusBtn: Button? = null

    private data class KeySpec(
        val label: String,
        val value: String = label,
        val weight: Float = 1f,
        val kind: Int = KIND_CHAR
    )

    companion object {
        private const val KIND_CHAR = 0
        private const val KIND_SHIFT = 1
        private const val KIND_BACKSPACE = 2
        private const val KIND_SYMBOLS = 3
        private const val KIND_LEFT = 4
        private const val KIND_RIGHT = 5
        private const val KIND_SPACE = 6
        private const val KIND_SUBMIT = 7
        private const val KIND_CLOSE = 8
    }

    init {
        orientation = VERTICAL
        isClickable = true
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = panelBg()
        elevation = dp(12).toFloat()
        renderKeys()
    }

    fun resetAndFocus() {
        if (symbols) {
            symbols = false
            shift = false
            renderKeys()
        }
        post { (defaultFocusBtn ?: getChildAt(0))?.requestFocus() }
    }

    private fun renderKeys() {
        removeAllViews()
        defaultFocusBtn = null

        val rows: List<List<KeySpec>> = if (symbols) {
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeySpec(it) },
                listOf("@", "#", "/", ":", ";", "?", "!", "-", "_", "=").map { KeySpec(it) },
                listOf("+", "&", "(", ")", "'", "\"", "á", "é", "ã", "ç").map { KeySpec(it) },
                listOf(
                    KeySpec("ABC", weight = 1.2f, kind = KIND_SYMBOLS),
                    KeySpec(".com", ".com", weight = 1.4f),
                    KeySpec(".br", ".br", weight = 1.1f),
                    KeySpec("https://", "https://", weight = 1.8f),
                    KeySpec(",", ","),
                    KeySpec(".", "."),
                    KeySpec("⌫", weight = 1.2f, kind = KIND_BACKSPACE)
                ),
                listOf(
                    KeySpec("✕", weight = 1.2f, kind = KIND_CLOSE),
                    KeySpec("<", weight = 1.0f, kind = KIND_LEFT),
                    KeySpec("␣", " ", weight = 3.6f, kind = KIND_SPACE),
                    KeySpec(">", weight = 1.0f, kind = KIND_RIGHT),
                    KeySpec("→", weight = 1.8f, kind = KIND_SUBMIT)
                )
            )
        } else {
            val c = { s: String -> if (shift) s.uppercase() else s }
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeySpec(it) },
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { KeySpec(c(it)) },
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ç").map { KeySpec(c(it)) },
                listOf(
                    KeySpec(if (shift) "⬆" else "⇧", weight = 1.15f, kind = KIND_SHIFT),
                    KeySpec(c("z")),
                    KeySpec(c("x")),
                    KeySpec(c("c")),
                    KeySpec(c("v")),
                    KeySpec(c("b")),
                    KeySpec(c("n")),
                    KeySpec(c("m")),
                    KeySpec(".", "."),
                    KeySpec("⌫", weight = 1.25f, kind = KIND_BACKSPACE)
                ),
                listOf(
                    KeySpec("?123", weight = 1.3f, kind = KIND_SYMBOLS),
                    KeySpec("<", weight = 1.0f, kind = KIND_LEFT),
                    KeySpec("␣", " ", weight = 3.5f, kind = KIND_SPACE),
                    KeySpec(">", weight = 1.0f, kind = KIND_RIGHT),
                    KeySpec("→", weight = 1.8f, kind = KIND_SUBMIT)
                )
            )
        }

        val rowGap = dp(5)
        val keyGap = dp(4)

        rows.forEachIndexed { rIdx, rowKeys ->
            val rowView = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            rowKeys.forEachIndexed { kIdx, spec ->
                val btn = buildKeyButton(spec)
                if (rIdx == 2 && kIdx == 4) {
                    defaultFocusBtn = btn
                }
                val lp = LayoutParams(0, dp(38), spec.weight)
                if (kIdx < rowKeys.lastIndex) lp.rightMargin = keyGap
                rowView.addView(btn, lp)
            }
            val rowLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            if (rIdx < rows.lastIndex) rowLp.bottomMargin = rowGap
            addView(rowView, rowLp)
        }
    }

    private fun buildKeyButton(spec: KeySpec): Button = Button(context).apply {
        text = spec.label
        isAllCaps = false
        setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            if (spec.value.length > 2) 11.5f else 14f
        )
        setTextColor(Color.WHITE)
        isFocusable = true
        isFocusableInTouchMode = false
        setPadding(dp(2), 0, dp(2), 0)
        minWidth = 0; minimumWidth = 0
        minHeight = 0; minimumHeight = 0
        gravity = Gravity.CENTER
        background = keyBg(spec.kind, focused = false)

        setOnFocusChangeListener { v, has ->
            v.background = keyBg(spec.kind, focused = has)
        }

        setOnClickListener {
            when (spec.kind) {
                KIND_CHAR -> {
                    onChar?.invoke(spec.value)
                    if (shift) {
                        shift = false
                        renderKeys()
                        post { defaultFocusBtn?.requestFocus() }
                    }
                }
                KIND_SPACE -> onChar?.invoke(" ")
                KIND_BACKSPACE -> onBackspace?.invoke()
                KIND_LEFT -> onMoveCursor?.invoke(-1)
                KIND_RIGHT -> onMoveCursor?.invoke(1)
                KIND_SUBMIT -> onSubmit?.invoke()
                KIND_CLOSE -> onClose?.invoke()
                KIND_SHIFT -> {
                    shift = !shift
                    renderKeys()
                    post { defaultFocusBtn?.requestFocus() }
                }
                KIND_SYMBOLS -> {
                    symbols = !symbols
                    renderKeys()
                    post { (getChildAt(0) as? LinearLayout)?.getChildAt(0)?.requestFocus() }
                }
            }
        }
    }

    private fun panelBg() = GradientDrawable().apply {
        setColor(0xF20A1326.toInt())
        cornerRadius = dp(16).toFloat()
        setStroke(dp(1), 0x5538BDF8)
    }

    private fun keyBg(kind: Int, focused: Boolean): GradientDrawable {
        if (kind == KIND_SUBMIT) {
            return GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    if (focused) 0xFF38BDF8.toInt() else 0xFF2563EB.toInt(),
                    if (focused) 0xFF0EA5E9.toInt() else 0xFF0284C7.toInt()
                )
            ).apply {
                cornerRadius = dp(8).toFloat()
                setStroke(dp(if (focused) 2 else 1), if (focused) Color.WHITE else 0x667DD3FC)
            }
        }
        val fill = when {
            focused -> 0xFF1F3D73.toInt()
            kind == KIND_SHIFT && shift -> 0xFF1D4ED8.toInt()
            kind != KIND_CHAR && kind != KIND_SPACE -> 0xFF13203B.toInt()
            else -> 0xFF19294A.toInt()
        }
        val stroke = if (focused) 0xFF22D3EE.toInt() else 0x26FFFFFF
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(8).toFloat()
            setStroke(dp(if (focused) 2 else 1), stroke)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}