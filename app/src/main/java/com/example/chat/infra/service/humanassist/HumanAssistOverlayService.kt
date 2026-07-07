package com.example.chat.infra.service.humanassist

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.asynclayoutinflater.view.AsyncLayoutInflater
import androidx.core.app.NotificationCompat
import com.example.chat.R
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.humanassist.HumanAssistRequest
import com.example.chat.core.agent.humanassist.HumanAssistResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 人工协助 Overlay 服务
 *
 * 通过 TYPE_APPLICATION_OVERLAY 在任何界面上方显示底部弹窗，
 * 让用户在不切换应用的情况下回复 Agent 的协助请求。
 *
 * 性能优化：
 * - 布局 inflate 使用 AsyncLayoutInflater 在后台线程完成
 * - 视图数据预计算在 Default 线程完成
 * - 主线程只做 addView + 动画，减少对 ChatActivity 的主线程争抢
 */
class HumanAssistOverlayService : Service() {

    companion object {
        private const val TAG = "HumanAssistOverlay"
        private const val CHANNEL_ID = "human_assist_overlay"
        private const val CHANNEL_NAME = "AI 协助请求"
        private const val NOTIFICATION_ID = 10010

        fun start(context: Context) {
            val intent = Intent(context, HumanAssistOverlayService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HumanAssistOverlayService::class.java)
            context.stopService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var requestFlowJob: kotlinx.coroutines.Job? = null
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var currentRequestId: String? = null
    private var isDismissing = false
    private var currentDismissAnimator: AnimatorSet? = null

    // 缓存状态栏高度和屏幕密度，避免每次 showOverlay 重复查询
    private var cachedStatusBarHeight: Int = -1
    private var cachedDensity: Float = 0f

    // 预构建的 WindowManager.LayoutParams，避免重复创建
    private var cachedLayoutParams: WindowManager.LayoutParams? = null

    // AsyncLayoutInflater 实例，复用避免重复创建
    private var asyncInflater: AsyncLayoutInflater? = null
    private lateinit var themedContext: Context

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        // 预初始化：在 Service 启动时一次性完成，避免每次 showOverlay 重复计算
        themedContext = android.view.ContextThemeWrapper(this, R.style.Theme_Chat)
        asyncInflater = AsyncLayoutInflater(themedContext)
        cachedDensity = resources.displayMetrics.density
        cachedStatusBarHeight = getStatusBarHeight()
        cachedLayoutParams = createWindowLayoutParams()

        // 监听协助请求
        requestFlowJob = scope.launch {
            HumanAssistManager.requestFlow.collect { request ->
                showOverlayAsync(request)
            }
        }

        Log.i(TAG, "HumanAssistOverlayService 已启动")
    }

    override fun onDestroy() {
        super.onDestroy()
        // Service 销毁时直接移除，不播放动画
        currentDismissAnimator?.cancel()
        overlayView?.let { removeViewSafely(it) }
        overlayView = null
        currentRequestId = null
        isDismissing = false
        asyncInflater = null
        cachedLayoutParams = null
        // 显式取消 requestFlow 收集 Job，确保 Flow 订阅被释放
        requestFlowJob?.cancel()
        requestFlowJob = null
        scope.cancel()
        Log.i(TAG, "HumanAssistOverlayService 已停止")
    }

    /**
     * 预计算的视图数据，在 Default 线程准备好，避免主线程计算
     */
    private data class OverlayViewData(
        val requestId: String,
        val reasonText: String,
        val reasonIconRes: Int?,
        val questionText: String,
        val contextText: String?,
        val options: List<String>,
        val optionHPad: Int,
        val optionVPad: Int,
        val optionBottomMargin: Int,
        val pendingQueueSize: Int
    )

    /**
     * 在 Default 线程预计算所有视图数据
     */
    private suspend fun prepareViewData(request: HumanAssistRequest): OverlayViewData =
        withContext(Dispatchers.Default) {
            val (reasonText, reasonIconRes) = when (request.reason) {
                AskUserReason.AGENT_ASK -> "AI 需要帮助" to null
                AskUserReason.LOOP_DETECTED -> "操作循环" to R.drawable.ic_info
                AskUserReason.UI_UNCHANGED -> "界面无变化" to R.drawable.ic_info
                AskUserReason.RISK_BLOCKED -> "高风险操作" to R.drawable.ic_info
            }

            OverlayViewData(
                requestId = request.id,
                reasonText = reasonText,
                reasonIconRes = reasonIconRes,
                questionText = request.question,
                contextText = request.context.ifBlank { null },
                options = request.options,
                optionHPad = (16 * cachedDensity).toInt(),
                optionVPad = (10 * cachedDensity).toInt(),
                optionBottomMargin = (8 * cachedDensity).toInt(),
                pendingQueueSize = HumanAssistManager.pendingQueueSize
            )
        }

    /**
     * 异步显示 Overlay：
     * 1. Default 线程预计算数据
     * 2. AsyncLayoutInflater 后台 inflate 布局
     * 3. 主线程只做视图绑定 + addView + 动画
     */
    private fun showOverlayAsync(request: HumanAssistRequest) {
        // 关闭已有弹窗
        dismissOverlay()
        currentRequestId = request.id

        scope.launch {
            // 步骤 1：后台线程预计算视图数据
            val viewData = prepareViewData(request)

            // 如果在预计算期间请求已过期，跳过
            if (currentRequestId != viewData.requestId) return@launch

            // 步骤 2：AsyncLayoutInflater 后台 inflate 布局
            val inflater = asyncInflater ?: return@launch
            inflateAsync(inflater) { view ->
                // 如果在 inflate 期间请求已过期，跳过
                if (currentRequestId != viewData.requestId) return@inflateAsync

                // 步骤 3：主线程绑定视图数据 + 添加到窗口
                bindAndAttach(view, viewData)
            }
        }
    }

    /**
     * AsyncLayoutInflater 包装，回调在主线程
     */
    private fun inflateAsync(inflater: AsyncLayoutInflater, callback: (View) -> Unit) {
        inflater.inflate(R.layout.overlay_human_assist, null) { view, _, _ ->
            callback(view)
        }
    }

    /**
     * 主线程：绑定预计算的数据到视图 + addView + 动画
     * 此方法内的操作已最小化，只做必要的视图赋值
     */
    private fun bindAndAttach(view: View, data: OverlayViewData) {
        overlayView = view

        // 绑定原因标签
        view.findViewById<TextView>(R.id.textReasonTag).text = data.reasonText
        data.reasonIconRes?.let { iconRes ->
            view.findViewById<ImageView>(R.id.imageReasonIcon).setImageResource(iconRes)
        }

        // 绑定问题文本
        view.findViewById<TextView>(R.id.textQuestion).text = data.questionText

        // 绑定排队提示
        val textQueueHint = view.findViewById<TextView>(R.id.textQueueHint)
        if (data.pendingQueueSize > 0) {
            textQueueHint.text = "还有 ${data.pendingQueueSize} 个问题等待回答"
            textQueueHint.visibility = View.VISIBLE
        } else {
            textQueueHint.visibility = View.GONE
        }

        // 绑定上下文（如果有）
        data.contextText?.let { ctx ->
            val textContext = view.findViewById<TextView>(R.id.textContext)
            textContext.text = ctx
            textContext.visibility = View.VISIBLE
        }

        // 绑定选项
        val editUserInput = view.findViewById<EditText>(R.id.editUserInput)
        if (data.options.isNotEmpty()) {
            val layoutOptions = view.findViewById<LinearLayout>(R.id.layoutOptions)
            layoutOptions.visibility = View.VISIBLE
            setupOptions(data, layoutOptions, editUserInput)
        }

        // 绑定按钮事件
        view.findViewById<ImageView>(R.id.btnDismiss).setOnClickListener {
            submitDismiss(data.requestId)
        }
        view.findViewById<TextView>(R.id.btnSkip).setOnClickListener {
            submitDismiss(data.requestId)
        }

        val btnSubmit = view.findViewById<TextView>(R.id.btnSubmit)
        updateSubmitState(btnSubmit, false)
        btnSubmit.setOnClickListener {
            val input = editUserInput.text?.toString()?.trim() ?: ""
            if (input.isNotEmpty()) {
                submitResponse(data.requestId, input)
            }
        }

        editUserInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateSubmitState(btnSubmit, !s.isNullOrBlank())
            }
        })

        // 添加到窗口 + 入场动画
        try {
            windowManager?.addView(view, cachedLayoutParams)
            view.post {
                view.translationY = -view.height.toFloat()
                view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                ObjectAnimator.ofFloat(view, "translationY", -view.height.toFloat(), 0f).apply {
                    duration = 300
                    interpolator = DecelerateInterpolator()
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            // 入场动画结束后关闭硬件层，节省 GPU 内存
                            view.setLayerType(View.LAYER_TYPE_NONE, null)
                        }
                    })
                    start()
                }
            }
            Log.d(TAG, "Overlay 已显示: ${data.requestId}")
        } catch (e: Exception) {
            Log.e(TAG, "显示 Overlay 失败", e)
        }
    }

    /**
     * 创建预缓存的 WindowManager.LayoutParams
     */
    private fun createWindowLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = cachedStatusBarHeight
        }
    }

    private fun setupOptions(
        data: OverlayViewData,
        layoutOptions: LinearLayout,
        editUserInput: EditText
    ) {
        data.options.forEachIndexed { index, option ->
            val optionView = TextView(themedContext).apply {
                text = option
                textSize = 14f
                setTextColor(resources.getColor(R.color.primary, theme))
                setBackgroundResource(R.drawable.miku_button_secondary)
                setPadding(data.optionHPad, data.optionVPad, data.optionHPad, data.optionVPad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = data.optionBottomMargin
                }
                setOnClickListener {
                    editUserInput.setText(option)
                    submitResponse(data.requestId, option, index)
                }
            }
            layoutOptions.addView(optionView)
        }
    }

    private fun submitResponse(requestId: String, input: String, selectedOption: Int = -1) {
        HumanAssistManager.submitResponse(
            HumanAssistResponse(
                requestId = requestId,
                userInput = input,
                selectedOption = selectedOption
            )
        )
        dismissOverlay()
    }

    private fun submitDismiss(requestId: String) {
        HumanAssistManager.submitResponse(
            HumanAssistResponse(
                requestId = requestId,
                userInput = "",
                dismissed = true
            )
        )
        dismissOverlay()
    }

    private fun updateSubmitState(btn: TextView, enabled: Boolean) {
        if (enabled) {
            btn.setBackgroundResource(R.drawable.btn_primary_morandi)
            btn.setTextColor(resources.getColor(R.color.morandi_btn_text, theme))
        } else {
            btn.setBackgroundResource(R.drawable.btn_primary_morandi_disabled)
            btn.setTextColor(resources.getColor(R.color.morandi_text_hint, theme))
        }
    }

    private fun dismissOverlay() {
        val view = overlayView ?: return

        // 如果正在执行退出动画，直接取消并立即移除
        if (isDismissing) {
            currentDismissAnimator?.cancel()
            removeViewSafely(view)
            return
        }

        isDismissing = true
        overlayView = null
        currentRequestId = null

        // 开启硬件加速层，避免动画期间软件渲染掉帧
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val viewHeight = view.height.toFloat()
        val slideUp = ObjectAnimator.ofFloat(view, "translationY", view.translationY, -viewHeight)
        val fadeOut = ObjectAnimator.ofFloat(view, "alpha", 1f, 0.6f, 0f)

        val animator = AnimatorSet().apply {
            playTogether(slideUp, fadeOut)
            duration = 280
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.setLayerType(View.LAYER_TYPE_NONE, null)
                    removeViewSafely(view)
                    isDismissing = false
                    currentDismissAnimator = null
                }
                override fun onAnimationCancel(animation: Animator) {
                    view.setLayerType(View.LAYER_TYPE_NONE, null)
                    isDismissing = false
                    currentDismissAnimator = null
                }
            })
        }
        currentDismissAnimator = animator
        animator.start()
    }

    private fun removeViewSafely(view: View) {
        try {
            if (view.isAttachedToWindow) {
                windowManager?.removeViewImmediate(view)
            }
        } catch (e: Exception) {
            Log.w(TAG, "移除 Overlay 失败", e)
        }
    }

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_MIN  // 最低优先级：无状态栏图标，仅下拉可见
        ).apply {
            description = "AI 协助服务保活通道"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
    }
}
