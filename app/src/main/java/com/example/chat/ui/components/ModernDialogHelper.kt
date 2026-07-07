package com.example.chat.ui.components

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.protocol.TransportType
import com.example.chat.infra.llm.ProviderInfo
import com.example.chat.ui.settings.ProviderAdapter
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText

/**
 * 现代化弹窗工具类
 */
object ModernDialogHelper {

    /**
     * 为 Dialog 设置键盘适配，避免键盘覆盖弹窗内容
     * 使用 SOFT_INPUT_ADJUST_RESIZE 让弹窗在键盘弹出时自动调整大小
     */
    private fun Dialog.setupKeyboardAdaptation() {
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    /**
     * 为 BottomSheetDialog 配置键盘适配行为
     * - 使用 SOFT_INPUT_ADJUST_PAN 避免键盘弹出时整体压缩导致按钮变形
     * - 点击外部关闭
     * - 支持拖拽关闭
     * - 移除背景蒙版（scrim）
     */
    private fun BottomSheetDialog.setupBottomSheetBehavior() {
        behavior.apply {
            isFitToContents = true
            skipCollapsed = false
            isHideable = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        // 移除 BottomSheetDialog 自带的 scrim 蒙版
        setOnShowListener {
            findViewById<View>(com.google.android.material.R.id.touch_outside)?.setBackgroundColor(0)
            (findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.parent as? ViewGroup)?.let { container ->
                container.setBackgroundColor(0)
            }
        }
    }

    /**
     * 显示列表选择弹窗
     */
    fun showListDialog(
        context: Context,
        title: String,
        items: Array<String>,
        selectedIndex: Int = -1,
        onItemSelected: (Int) -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_modern_list, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 列表
            val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerItems)
            recyclerView.layoutManager = LinearLayoutManager(context)
            recyclerView.adapter = ListAdapter(items, selectedIndex) { position ->
                onItemSelected(position)
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 显示确认弹窗
     */
    fun showConfirmDialog(
        context: Context,
        title: String,
        message: String,
        confirmText: String = "确定",
        cancelText: String = "取消",
        onConfirm: () -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_modern_confirm, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 消息
            view.findViewById<TextView>(R.id.textMessage).text = message

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).apply {
                text = cancelText
                setOnClickListener { dismiss() }
            }

            // 确认按钮
            view.findViewById<TextView>(R.id.btnConfirm).apply {
                text = confirmText
                setOnClickListener {
                    onConfirm()
                    dismiss()
                }
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 显示提供商选择弹窗
     */
    fun showProviderDialog(
        context: Context,
        title: String,
        providers: List<ProviderInfo>,
        onProviderSelected: (ProviderInfo) -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_provider_selection, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 提供商列表
            val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerProviders)
            recyclerView.layoutManager = LinearLayoutManager(context)
            recyclerView.adapter = ProviderAdapter(providers) { selected ->
                onProviderSelected(selected)
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 显示模型配置弹窗（3个输入框：Base URL, Model ID, API Key）
     */
    fun showModelConfigDialog(
        context: Context,
        title: String,
        baseUrl: String,
        modelId: String,
        apiKey: String,
        onSave: (newBaseUrl: String, newModelId: String, newApiKey: String) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_model_config, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 输入框
            val editBaseUrl = view.findViewById<TextInputEditText>(R.id.editBaseUrl)
            val editModelId = view.findViewById<TextInputEditText>(R.id.editModelId)
            val editApiKey = view.findViewById<TextInputEditText>(R.id.editApiKey)

            editBaseUrl.setText(baseUrl)
            editModelId.setText(modelId)
            editApiKey.setText(apiKey)

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                onSave(
                    editBaseUrl.text.toString().trim(),
                    editModelId.text.toString().trim(),
                    editApiKey.text.toString().trim()
                )
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示双输入框弹窗（APP ID + Token）
     */
    fun showDualInputDialog(
        context: Context,
        title: String,
        hint1: String,
        hint2: String,
        value1: String,
        value2: String,
        showHint: Boolean = false,
        hintText: String = "",
        onSave: (field1: String, field2: String) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_dual_input, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            if (showHint) {
                textHint.text = hintText
                textHint.visibility = View.VISIBLE
            }

            // 输入框
            val editField1 = view.findViewById<TextInputEditText>(R.id.editField1)
            val editField2 = view.findViewById<TextInputEditText>(R.id.editField2)

            // 设置 hint
            editField1.hint = hint1
            editField2.hint = hint2

            editField1.setText(value1)
            editField2.setText(value2)

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                onSave(
                    editField1.text.toString().trim(),
                    editField2.text.toString().trim()
                )
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示单输入框弹窗（API Key）
     */
    fun showSingleInputDialog(
        context: Context,
        title: String,
        hint: String = "API Key",
        value: String = "",
        showHint: Boolean = false,
        hintText: String = "",
        isPassword: Boolean = true,
        onSave: (value: String) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_single_input, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            if (showHint) {
                textHint.text = hintText
                textHint.visibility = View.VISIBLE
            }

            // 输入框
            val editInput = view.findViewById<TextInputEditText>(R.id.editInput)
            val inputLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.inputLayout)
            editInput.hint = hint
            editInput.setText(value)

            if (isPassword) {
                inputLayout.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
                editInput.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                // 非密码场景：必须用 TYPE_CLASS_TEXT，否则 EditText 只接受数字，
                // 会导致用户无法粘贴/输入路径、URL、API Key 等任意文本。
                // 旧代码误写为 TYPE_CLASS_NUMBER，是历史 bug。
                inputLayout.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_NONE
                editInput.inputType = android.text.InputType.TYPE_CLASS_TEXT
            }

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                onSave(editInput.text.toString().trim())
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示三输入框弹窗（数字输入，每个输入框上方有标签）
     */
    fun showTripleInputDialog(
        context: Context,
        title: String,
        label1: String,
        label2: String,
        label3: String,
        hint1: String,
        hint2: String,
        hint3: String,
        value1: String,
        value2: String,
        value3: String,
        showHint: Boolean = false,
        hintText: String = "",
        onSave: (field1: String, field2: String, field3: String) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_triple_input, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            if (showHint) {
                textHint.text = hintText
                textHint.visibility = View.VISIBLE
            }

            // 标签
            view.findViewById<TextView>(R.id.textLabel1).text = label1
            view.findViewById<TextView>(R.id.textLabel2).text = label2
            view.findViewById<TextView>(R.id.textLabel3).text = label3

            // 输入框
            val editField1 = view.findViewById<TextInputEditText>(R.id.editField1)
            val editField2 = view.findViewById<TextInputEditText>(R.id.editField2)
            val editField3 = view.findViewById<TextInputEditText>(R.id.editField3)

            editField1.hint = hint1
            editField2.hint = hint2
            editField3.hint = hint3

            editField1.setText(value1)
            editField2.setText(value2)
            editField3.setText(value3)

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                onSave(
                    editField1.text.toString().trim(),
                    editField2.text.toString().trim(),
                    editField3.text.toString().trim()
                )
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示TTS配置弹窗（APP ID + Token + 音色选择）
     */
    fun showTtsConfigDialog(
        context: Context,
        appId: String,
        token: String,
        selectedVoice: String,
        voices: Array<Pair<String, String>>,
        onSave: (appId: String, token: String, voiceId: String) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_tts_config, null)
            setContentView(view)

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 输入框
            val editAppId = view.findViewById<TextInputEditText>(R.id.editAppId)
            val editToken = view.findViewById<TextInputEditText>(R.id.editToken)
            val radioGroup = view.findViewById<RadioGroup>(R.id.radioGroupVoice)

            editAppId.setText(appId)
            editToken.setText(token)

            // 设置音色选择
            val radioIds = arrayOf(R.id.radioGaolengyujie, R.id.radioLinjianvhai, R.id.radioMeilinvyou)
            for (i in voices.indices) {
                if (i < radioIds.size) {
                    val radioButton = view.findViewById<android.widget.RadioButton>(radioIds[i])
                    radioButton.text = voices[i].second
                    if (voices[i].first == selectedVoice) {
                        radioButton.isChecked = true
                    }
                }
            }

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                val selectedVoiceId = when (radioGroup.checkedRadioButtonId) {
                    R.id.radioGaolengyujie -> voices.getOrNull(0)?.first ?: ""
                    R.id.radioLinjianvhai -> voices.getOrNull(1)?.first ?: ""
                    R.id.radioMeilinvyou -> voices.getOrNull(2)?.first ?: ""
                    else -> voices.getOrNull(0)?.first ?: ""
                }
                onSave(
                    editAppId.text.toString().trim(),
                    editToken.text.toString().trim(),
                    selectedVoiceId
                )
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示MCP服务器添加弹窗
     */
    fun showMcpServerDialog(
        context: Context,
        title: String,
        onConfirm: (name: String, url: String, transportType: TransportType, token: String?) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_mcp_server, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 输入框
            val editName = view.findViewById<TextInputEditText>(R.id.editServerName)
            val editUrl = view.findViewById<TextInputEditText>(R.id.editServerUrl)
            val editToken = view.findViewById<TextInputEditText>(R.id.editAuthToken)
            val radioGroup = view.findViewById<RadioGroup>(R.id.radioGroupTransport)

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 添加按钮
            view.findViewById<TextView>(R.id.btnAdd).setOnClickListener {
                val name = editName.text.toString().trim()
                val url = editUrl.text.toString().trim()
                val token = editToken.text.toString().trim().takeIf { it.isNotEmpty() }
                val transportType = when (radioGroup.checkedRadioButtonId) {
                    R.id.radioHttpStreamable -> TransportType.HTTP_STREAMABLE
                    R.id.radioHttpSSE -> TransportType.HTTP_SSE
                    else -> TransportType.HTTP_STREAMABLE
                }
                onConfirm(name, url, transportType, token)
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示MCP服务器编辑弹窗
     */
    fun showMcpServerEditDialog(
        context: Context,
        title: String,
        server: com.example.chat.core.protocol.MCPServerConfig,
        onConfirm: (name: String, url: String, transportType: TransportType, token: String?) -> Unit
    ) {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_mcp_server, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 输入框 - 填充现有数据
            val editName = view.findViewById<TextInputEditText>(R.id.editServerName)
            val editUrl = view.findViewById<TextInputEditText>(R.id.editServerUrl)
            val editToken = view.findViewById<TextInputEditText>(R.id.editAuthToken)
            val radioGroup = view.findViewById<RadioGroup>(R.id.radioGroupTransport)

            editName.setText(server.name)
            editUrl.setText(server.url)
            editToken.setText(server.authToken ?: "")

            // 设置传输类型
            when (server.transportType) {
                TransportType.HTTP_STREAMABLE -> view.findViewById<RadioButton>(R.id.radioHttpStreamable).isChecked = true
                TransportType.HTTP_SSE -> view.findViewById<RadioButton>(R.id.radioHttpSSE).isChecked = true
                TransportType.STDIO -> view.findViewById<RadioButton>(R.id.radioHttpStreamable).isChecked = true
            }

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnAdd).apply {
                text = "保存"
                setOnClickListener {
                    val name = editName.text.toString().trim()
                    val url = editUrl.text.toString().trim()
                    val token = editToken.text.toString().trim().takeIf { it.isNotEmpty() }
                    val transportType = when (radioGroup.checkedRadioButtonId) {
                        R.id.radioHttpStreamable -> TransportType.HTTP_STREAMABLE
                        R.id.radioHttpSSE -> TransportType.HTTP_SSE
                        else -> TransportType.HTTP_STREAMABLE
                    }
                    onConfirm(name, url, transportType, token)
                    dismiss()
                }
            }

            setCanceledOnTouchOutside(true)
            setupBottomSheetBehavior()
            show()
        }
    }

    /**
     * 显示MCP工具详情弹窗
     */
    fun showToolDetailDialog(
        context: Context,
        toolName: String,
        toolId: String,
        toolDescription: String,
        inputSchema: String,
        outputSchema: String
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_tool_detail, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题栏 - 工具名称
            view.findViewById<TextView>(R.id.textTitle).text = toolName

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 工具ID
            view.findViewById<TextView>(R.id.textToolId).text = toolId

            // 工具描述
            view.findViewById<TextView>(R.id.textToolDescription).text = toolDescription

            // 输入参数
            view.findViewById<TextView>(R.id.textInputSchema).text = inputSchema

            // 输出结果
            view.findViewById<TextView>(R.id.textOutputSchema).text = outputSchema

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 显示MCP服务器工具列表弹窗
     */
    fun showMcpToolsDialog(
        context: Context,
        serverName: String,
        tools: List<com.example.chat.core.protocol.MCPTool>,
        onToolClick: (com.example.chat.core.protocol.MCPTool) -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_mcp_tools, null)
            setContentView(view)

            // 设置弹窗高度为屏幕高度的 50%
            val displayMetrics = context.resources.displayMetrics
            val screenHeight = displayMetrics.heightPixels
            val dialogHeight = (screenHeight * 0.5).toInt()

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dialogHeight
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = "$serverName - 工具列表"

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 工具列表
            val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerTools)
            recyclerView.layoutManager = LinearLayoutManager(context)
            recyclerView.adapter = McpToolsAdapter(tools) { tool ->
                onToolClick(tool)
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 显示开关选择弹窗
     */
    fun showToggleDialog(
        context: Context,
        title: String,
        currentEnabled: Boolean,
        onToggle: (Boolean) -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_toggle, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = title

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            val btnEnable = view.findViewById<TextView>(R.id.btnEnable)
            val btnDisable = view.findViewById<TextView>(R.id.btnDisable)

            // 设置初始状态 - 通过背景颜色区分
            fun updateButtonState(enabled: Boolean) {
                if (enabled) {
                    btnEnable.setBackgroundResource(R.drawable.miku_button_primary)
                    btnEnable.setTextColor(context.getColor(R.color.white))
                    btnDisable.setBackgroundResource(R.drawable.miku_button_secondary)
                    btnDisable.setTextColor(context.getColor(R.color.primary))
                } else {
                    btnEnable.setBackgroundResource(R.drawable.miku_button_secondary)
                    btnEnable.setTextColor(context.getColor(R.color.primary))
                    btnDisable.setBackgroundResource(R.drawable.miku_button_primary)
                    btnDisable.setTextColor(context.getColor(R.color.white))
                }
            }

            updateButtonState(currentEnabled)

            // 开启选项
            btnEnable.setOnClickListener {
                onToggle(true)
                dismiss()
            }

            // 关闭选项
            btnDisable.setOnClickListener {
                onToggle(false)
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * MCP工具列表适配器
     */
    private class McpToolsAdapter(
        private val tools: List<com.example.chat.core.protocol.MCPTool>,
        private val onToolClick: (com.example.chat.core.protocol.MCPTool) -> Unit
    ) : RecyclerView.Adapter<McpToolsAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textToolName: TextView = view.findViewById(R.id.textToolName)
            val textToolDesc: TextView = view.findViewById(R.id.textToolDescription)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_mcp_tool, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val tool = tools[position]
            holder.textToolName.text = tool.name
            holder.textToolDesc.text = tool.description.ifEmpty { "无描述" }
            holder.itemView.setOnClickListener { onToolClick(tool) }
        }

        override fun getItemCount(): Int = tools.size
    }

    /**
     * 列表适配器
     */
    private class ListAdapter(
        private val items: Array<String>,
        private val selectedIndex: Int = -1,
        private val onItemClick: (Int) -> Unit
    ) : RecyclerView.Adapter<ListAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textItem: TextView = view.findViewById(R.id.textItem)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_modern_dialog, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.textItem.text = items[position]
            // 显示选中状态
            if (position == selectedIndex) {
                holder.textItem.setTextColor(holder.itemView.context.getColor(R.color.primary))
                holder.textItem.setTypeface(null, android.graphics.Typeface.BOLD)
            } else {
                holder.textItem.setTextColor(holder.itemView.context.getColor(R.color.text_primary))
                holder.textItem.setTypeface(null, android.graphics.Typeface.NORMAL)
            }
            holder.itemView.setOnClickListener { onItemClick(position) }
        }

        override fun getItemCount(): Int = items.size
    }
}
