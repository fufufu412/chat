package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 灵动岛悬浮窗管理器
 *
 * 将 LiveIslandView 以 TYPE_APPLICATION_OVERLAY 悬浮窗方式显示，
 * 保证在设备控制等操作时始终可见。
 * 提供 setVisible 控制截屏时临时隐藏。
 */
@Singleton
class FloatingLiveIslandManager @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    companion object {
        private const val TAG = "FloatingLiveIsland"
    }

    private var windowManager: WindowManager? = null
    private var liveIslandView: LiveIslandView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentState: LiveIslandView.State = LiveIslandView.State.Hidden

    /**
     * 设置灵动岛状态，非 Hidden 状态时自动创建悬浮窗
     * 线程安全：非主线程调用会自动切到主线程
     */
    fun setState(state: LiveIslandView.State) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setState(state) }
            return
        }

        currentState = state

        if (state !is LiveIslandView.State.Hidden && liveIslandView == null) {
            createWindow()
        }

        liveIslandView?.setState(state)
    }

    fun getState(): LiveIslandView.State = currentState

    private fun createWindow() {
        if (liveIslandView != null) return

        windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        liveIslandView = LiveIslandView(appContext)

        val density = appContext.resources.displayMetrics.density
        val marginTop = (70 * density).toInt()

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = marginTop
        }

        try {
            windowManager?.addView(liveIslandView, layoutParams)
            Log.i(TAG, "悬浮窗已创建")
        } catch (e: Exception) {
            Log.e(TAG, "创建悬浮窗失败", e)
            liveIslandView = null
        }
    }

    /**
     * 销毁悬浮窗，释放资源
     */
    fun dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dismiss() }
            return
        }

        mainHandler.removeCallbacksAndMessages(null)
        liveIslandView?.let { view ->
            try {
                windowManager?.removeViewImmediate(view)
                Log.i(TAG, "悬浮窗已销毁")
            } catch (e: Exception) {
                Log.e(TAG, "销毁悬浮窗失败", e)
            }
        }
        liveIslandView = null
        currentState = LiveIslandView.State.Hidden
    }

    /**
     * 控制悬浮窗可见性（不移除窗口）
     * 用于截屏时临时隐藏
     */
    fun setVisible(visible: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setVisible(visible) }
            return
        }
        liveIslandView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun isShowing(): Boolean =
        liveIslandView != null && liveIslandView?.visibility == View.VISIBLE
}
