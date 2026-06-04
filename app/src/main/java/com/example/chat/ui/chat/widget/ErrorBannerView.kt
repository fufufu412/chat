package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.core.error.ErrorSeverity
import com.example.chat.core.error.UiError
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind

/**
 * 错误横幅 — 莫兰迪色系 + 入场/出场/替换动效
 *
 * 用法：layout 中放置后调用 show(error) / dismiss()
 */
class ErrorBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : LinearLayout(context, attrs, defStyle) {

    private val sideBar: View
    private val iconView: ImageView
    private val messageView: TextView
    private val closeBtn: TextView
    private val actionsContainer: LinearLayout
    private val detailToggle: TextView
    private val detailContent: TextView
    private val detailContainer: LinearLayout

    private var currentError: UiError? = null
    private var onAction: ((UiErrorAction) -> Unit)? = null

    init {
        orientation = VERTICAL
        visibility = GONE
        alpha = 0f

        val bg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(context, R.color.surface_variant))
            setStroke(dp(1), ContextCompat.getColor(context, R.color.divider))
            cornerRadius = dp(10).toFloat()
        }
        background = bg

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        sideBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(8)
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.error))
        }
        iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
        }
        messageView = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 2
        }
        closeBtn = TextView(context).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { dismiss() }
        }
        topRow.addView(sideBar)
        topRow.addView(iconView)
        topRow.addView(messageView)
        topRow.addView(closeBtn)

        actionsContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(20), 0, dp(12), dp(8))
        }

        detailToggle = TextView(context).apply {
            text = "技术详情 ▾"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(20), dp(4), dp(12), dp(4))
            setOnClickListener { toggleDetail() }
        }
        detailContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20), 0, dp(12), dp(8))
            visibility = GONE
        }
        detailContent = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        detailContainer.addView(detailContent)

        addView(topRow)
        addView(actionsContainer)
        addView(detailToggle)
        addView(detailContainer)
    }

    fun show(error: UiError, onAction: (UiErrorAction) -> Unit) {
        this.onAction = onAction
        bind(error)
        if (visibility != VISIBLE) {
            animateEntry()
        } else if (currentError?.code == error.code) {
            crossfadeTo(error)
        } else {
            animateExit { animateEntry() }
        }
        currentError = error
    }

    fun dismiss() {
        animateExit { visibility = GONE }
        currentError = null
    }

    private fun bind(error: UiError) {
        messageView.text = error.userMessage
        val color = when (error.severity) {
            ErrorSeverity.INFO -> ContextCompat.getColor(context, R.color.primary_light)
            ErrorSeverity.WARNING -> ContextCompat.getColor(context, R.color.warning)
            ErrorSeverity.ERROR -> ContextCompat.getColor(context, R.color.error)
            ErrorSeverity.CRITICAL -> ContextCompat.getColor(context, R.color.morandi_dusty_rose_dark)
        }
        sideBar.setBackgroundColor(color)
        iconView.setColorFilter(color)
        iconView.setImageResource(
            if (error.severity == ErrorSeverity.INFO) R.drawable.ic_info
            else R.drawable.ic_status_error
        )

        actionsContainer.removeAllViews()
        error.actions.forEach { addActionBtn(it) }
        if (error.actions.none { it.kind == UiErrorActionKind.DISMISS }) {
            addActionBtn(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
        }

        detailContent.text = buildString {
            error.technicalDetail?.let { appendLine(it) }
            error.causeChain.forEach { appendLine(it) }
        }.trim()
        detailToggle.visibility = if (detailContent.text.isNullOrBlank()) GONE else VISIBLE
        detailContainer.visibility = GONE
    }

    private fun addActionBtn(action: UiErrorAction) {
        val btn = TextView(context).apply {
            text = action.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.morandi_btn_primary))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setStroke(dp(1), ContextCompat.getColor(context, R.color.morandi_btn_primary))
                cornerRadius = dp(10).toFloat()
                setColor(Color.TRANSPARENT)
            }
            setOnClickListener { onAction?.invoke(action) }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
        actionsContainer.addView(btn, lp)
    }

    private fun toggleDetail() {
        if (detailContainer.visibility == VISIBLE) {
            detailContainer.visibility = GONE
            detailToggle.text = "技术详情 ▾"
        } else {
            detailContainer.visibility = VISIBLE
            detailToggle.text = "技术详情 ▴"
        }
    }

    private fun animateEntry() {
        visibility = VISIBLE
        translationY = -dp(16).toFloat()
        alpha = 0f
        animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(250)
            .start()
    }

    private fun animateExit(onEnd: () -> Unit = {}) {
        animate()
            .translationY(-dp(16).toFloat())
            .alpha(0f)
            .setDuration(200)
            .withEndAction(onEnd)
            .start()
    }

    private fun crossfadeTo(error: UiError) {
        animate().alpha(0f).setDuration(100).withEndAction {
            bind(error)
            animate().alpha(1f).setDuration(100).start()
        }.start()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
