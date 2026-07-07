package com.example.chat.ui.chat.attachment

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.example.chat.ui.chat.adapter.EmojiStickerAdapter
import com.example.chat.ui.chat.emoji.EmojiSticker
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import kotlinx.coroutines.launch

/**
 * 附件选择面板状态机委托。
 *
 * 单一职责：负责"+"按钮触发的展开菜单（图片/相机/表情/语音通话/文件）以及
 * 表情包选择器的显示/隐藏状态切换、互斥关系与点击回调路由。
 *
 * - 展开菜单与表情包选择器互斥：
 *   - showExpand() 会隐藏表情包选择器
 *   - hideEmojiPicker() 会恢复展开菜单显示
 * - 表情包 Adapter 懒加载：首次 showEmojiPicker() 时从 assets 异步加载并绑定 RecyclerView
 * - 所有点击回调由 [setup] 注入，保持依赖单向（Controller → Activity）
 */
class AttachmentPanelController(
    private val activity: Activity,
    private val rootContainer: ViewGroup,
    private val expandMenuContainer: ViewGroup,
    private val emojiPickerContainer: ViewGroup,
    private val btnAttachImage: View,
    private val btnSelectImage: View,
    private val btnSelectCamera: View,
    private val btnSelectEmoji: View,
    private val btnSelectVoiceCall: View,
    private val btnSelectFile: View,
    private val btnRefreshTools: View,
    private val recyclerEmojiStickers: RecyclerView,
    private val lifecycleScope: LifecycleCoroutineScope
) {
    // 状态：展开菜单可见性
    private var isExpandMenuVisible = false

    // 状态：表情包选择器可见性
    private var isEmojiPickerVisible = false

    // 表情包 Adapter 懒加载：首次 showEmojiPicker 时从 assets 加载
    private var emojiStickerAdapter: EmojiStickerAdapter? = null

    // 布局过渡动画（150ms AutoTransition）
    private val layoutTransition = AutoTransition().apply {
        duration = 150
    }

    // 回调路由：所有点击事件通过 setup() 注入
    private var onImageClick: (() -> Unit)? = null
    private var onCameraClick: (() -> Unit)? = null
    private var onVoiceCallClick: (() -> Unit)? = null
    private var onFileClick: (() -> Unit)? = null
    private var onAttachLongClick: (() -> Unit)? = null
    private var onRefreshToolsClick: (() -> Unit)? = null
    private var onEmojiStickerSelected: ((EmojiSticker) -> Unit)? = null

    // 面板展开/收起回调（用于滚动消息列表到最新消息）
    var onPanelToggle: (() -> Unit)? = null

    /**
     * 绑定所有点击回调。
     *
     * 调用时机：Activity onCreate 中创建 Controller 后立即调用；
     * 内部完成 btnAttachImage、5 个 btnSelectXxx、btnRefreshTools 的监听器绑定。
     */
    fun setup(
        onImageClick: () -> Unit,
        onCameraClick: () -> Unit,
        onVoiceCallClick: () -> Unit,
        onFileClick: () -> Unit,
        onAttachLongClick: () -> Unit,
        onRefreshToolsClick: () -> Unit,
        onEmojiStickerSelected: (EmojiSticker) -> Unit
    ) {
        this.onImageClick = onImageClick
        this.onCameraClick = onCameraClick
        this.onVoiceCallClick = onVoiceCallClick
        this.onFileClick = onFileClick
        this.onAttachLongClick = onAttachLongClick
        this.onRefreshToolsClick = onRefreshToolsClick
        this.onEmojiStickerSelected = onEmojiStickerSelected

        // 切换展开菜单（点击 + 按钮）
        btnAttachImage.setOnClickListener { toggle() }

        // 展开菜单 - 5 个入口
        btnSelectImage.setOnClickListener { onImageClick.invoke() }
        btnSelectCamera.setOnClickListener { onCameraClick.invoke() }
        btnSelectEmoji.setOnClickListener { onEmojiClick() }
        btnSelectVoiceCall.setOnClickListener { onVoiceCallClick.invoke() }
        btnSelectFile.setOnClickListener { onFileClick.invoke() }

        // 长按 + 按钮：tools 面板切换
        btnAttachImage.setOnLongClickListener {
            onAttachLongClick.invoke()
            true
        }

        // 刷新 tools 按钮
        btnRefreshTools.setOnClickListener { onRefreshToolsClick.invoke() }
    }

    /**
     * 表情包入口特殊处理：收起展开菜单 + 显示表情包选择器。
     * 区别于其他 4 个入口（直接 hideExpandMenu + 启动 picker）。
     */
    private fun onEmojiClick() {
        hideExpand()
        showEmojiPicker()
    }

    /** 切换展开菜单可见性 */
    fun toggle() {
        if (isExpandMenuVisible) {
            hideExpand()
        } else {
            showExpand()
        }
    }

    /** 显示展开菜单（自动隐藏表情包选择器） */
    fun showExpand() {
        if (isExpandMenuVisible) return
        isExpandMenuVisible = true
        if (isEmojiPickerVisible) {
            isEmojiPickerVisible = false
            emojiPickerContainer.isVisible = false
        }
        TransitionManager.beginDelayedTransition(rootContainer, layoutTransition)
        expandMenuContainer.isVisible = true
        // 布局变化后滚动消息列表
        onPanelToggle?.invoke()
    }

    /** 隐藏展开菜单 */
    fun hideExpand() {
        if (!isExpandMenuVisible) return
        isExpandMenuVisible = false
        TransitionManager.beginDelayedTransition(rootContainer, layoutTransition)
        expandMenuContainer.isVisible = false
        // 布局变化后滚动消息列表
        onPanelToggle?.invoke()
    }

    /**
     * 显示表情包选择器。
     *
     * - 首次调用时异步从 assets 加载表情包列表并初始化 RecyclerView Adapter
     * - 隐藏表情包/图片按钮（避免重复点击）
     * - 隐藏展开菜单、显示表情包选择器
     */
    fun showEmojiPicker() {
        if (isEmojiPickerVisible) {
            hideEmojiPicker()
            return
        }

        isEmojiPickerVisible = true
        isExpandMenuVisible = false

        // 隐藏表情包和图片按钮（避免在表情包选择器中重复点击）
        btnSelectEmoji.isVisible = false
        btnSelectImage.isVisible = false

        // Load emoji stickers if not already loaded (懒加载)
        if (emojiStickerAdapter == null) {
            val onStickerSelected = onEmojiStickerSelected
            lifecycleScope.launch {
                val stickers = EmojiStickerLoader.loadStickersFromAssets(activity)
                emojiStickerAdapter = EmojiStickerAdapter(stickers) { sticker ->
                    onStickerSelected?.invoke(sticker)
                }
                recyclerEmojiStickers.apply {
                    layoutManager = GridLayoutManager(activity, 6)
                    adapter = emojiStickerAdapter
                }
            }
        }

        // 使用 TransitionManager 处理布局过渡，自动添加淡入淡出效果
        TransitionManager.beginDelayedTransition(rootContainer, layoutTransition)
        expandMenuContainer.isVisible = false
        emojiPickerContainer.isVisible = true
        // 布局变化后滚动消息列表
        onPanelToggle?.invoke()
    }

    /**
     * 隐藏表情包选择器。
     *
     * @param restoreExpandMenu 是否恢复展开菜单显示。
     *   - true（默认）：隐藏表情包后恢复展开菜单（用户手动关闭表情包选择器的场景）
     *   - false：隐藏表情包后不恢复展开菜单（发送表情包后两个面板都应关闭）
     */
    fun hideEmojiPicker(restoreExpandMenu: Boolean = true) {
        if (!isEmojiPickerVisible) return
        isEmojiPickerVisible = false

        // 使用 TransitionManager 处理布局过渡，自动添加淡入淡出效果
        TransitionManager.beginDelayedTransition(rootContainer, layoutTransition)
        emojiPickerContainer.isVisible = false
        btnSelectEmoji.isVisible = true
        btnSelectImage.isVisible = true

        if (restoreExpandMenu) {
            expandMenuContainer.isVisible = true
            isExpandMenuVisible = true
        }
        // 布局变化后滚动消息列表
        onPanelToggle?.invoke()
    }
}
