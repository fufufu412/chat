package com.example.chat.ui.chat.widget

import android.app.Dialog
import androidx.fragment.app.DialogFragment

/**
 * 弹窗与灵动岛模式的桥接工具。
 *
 * Dialog/BottomSheet/Popup 显示时调用 [bind]，
 * 关闭时（dismiss/onCancel/onDismiss）自动维护
 * [FloatingLiveIslandManager] 的 modalCount，
 * 避免弹窗遮挡时悬浮窗在弹窗上闪现。
 */
object ModalIslandGuard {

    fun bind(dialog: Dialog, manager: FloatingLiveIslandManager) {
        manager.incModalCount()
        dialog.setOnDismissListener { manager.decModalCount() }
    }

    fun bind(fragment: DialogFragment, manager: FloatingLiveIslandManager) {
        manager.incModalCount()
        fragment.dialog?.setOnDismissListener { manager.decModalCount() }
    }
}
