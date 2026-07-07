package com.example.chat.ui.chat.banner

import com.example.chat.core.error.UiError
import com.example.chat.core.error.UiErrorAction
import com.example.chat.ui.chat.widget.ErrorBannerView

/**
 * ErrorBannerView 的状态渲染与动作分发委托。
 *
 * 单一职责：
 * - 把 `ChatUiState.uiError` 投影到 [ErrorBannerView] 的 [show] / [dismiss] 调用上。
 * - 把 view 上的动作点击（[UiErrorAction]）透传给调用方，由 Activity 决定路由策略
 *   （设置页跳转、复制详情、重试、反馈等）。
 *
 * Controller 本身不持有 Activity 引用，也不依赖具体动作类型，因此可在不同宿主
 * 中复用（例如 ChatActivity、调试页等）。
 */
class ErrorBannerController(
    private val bannerView: ErrorBannerView,
    private val onAction: (UiErrorAction) -> Unit
) {

    /**
     * 显示错误横幅。
     *
     * @param error 错误描述与可执行动作集合，由 [ErrorPresenter] / ViewModel 组装。
     */
    fun show(error: UiError) {
        bannerView.show(error, onAction)
    }

    /**
     * 隐藏错误横幅。
     */
    fun dismiss() {
        bannerView.dismiss()
    }
}
