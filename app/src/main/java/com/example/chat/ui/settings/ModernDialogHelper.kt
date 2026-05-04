package com.example.chat.ui.settings

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.llm.ProviderInfo
import com.google.android.material.textfield.TextInputEditText

/**
 * 现代化弹窗工具类
 */
object ModernDialogHelper {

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
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_model_config, null)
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
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_dual_input, null)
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
        onSave: (value: String) -> Unit
    ) {
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_single_input, null)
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

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            if (showHint) {
                textHint.text = hintText
                textHint.visibility = View.VISIBLE
            }

            // 输入框
            val editInput = view.findViewById<TextInputEditText>(R.id.editInput)
            editInput.hint = hint
            editInput.setText(value)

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
        val dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context)
                .inflate(R.layout.dialog_modern_tts_config, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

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
            show()
        }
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
