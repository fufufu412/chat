package com.example.chat.ui.role.config

import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import com.example.chat.R
import com.example.chat.core.personality.*
import com.example.chat.core.response.ReferenceImageConfig
import com.example.chat.core.response.ReferenceImagesConfig
import com.example.chat.core.role.RoleConfig
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ActivityRolePersonalityConfigBinding
import com.example.chat.databinding.DialogBasicInfoBinding
import com.example.chat.databinding.DialogPersonalityTypeBinding
import com.example.chat.databinding.DialogPersonalityParamsBinding
import com.example.chat.databinding.DialogEmotionBoundaryBinding
import com.example.chat.databinding.DialogSpeakingStyleBinding
import com.example.chat.databinding.DialogEmotionStyleBinding
import com.example.chat.databinding.DialogReferenceImagesBinding
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

/**
 * 角色人格配置界面
 * 使用底部弹窗方式展示各配置项，每项单独保存
 */
@AndroidEntryPoint
class RolePersonalityConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRolePersonalityConfigBinding

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var gson: Gson

    // 当前编辑的角色 ID（null 表示新建）
    private var roleId: String? = null
    private var avatarPath: String? = null

    // 当前配置
    private var currentConfig: RolePersonalityConfig = RolePersonalityConfig()

    // 参考图配置
    private var referenceImagesConfig: ReferenceImagesConfig = ReferenceImagesConfig()

    // 是否有未保存的更改
    private var hasUnsavedChanges = false

    // 头像选择器
    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val path = copyAvatarToInternalStorage(selectedUri)
                if (path != null) {
                    avatarPath = path
                    binding.imageAvatar.load(File(path)) {
                        crossfade(true)
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                    // 头像更改后立即保存
                    saveCurrentConfig()
                }
            }
        }
    }

    // 参考图选择器
    private var pendingReferenceImageUri: Uri? = null
    private val referenceImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            pendingReferenceImageUri = selectedUri
            // 复制到内部存储后添加到配置
            lifecycleScope.launch {
                val path = copyReferenceImageToInternalStorage(selectedUri)
                if (path != null) {
                    val newImage = ReferenceImageConfig(
                        localPath = path,
                        description = "",
                        order = referenceImagesConfig.images.size
                    )
                    referenceImagesConfig = referenceImagesConfig.addImage(newImage)
                    // 刷新弹窗中的列表 - 提交新的列表实例
                    currentReferenceImageAdapter?.submitList(referenceImagesConfig.getSortedImages().toList())
                    updateReferenceImageCount()
                }
            }
        }
    }

    // 当前参考图弹窗的适配器引用
    private var currentReferenceImageAdapter: ReferenceImageAdapter? = null

    private suspend fun copyAvatarToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val avatarDir = File(filesDir, "avatars")
            if (!avatarDir.exists()) {
                avatarDir.mkdirs()
            }
            val avatarFile = File(avatarDir, "${UUID.randomUUID()}.jpg")
            avatarFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            avatarFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRolePersonalityConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        roleId = intent.getStringExtra("role_id")

        setupUI()
        loadRoleData()
    }

    private fun setupUI() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        binding.btnPreview.setOnClickListener {
            showPreviewDialog()
        }

        binding.btnSelectAvatar.setOnClickListener {
            avatarPickerLauncher.launch("image/*")
        }

        // 卡片点击
        binding.cardBasicInfo.setOnClickListener {
            showBasicInfoDialog()
        }

        binding.cardPersonalityType.setOnClickListener {
            showPersonalityTypeDialog()
        }

        binding.cardPersonalityParams.setOnClickListener {
            showPersonalityParamsDialog()
        }

        binding.cardEmotionBoundary.setOnClickListener {
            showEmotionBoundaryDialog()
        }

        binding.cardSpeakingStyle.setOnClickListener {
            showSpeakingStyleDialog()
        }

        binding.cardEmotionStyle.setOnClickListener {
            showEmotionStyleDialog()
        }

        binding.cardReferenceImages.setOnClickListener {
            showReferenceImagesDialog()
        }
    }

    private fun showBasicInfoDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogBasicInfoBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        dialogBinding.editName.setText(currentConfig.name)
        dialogBinding.editDescription.setText(currentConfig.description)
        dialogBinding.editBackground.setText(currentConfig.background)

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            currentConfig = currentConfig.copy(
                name = dialogBinding.editName.text.toString().ifBlank { "未命名角色" },
                description = dialogBinding.editDescription.text.toString(),
                background = dialogBinding.editBackground.text.toString()
            )
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showPersonalityTypeDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogPersonalityTypeBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        checkAndSelectPreset(dialogBinding)

        dialogBinding.chipGroupPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            if (checkedId != R.id.chipCustom) {
                val presetNames = listOf(
                    "温柔姐姐" to R.id.chipWarmSister,
                    "活泼可爱" to R.id.chipPlayful,
                    "冷淡酷" to R.id.chipCool,
                    "成熟导师" to R.id.chipMentor,
                    "粘人撒娇" to R.id.chipNeedy
                )
                presetNames.forEach { (name, id) ->
                    if (id == checkedId) {
                        applyPreset(name)
                    }
                }
            }
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showPersonalityParamsDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogPersonalityParamsBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        val warmth = roundToStep(currentConfig.warmthLevel, 5)
        dialogBinding.sliderWarmth.value = warmth.toFloat()
        dialogBinding.textWarmthValue.text = "$warmth%"

        val liveliness = roundToStep(currentConfig.livelinessLevel, 5)
        dialogBinding.sliderLiveliness.value = liveliness.toFloat()
        dialogBinding.textLivelinessValue.text = "$liveliness%"

        val maturity = roundToStep(currentConfig.maturityLevel, 5)
        dialogBinding.sliderMaturity.value = maturity.toFloat()
        dialogBinding.textMaturityValue.text = "$maturity%"

        val proactiveness = roundToStep(currentConfig.proactiveness, 5)
        dialogBinding.sliderProactiveness.value = proactiveness.toFloat()
        dialogBinding.textProactivenessValue.text = "$proactiveness%"

        dialogBinding.sliderWarmth.addOnChangeListener { _, value, _ ->
            dialogBinding.textWarmthValue.text = "${value.toInt()}%"
            currentConfig = currentConfig.copy(warmthLevel = value.toInt())
        }

        dialogBinding.sliderLiveliness.addOnChangeListener { _, value, _ ->
            dialogBinding.textLivelinessValue.text = "${value.toInt()}%"
            currentConfig = currentConfig.copy(livelinessLevel = value.toInt())
        }

        dialogBinding.sliderMaturity.addOnChangeListener { _, value, _ ->
            dialogBinding.textMaturityValue.text = "${value.toInt()}%"
            currentConfig = currentConfig.copy(maturityLevel = value.toInt())
        }

        dialogBinding.sliderProactiveness.addOnChangeListener { _, value, _ ->
            dialogBinding.textProactivenessValue.text = "${value.toInt()}%"
            currentConfig = currentConfig.copy(proactiveness = value.toInt())
        }

        // 关心风格选项
        when (currentConfig.careStyle) {
            CareStyleType.PROACTIVE -> dialogBinding.chipCareProactive.isChecked = true
            CareStyleType.MODERATE -> dialogBinding.chipCareModerate.isChecked = true
            CareStyleType.RESPONSIVE -> dialogBinding.chipCareResponsive.isChecked = true
            CareStyleType.NONE -> dialogBinding.chipCareNone.isChecked = true
        }

        dialogBinding.chipGroupCareStyle.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            currentConfig = currentConfig.copy(
                careStyle = when (checkedId) {
                    R.id.chipCareProactive -> CareStyleType.PROACTIVE
                    R.id.chipCareModerate -> CareStyleType.MODERATE
                    R.id.chipCareResponsive -> CareStyleType.RESPONSIVE
                    R.id.chipCareNone -> CareStyleType.NONE
                    else -> CareStyleType.MODERATE
                }
            )
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showEmotionBoundaryDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogEmotionBoundaryBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        dialogBinding.switchCanAnger.isChecked = currentConfig.canExpressAnger
        dialogBinding.switchCanSadness.isChecked = currentConfig.canExpressSadness
        dialogBinding.switchCanVulnerability.isChecked = currentConfig.canExpressVulnerability

        dialogBinding.switchCanAnger.setOnCheckedChangeListener { _, isChecked ->
            currentConfig = currentConfig.copy(canExpressAnger = isChecked)
        }
        dialogBinding.switchCanSadness.setOnCheckedChangeListener { _, isChecked ->
            currentConfig = currentConfig.copy(canExpressSadness = isChecked)
        }
        dialogBinding.switchCanVulnerability.setOnCheckedChangeListener { _, isChecked ->
            currentConfig = currentConfig.copy(canExpressVulnerability = isChecked)
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showSpeakingStyleDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogSpeakingStyleBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        dialogBinding.editToneKeywords.setText(currentConfig.toneKeywords.joinToString(" "))

        // 口头禅
        dialogBinding.editCatchphrases.setText(currentConfig.catchphrases.joinToString(" "))

        when (currentConfig.responseLength) {
            ResponseLengthType.SHORT -> dialogBinding.radioShort.isChecked = true
            ResponseLengthType.MEDIUM -> dialogBinding.radioMedium.isChecked = true
            ResponseLengthType.LONG -> dialogBinding.radioLong.isChecked = true
        }

        // Emoji 全局开关
        dialogBinding.switchUseEmoji.isChecked = currentConfig.useEmoji

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            val toneKeywords = dialogBinding.editToneKeywords.text.toString()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }

            val catchphrases = dialogBinding.editCatchphrases.text.toString()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }

            val responseLength = when {
                dialogBinding.radioShort.isChecked -> ResponseLengthType.SHORT
                dialogBinding.radioLong.isChecked -> ResponseLengthType.LONG
                else -> ResponseLengthType.MEDIUM
            }

            val useEmoji = dialogBinding.switchUseEmoji.isChecked

            currentConfig = currentConfig.copy(
                toneKeywords = toneKeywords,
                catchphrases = catchphrases,
                responseLength = responseLength,
                useEmoji = useEmoji
            )
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showEmotionStyleDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogEmotionStyleBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        // 当前选中的情绪类型
        var currentEmotionType = "happy"

        // 保存当前情绪编辑到 config（在切换 chip 前调用）
        fun saveCurrentEmotionEdit() {
            val responseStyle = dialogBinding.editResponseStyle.text.toString()
            val toneKeywords = dialogBinding.editToneKeywords.text.toString()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
            val emojiFrequency = dialogBinding.sliderEmojiFrequency.value.toInt()

            val newStyle = EmotionStyleConfig(
                toneKeywords = toneKeywords,
                responseStyle = responseStyle,
                emojiFrequency = emojiFrequency
            )

            currentConfig = when (currentEmotionType) {
                "happy" -> currentConfig.copy(happyStyle = newStyle)
                "sad" -> currentConfig.copy(sadStyle = newStyle)
                "angry" -> currentConfig.copy(angryStyle = newStyle)
                "caring" -> currentConfig.copy(caringStyle = newStyle)
                else -> currentConfig
            }
        }

        // 更新 UI 显示当前情绪的配置
        fun updateEmotionUI(emotionType: String) {
            val style = when (emotionType) {
                "happy" -> currentConfig.happyStyle
                "sad" -> currentConfig.sadStyle
                "angry" -> currentConfig.angryStyle
                "caring" -> currentConfig.caringStyle
                else -> currentConfig.happyStyle
            }

            dialogBinding.editResponseStyle.setText(style.responseStyle)
            dialogBinding.editToneKeywords.setText(style.toneKeywords.joinToString(" "))
            dialogBinding.sliderEmojiFrequency.value = style.emojiFrequency.toFloat()
            dialogBinding.textEmojiValue.text = "${style.emojiFrequency}%"
        }

        // 初始化显示
        updateEmotionUI(currentEmotionType)

        // 情绪类型切换（先保存当前编辑，再切换）
        dialogBinding.chipGroupEmotion.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val newEmotionType = when (checkedId) {
                R.id.chipHappy -> "happy"
                R.id.chipSad -> "sad"
                R.id.chipAngry -> "angry"
                R.id.chipCaring -> "caring"
                else -> "happy"
            }
            // 切换前保存当前情绪的编辑内容，防止数据丢失
            if (newEmotionType != currentEmotionType) {
                saveCurrentEmotionEdit()
            }
            currentEmotionType = newEmotionType
            updateEmotionUI(currentEmotionType)
        }

        // Emoji 频率滑块
        dialogBinding.sliderEmojiFrequency.addOnChangeListener { _, value, _ ->
            dialogBinding.textEmojiValue.text = "${value.toInt()}%"
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            // 保存当前情绪的编辑内容
            saveCurrentEmotionEdit()
            updateConfigDescriptions()
            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun applyPreset(presetName: String) {
        val preset = RolePersonalityConfig.PRESETS[presetName] ?: return

        currentConfig = currentConfig.copy(
            personalityType = preset.personalityType,
            warmthLevel = preset.warmthLevel,
            livelinessLevel = preset.livelinessLevel,
            maturityLevel = preset.maturityLevel,
            proactiveness = preset.proactiveness,
            canExpressAnger = preset.canExpressAnger,
            canExpressSadness = preset.canExpressSadness,
            canExpressVulnerability = preset.canExpressVulnerability,
            toneKeywords = preset.toneKeywords,
            careStyle = preset.careStyle,
            responseLength = preset.responseLength,
            useEmoji = preset.useEmoji,
            happyStyle = preset.happyStyle,
            sadStyle = preset.sadStyle,
            angryStyle = preset.angryStyle,
            caringStyle = preset.caringStyle
        )
    }

    private fun checkAndSelectPreset(dialogBinding: DialogPersonalityTypeBinding) {
        for ((name, preset) in RolePersonalityConfig.PRESETS) {
            if (matchesPreset(preset)) {
                when (name) {
                    "温柔姐姐" -> dialogBinding.chipWarmSister.isChecked = true
                    "活泼可爱" -> dialogBinding.chipPlayful.isChecked = true
                    "冷淡酷" -> dialogBinding.chipCool.isChecked = true
                    "成熟导师" -> dialogBinding.chipMentor.isChecked = true
                    "粘人撒娇" -> dialogBinding.chipNeedy.isChecked = true
                }
                return
            }
        }
        dialogBinding.chipCustom.isChecked = true
    }

    private fun matchesPreset(preset: RolePersonalityConfig): Boolean {
        return currentConfig.personalityType == preset.personalityType &&
               abs(currentConfig.warmthLevel - preset.warmthLevel) <= 5 &&
               abs(currentConfig.livelinessLevel - preset.livelinessLevel) <= 5 &&
               abs(currentConfig.maturityLevel - preset.maturityLevel) <= 5 &&
               abs(currentConfig.proactiveness - preset.proactiveness) <= 5
    }

    private fun roundToStep(value: Int, step: Int): Int {
        return ((value + step / 2) / step) * step
    }

    private fun updateConfigDescriptions() {
        binding.textRoleName.text = currentConfig.name.ifBlank { "未命名角色" }

        val basicDesc = if (currentConfig.description.isNotBlank()) {
            currentConfig.description.take(15) + if (currentConfig.description.length > 15) "..." else ""
        } else {
            "点击设置名称、描述、背景"
        }
        binding.textBasicInfoDesc.text = basicDesc

        val personalityDisplayName = when (currentConfig.personalityType) {
            PersonalityType.WARM_SISTER -> "温柔姐姐"
            PersonalityType.PLAYFUL_CUTE -> "活泼可爱"
            PersonalityType.COLD_COOL -> "冷淡酷"
            PersonalityType.MATURE_MENTOR -> "成熟导师"
            PersonalityType.NEEDY_CLINGY -> "粘人撒娇"
            PersonalityType.CALM_STEADY -> "冷静稳重"
            PersonalityType.PROTECTIVE -> "保护关心"
            else -> "点击选择预设模板"
        }
        binding.textPersonalityTypeDesc.text = personalityDisplayName

        binding.textPersonalityParamsDesc.text = "温柔${currentConfig.warmthLevel}% · 活泼${currentConfig.livelinessLevel}%"

        val emotions = mutableListOf<String>()
        if (currentConfig.canExpressAnger) emotions.add("愤怒")
        if (currentConfig.canExpressSadness) emotions.add("悲伤")
        if (currentConfig.canExpressVulnerability) emotions.add("脆弱")
        binding.textEmotionBoundaryDesc.text = if (emotions.isEmpty()) "点击设置可表达的情绪" else emotions.joinToString("、")

        val styleDesc = buildString {
            append(when (currentConfig.responseLength) {
                ResponseLengthType.SHORT -> "简短回复"
                ResponseLengthType.LONG -> "详细回复"
                else -> "适中回复"
            })
            if (currentConfig.toneKeywords.isNotEmpty()) {
                append(" · ")
                append(currentConfig.toneKeywords.take(3).joinToString("、"))
            }
            append(" · ")
            append(if (currentConfig.useEmoji) "Emoji开启" else "Emoji关闭")
        }
        binding.textSpeakingStyleDesc.text = styleDesc

        // 情绪风格描述
        val emotionStyles = mutableListOf<String>()
        if (currentConfig.happyStyle.toneKeywords.isNotEmpty() || currentConfig.happyStyle.responseStyle.isNotBlank()) {
            emotionStyles.add("开心")
        }
        if (currentConfig.sadStyle.toneKeywords.isNotEmpty() || currentConfig.sadStyle.responseStyle.isNotBlank()) {
            emotionStyles.add("难过")
        }
        if (currentConfig.angryStyle.toneKeywords.isNotEmpty() || currentConfig.angryStyle.responseStyle.isNotBlank()) {
            emotionStyles.add("生气")
        }
        if (currentConfig.caringStyle.toneKeywords.isNotEmpty() || currentConfig.caringStyle.responseStyle.isNotBlank()) {
            emotionStyles.add("安慰")
        }
        binding.textEmotionStyleDesc.text = if (emotionStyles.isEmpty()) {
            "点击配置开心、难过等情绪下的说话风格"
        } else {
            "已配置：${emotionStyles.joinToString("、")}"
        }
    }

    private fun loadRoleData() {
        val id = roleId ?: return

        lifecycleScope.launch {
            val role = withContext(Dispatchers.IO) {
                roleManager.getRole(id)
            }

            if (role != null) {
                if (!role.avatar.isNullOrEmpty()) {
                    avatarPath = role.avatar
                    binding.imageAvatar.load(File(role.avatar)) {
                        crossfade(true)
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                }

                // 优先从 personalityConfigJson 加载（保留所有配置）
                currentConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
                    try {
                        gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java)
                    } catch (e: Exception) {
                        // JSON 解析失败，从 promptTemplate 解析
                        parseFromPromptTemplate(role)
                    }
                } else {
                    // 没有 JSON 配置，从 promptTemplate 解析
                    parseFromPromptTemplate(role)
                }

                // 加载参考图配置
                referenceImagesConfig = if (!role.referenceImagesJson.isNullOrEmpty()) {
                    try {
                        val config = gson.fromJson(role.referenceImagesJson, ReferenceImagesConfig::class.java)
                        android.util.Log.d("RolePersonalityConfig", "加载参考图配置: ${config.images.size} 张")
                        config.images.forEachIndexed { index, img ->
                            android.util.Log.d("RolePersonalityConfig", "  图$index: id=${img.id}, desc='${img.description}'")
                        }
                        config
                    } catch (e: Exception) {
                        android.util.Log.e("RolePersonalityConfig", "解析参考图配置失败: ${e.message}")
                        ReferenceImagesConfig()
                    }
                } else {
                    android.util.Log.d("RolePersonalityConfig", "没有参考图配置")
                    ReferenceImagesConfig()
                }

                updateConfigDescriptions()
                updateReferenceImageCount()
            }
        }
    }

    private fun parseFromPromptTemplate(role: com.example.chat.core.role.BotRole): RolePersonalityConfig {
        val parser = PersonalityParser()
        val parsedPersonality = parser.parse(role.promptTemplate)

        // 尝试从已有的 personalityConfigJson 中提取情绪风格配置
        val existingConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
            try {
                gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java)
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }

        return RolePersonalityConfig.fromParsedPersonality(
            name = role.name,
            description = role.description,
            promptTemplate = role.promptTemplate,
            parsed = parsedPersonality,
            existingConfig = existingConfig  // 保留已有的情绪风格配置
        )
    }

    private fun showPreviewDialog() {
        val promptTemplate = currentConfig.generatePromptTemplate()

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("角色设定预览")
            .setMessage(promptTemplate)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun showReferenceImagesDialog() {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogReferenceImagesBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        // 设置弹窗高度为屏幕的75%
        val displayMetrics = resources.displayMetrics
        val screenHeight = displayMetrics.heightPixels
        val dialogHeight = (screenHeight * 0.75).toInt()

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dialogHeight
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)
        dialog.window?.setWindowAnimations(R.style.DialogSlideAnimation)

        // 设置适配器 - 使用网格布局，每行2列
        currentReferenceImageAdapter = ReferenceImageAdapter(
            onDeleteClick = { image ->
                referenceImagesConfig = referenceImagesConfig.removeImage(image.id)
                // 提交新的列表实例，确保 DiffUtil 正确检测变化
                currentReferenceImageAdapter?.submitList(referenceImagesConfig.getSortedImages().toList())
                updateReferenceImageCount()
            },
            onDescriptionChanged = { imageId, description ->
                android.util.Log.d("RolePersonalityConfig", "onDescriptionChanged: id=$imageId, desc='$description'")
                // 更新配置，但不刷新 adapter，避免干扰用户输入其他 item
                referenceImagesConfig = referenceImagesConfig.updateDescription(imageId, description)
            }
        )
        // 提交新的列表实例
        val initialList = referenceImagesConfig.getSortedImages().toList()
        android.util.Log.d("RolePersonalityConfig", "初始列表: ${initialList.size} 项")
        initialList.forEach { img ->
            android.util.Log.d("RolePersonalityConfig", "  初始: id=${img.id}, desc='${img.description}'")
        }
        currentReferenceImageAdapter?.submitList(initialList)

        // 使用 GridLayoutManager 实现网格布局
        dialogBinding.recyclerImages.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, 2)
        dialogBinding.recyclerImages.adapter = currentReferenceImageAdapter

        // 更新计数
        updateReferenceImageCount()

        // 添加图片按钮
        dialogBinding.btnAddImage.setOnClickListener {
            if (referenceImagesConfig.canAddMore()) {
                referenceImagePickerLauncher.launch("image/*")
            } else {
                Toast.makeText(this, "最多只能添加${ReferenceImagesConfig.MAX_COUNT}张参考图", Toast.LENGTH_SHORT).show()
            }
        }

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnConfirm.setOnClickListener {
            // 在保存前，强制保存所有 EditText 的内容
            // 遍历 RecyclerView 的所有可见 ViewHolder，获取当前 EditText 的内容
            val recyclerView = dialogBinding.recyclerImages
            for (i in 0 until recyclerView.childCount) {
                val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i))
                if (holder is ReferenceImageAdapter.ViewHolder) {
                    // 直接从 EditText 获取内容并更新配置
                    val editText = holder.getEditText()
                    val currentText = editText.text.toString()
                    val imageId = holder.getCurrentImageId()
                    if (imageId != null) {
                        android.util.Log.d("RolePersonalityConfig", "确认保存: id=$imageId, text='$currentText'")
                        referenceImagesConfig = referenceImagesConfig.updateDescription(imageId, currentText)
                    }
                }
            }

            // 打印最终保存的配置
            android.util.Log.d("RolePersonalityConfig", "最终保存配置: ${referenceImagesConfig.images.size} 张")
            referenceImagesConfig.images.forEachIndexed { index, img ->
                android.util.Log.d("RolePersonalityConfig", "  最终图$index: id=${img.id}, desc='${img.description}'")
            }

            saveCurrentConfig()
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            currentReferenceImageAdapter = null
        }

        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun updateReferenceImageCount() {
        val count = referenceImagesConfig.images.size
        binding.textReferenceImagesDesc.text = "已添加 $count/${ReferenceImagesConfig.MAX_COUNT} 张"
    }

    private suspend fun copyReferenceImageToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val refImageDir = File(filesDir, "reference_images")
            if (!refImageDir.exists()) {
                refImageDir.mkdirs()
            }
            val refImageFile = File(refImageDir, "${UUID.randomUUID()}.jpg")
            refImageFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            refImageFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun saveCurrentConfig() {
        lifecycleScope.launch {
            val promptTemplate = currentConfig.generatePromptTemplate()
            val personalityConfigJson = gson.toJson(currentConfig)
            val referenceImagesJson = gson.toJson(referenceImagesConfig)

            // 调试日志
            android.util.Log.d("RolePersonalityConfig", "保存参考图配置: ${referenceImagesConfig.images.size} 张")
            referenceImagesConfig.images.forEachIndexed { index, img ->
                android.util.Log.d("RolePersonalityConfig", "  保存图$index: id=${img.id}, desc='${img.description}'")
            }
            android.util.Log.d("RolePersonalityConfig", "referenceImagesJson: $referenceImagesJson")

            if (roleId != null) {
                val existingRole = withContext(Dispatchers.IO) {
                    roleManager.getRole(roleId!!)
                }

                if (existingRole != null) {
                    val updatedConfig = RoleConfig(
                        id = existingRole.id,
                        name = currentConfig.name,
                        description = currentConfig.description,
                        personality = existingRole.personality,
                        promptTemplate = promptTemplate,
                        defaultModel = existingRole.defaultModel,
                        avatar = avatarPath ?: existingRole.avatar,
                        skills = existingRole.skills,
                        mcpServers = existingRole.mcpServers,
                        personalityConfigJson = personalityConfigJson,
                        referenceImagesJson = referenceImagesJson
                    )

                    withContext(Dispatchers.IO) {
                        roleManager.updateRole(roleId!!, updatedConfig)
                    }

                    Toast.makeText(this@RolePersonalityConfigActivity, "已保存", Toast.LENGTH_SHORT).show()
                }
            } else {
                val newRole = withContext(Dispatchers.IO) {
                    roleManager.createRole(
                        RoleConfig(
                            name = currentConfig.name.ifBlank { "新角色" },
                            description = currentConfig.description,
                            promptTemplate = promptTemplate,
                            avatar = avatarPath,
                            personalityConfigJson = personalityConfigJson,
                            referenceImagesJson = referenceImagesJson
                        )
                    )
                }

                roleId = newRole.id
                Toast.makeText(this@RolePersonalityConfigActivity, "已创建并保存", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
