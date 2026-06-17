package com.example.chat.ui.chat.widget

import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.core.error.ErrorSeverity
import com.example.chat.core.error.UiError
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind
import com.google.android.material.button.MaterialButton
import androidx.core.view.isVisible

class ErrorBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : FrameLayout(context, attrs, defStyle) {

    private val iconView: ImageView
    private val messageView: TextView
    private val closeBtn: ImageView
    private val actionsContainer: LinearLayout
    private val detailToggle: TextView
    private val detailContent: TextView

    // 自己管理圆角背景 drawable
    private val bgDrawable = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(glassBgColor(ErrorSeverity.INFO))
        setStroke(dp(1), strokeColor(ErrorSeverity.INFO))
    }

    private var currentError: UiError? = null
    private var onAction: ((UiErrorAction) -> Unit)? = null
    private var autoDismissJob: Runnable? = null

    private var crossfadeAnimator: AnimatorSet? = null

    init {
        visibility = GONE
        alpha = 0f
        // 模拟 card 的阴影效果：用 translationZ
        elevation = dp(2).toFloat()
        background = bgDrawable
        setPadding(dp(2), dp(2), dp(2), dp(2))

        // ============== 根布局：垂直排列 ==============
        val rootColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(12), dp(10), dp(10), dp(8))
        }

        // ============== 标题行：图标 | 消息 | 关闭 ==============
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(8)
            }
            setImageResource(R.drawable.ic_info)
            setColorFilter(severityColor(ErrorSeverity.INFO))
        }

        messageView = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.2f)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }

        closeBtn = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            setImageResource(R.drawable.ic_close)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            setColorFilter(ContextCompat.getColor(context, R.color.text_hint))
            contentDescription = "关闭"
            isClickable = true
            isFocusable = true
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless,
                outValue, true
            )
            setBackgroundResource(outValue.resourceId)
            setOnClickListener { dismiss() }
        }

        titleRow.addView(iconView)
        titleRow.addView(messageView)
        titleRow.addView(closeBtn)

        // ============== 技术详情链接行 ==============
        detailToggle = TextView(context).apply {
            text = "查看技术详情"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(0), dp(4), dp(8), dp(2))
            visibility = GONE
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless,
                outValue, true
            )
            setBackgroundResource(outValue.resourceId)
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleDetail() }
        }

        // ============== 技术详情内容（默认收起） ==============
        detailContent = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(8), dp(6), dp(8), dp(4))
            setLineSpacing(0f, 1.25f)
            visibility = GONE
            val bg = GradientDrawable().apply {
                setColor(0x0A000000)
                cornerRadius = dp(8).toFloat()
            }
            background = bg
        }

        // ============== 底部按钮区：两端分布 ==============
        actionsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { lp ->
                lp.topMargin = dp(6)
            }
        }

        rootColumn.addView(titleRow)
        rootColumn.addView(detailToggle)
        rootColumn.addView(detailContent)
        rootColumn.addView(actionsContainer)
        addView(rootColumn)
    }

    fun show(error: UiError, onAction: (UiErrorAction) -> Unit) {
        this.onAction = onAction
        val sameError = currentError?.code == error.code
        bind(error)
        when {
            visibility != VISIBLE -> animateEntry()
            sameError -> crossfadeTo()
            else -> animateExit { animateEntry() }
        }
        currentError = error
        scheduleAutoDismiss(error)
    }

    fun dismiss() {
        cancelAutoDismiss()
        animateExit { visibility = GONE }
        currentError = null
        onAction?.invoke(UiErrorAction(UiErrorActionKind.DISMISS, ""))
    }

    private fun bind(error: UiError) {
        messageView.text = error.userMessage
        val accent = severityColor(error.severity)
        // 更新背景 drawable 颜色（只有一层，不会有双层问题）
        bgDrawable.setColor(glassBgColor(error.severity))
        bgDrawable.setStroke(dp(1), strokeColor(error.severity))
        iconView.setColorFilter(accent)
        iconView.setImageResource(
            if (error.severity == ErrorSeverity.INFO) R.drawable.ic_info
            else R.drawable.ic_status_error
        )

        // 重建按钮
        actionsContainer.removeAllViews()
        val allActions = error.actions.toMutableList()
        if (allActions.none { it.kind == UiErrorActionKind.DISMISS }) {
            allActions.add(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
        }
        allActions.forEachIndexed { index, action ->
            addActionBtn(action, accent, index > 0)
        }

        detailContent.text = buildString {
            error.technicalDetail?.let { appendLine(it) }
            error.causeChain.forEach { appendLine(it) }
        }.trim()
        val hasDetail = !detailContent.text.isNullOrBlank()
        detailToggle.visibility = if (hasDetail) VISIBLE else GONE
        detailContent.visibility = GONE
        detailContent.alpha = 0f
        if (hasDetail) detailToggle.text = "查看技术详情"
    }

    private fun addActionBtn(action: UiErrorAction, accent: Int, needMargin: Boolean) {
        // 第二个按钮之前插入 spacer 把按钮推到右侧
        if (needMargin) {
            val spacer = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
            actionsContainer.addView(spacer)
        }
        val btn = MaterialButton(
            context, null,
            com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = action.label
            isAllCaps = false
            letterSpacing = 0f
            cornerRadius = dp(20)
            setTextColor(accent)
            textSize = 12f
            val btnBg = blend(Color.WHITE, accent, 0.10f)
            setBackgroundColor(btnBg)
            val h = dp(12); val v = dp(4)
            setPadding(h, v, h, v)
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            strokeWidth = 0
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isClickable = true
            setOnClickListener { onAction?.invoke(action) }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        actionsContainer.addView(btn, lp)
    }

    private fun toggleDetail() {
        if (detailContent.isVisible) {
            ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 180
                addUpdateListener { detailContent.alpha = it.animatedValue as Float }
                doOnEnd { detailContent.visibility = GONE }
                start()
            }
            detailToggle.text = "查看技术详情"
        } else {
            detailContent.visibility = VISIBLE
            detailContent.alpha = 0f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 180
                addUpdateListener { detailContent.alpha = it.animatedValue as Float }
                start()
            }
            detailToggle.text = "收起技术详情"
        }
    }

    private fun severityColor(severity: ErrorSeverity): Int {
        val res = when (severity) {
            ErrorSeverity.INFO     -> R.color.primary_light
            ErrorSeverity.WARNING  -> R.color.morandi_warning
            ErrorSeverity.ERROR    -> R.color.morandi_error
            ErrorSeverity.CRITICAL -> R.color.morandi_dusty_rose_dark
        }
        return ContextCompat.getColor(context, res)
    }

    /**
     * 毛玻璃背景色：半透明纯色（只有这一层，不会出现双层）
     */
    private fun glassBgColor(severity: ErrorSeverity): Int {
        return when (severity) {
            ErrorSeverity.INFO     -> 0xE6FFFFFF.toInt()  // 90% 白色
            ErrorSeverity.WARNING -> 0xE6FFF8F0.toInt()  // 90% 暖白
            ErrorSeverity.ERROR   -> 0xE6FFF0F0.toInt()  // 90% 粉白
            ErrorSeverity.CRITICAL -> 0xE6F8F0F0.toInt() // 90% 玫瑰白
        }
    }

    private fun strokeColor(severity: ErrorSeverity): Int {
        val accent = severityColor(severity)
        return blend(Color.WHITE, accent, 0.30f)
    }

    private fun blend(base: Int, tint: Int, alpha: Float): Int {
        val r = (Color.red(base)   * (1 - alpha) + Color.red(tint)   * alpha).toInt().coerceIn(0, 255)
        val g = (Color.green(base) * (1 - alpha) + Color.green(tint)  * alpha).toInt().coerceIn(0, 255)
        val b = (Color.blue(base)  * (1 - alpha) + Color.blue(tint)   * alpha).toInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }

    private fun scheduleAutoDismiss(error: UiError) {
        cancelAutoDismiss()
        val delayMs = when (error.severity) {
            ErrorSeverity.INFO    -> 4_000L
            ErrorSeverity.WARNING -> 7_000L
            ErrorSeverity.ERROR, ErrorSeverity.CRITICAL -> return
        }
        val r = Runnable { dismiss() }
        autoDismissJob = r
        postDelayed(r, delayMs)
    }

    private fun cancelAutoDismiss() {
        autoDismissJob?.let { removeCallbacks(it) }
        autoDismissJob = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAutoDismiss()
        crossfadeAnimator?.cancel()
    }

    private fun animateEntry() {
        visibility = VISIBLE
        translationY = -dp(16).toFloat()
        alpha = 0f
        animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(220)
            .start()
    }

    private fun animateExit(onEnd: () -> Unit = {}) {
        animate()
            .translationY(-dp(16).toFloat())
            .alpha(0f)
            .setDuration(180)
            .withEndAction(onEnd)
            .start()
    }

    private fun crossfadeTo() {
        crossfadeAnimator?.cancel()
        val fadeOut = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 100
            addUpdateListener { alpha = it.animatedValue as Float }
        }
        val fadeIn = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 100
            addUpdateListener { alpha = it.animatedValue as Float }
        }
        crossfadeAnimator = AnimatorSet().also { set ->
            set.playSequentially(fadeOut, fadeIn)
            set.start()
        }
    }

    private fun ValueAnimator.doOnEnd(action: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = action()
        })
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
