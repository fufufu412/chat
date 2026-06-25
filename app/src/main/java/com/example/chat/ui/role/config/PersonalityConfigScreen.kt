package com.example.chat.ui.role.config

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.chat.core.personality.EmotionStyleConfig
import com.example.chat.core.personality.PersonalityType
import com.example.chat.core.personality.ResponseLengthType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.response.ReferenceImagesConfig
import com.example.chat.core.role.RoleConfig
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.role.config.components.AvatarCard
import com.example.chat.ui.role.config.components.ConfigCard
import com.example.chat.ui.role.config.components.PersonalityIcons
import com.example.chat.ui.role.config.components.PersonalityTopBar
import com.example.chat.ui.role.config.sheets.BasicInfoSheet
import com.example.chat.ui.role.config.sheets.EmotionBoundarySheet
import com.example.chat.ui.role.config.sheets.EmotionStyleSheet
import com.example.chat.ui.role.config.sheets.PersonalityParamsSheet
import com.example.chat.ui.role.config.sheets.PersonalityTypeSheet
import com.example.chat.ui.role.config.sheets.PreviewSheet
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.role.config.sheets.ReferenceImagesSheet
import com.example.chat.ui.role.config.sheets.SheetType
import com.example.chat.ui.role.config.sheets.SpeakingStyleSheet
import com.example.chat.ui.role.config.theme.MorandiColors
import com.example.chat.ui.role.config.util.copyUriToInternalStorage
import com.example.chat.ui.role.config.util.parseFromPromptTemplate
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri

/**
 * 角色配置主屏幕 — 7 张配置卡片 + 头像 + 底部弹窗
 */
@Composable
fun PersonalityConfigScreen(
    roleId: String?,
    roleManager: RoleManager,
    gson: Gson,
    onBack: () -> Unit,
    activity: ComponentActivity
) {
    var currentConfig by remember { mutableStateOf(RolePersonalityConfig()) }
    var referenceImagesConfig by remember { mutableStateOf(ReferenceImagesConfig()) }
    var avatarPath by remember { mutableStateOf<String?>(null) }
    var resolvedRoleId by remember { mutableStateOf(roleId) }
    var isLoading by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf<SheetType?>(null) }

    // 加载数据
    LaunchedEffect(resolvedRoleId) {
        val id = resolvedRoleId ?: run {
            isLoading = false
            return@LaunchedEffect
        }
        val role = withContext(Dispatchers.IO) { roleManager.getRole(id) }
        if (role != null) {
            avatarPath = role.avatar
            currentConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
                try {
                    gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java)
                } catch (_: Exception) {
                    parseFromPromptTemplate(role, gson)
                }
            } else {
                parseFromPromptTemplate(role, gson)
            }
            referenceImagesConfig = if (!role.referenceImagesJson.isNullOrEmpty()) {
                try {
                    gson.fromJson(role.referenceImagesJson, ReferenceImagesConfig::class.java)
                } catch (_: Exception) {
                    ReferenceImagesConfig()
                }
            } else ReferenceImagesConfig()
        }
        isLoading = false
    }

    // 保存逻辑
    fun saveConfig() {
        activity.lifecycleScope.launch {
            // promptTemplate 只存"背景故事"（与 RolePersonalityConfig.generateStorageTemplate 注释一致），
            // 性格/说话风格/行为准则/情绪风格由 SystemPromptAssembler + PersonaProseRenderer
            // 动态从 personalityConfigJson / role.personality 渲染，避免 prompt 里重复 / 漂移。
            val promptTemplate = currentConfig.generateStorageTemplate()
            val personalityConfigJson = gson.toJson(currentConfig)
            val referenceImagesJson = gson.toJson(referenceImagesConfig)
            val personality = currentConfig.toPersonality()

            if (resolvedRoleId != null) {
                val existingRole = withContext(Dispatchers.IO) { roleManager.getRole(resolvedRoleId!!) }
                if (existingRole != null) {
                    val updatedConfig = RoleConfig(
                        id = existingRole.id,
                        name = currentConfig.name,
                        description = currentConfig.description,
                        personality = personality,
                        promptTemplate = promptTemplate,
                        defaultModel = existingRole.defaultModel,
                        avatar = avatarPath ?: existingRole.avatar,
                        skills = existingRole.skills,
                        mcpServers = existingRole.mcpServers,
                        personalityConfigJson = personalityConfigJson,
                        referenceImagesJson = referenceImagesJson
                    )
                    withContext(Dispatchers.IO) {
                        roleManager.updateRole(resolvedRoleId!!, updatedConfig)
                    }
                    ToastTop.show(activity.findViewById(android.R.id.content), "已保存")
                }
            } else {
                val newRole = withContext(Dispatchers.IO) {
                    roleManager.createRole(
                        RoleConfig(
                            name = currentConfig.name.ifBlank { "新角色" },
                            description = currentConfig.description,
                            personality = personality,
                            promptTemplate = promptTemplate,
                            avatar = avatarPath,
                            personalityConfigJson = personalityConfigJson,
                            referenceImagesJson = referenceImagesJson
                        )
                    )
                }
                resolvedRoleId = newRole.id
                ToastTop.show(activity.findViewById(android.R.id.content), "已创建并保存")
            }
        }
    }

    val avatarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        activity.lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) {
                copyUriToInternalStorage(activity, uri, "avatars")
            }
            if (path != null) {
                avatarPath = path
                saveConfig()
            }
        }
    }

    // 标记是否正在执行 Sheet 关闭动画 — 期间禁用 LazyVerticalGrid 滚动，
    // 避免退出动画帧期间内部滚动组件抢占主线程造成卡顿
    var sheetVisible by remember { mutableStateOf(false) }
    LaunchedEffect(activeSheet) {
        if (activeSheet != null) {
            sheetVisible = true
        } else {
            // 等动画结束再彻底关闭内部交互
            kotlinx.coroutines.delay(220)
            sheetVisible = false
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MorandiColors.Background)) {
        // 1. 主内容层
        Column(modifier = Modifier.fillMaxSize()) {
            PersonalityTopBar(
                title = currentConfig.name.ifBlank { "角色配置" },
                onBack = onBack,
                onPreview = { activeSheet = SheetType.PREVIEW }
            )

            if (isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MorandiColors.Primary)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Spacer(Modifier.height(8.dp))

                    // 头像
                    AvatarCard(
                        avatarPath = avatarPath,
                        onClick = { avatarPickerLauncher.launch("image/*") }
                    )

                    // 7 张配置卡片
                    ConfigCard(
                        icon = PersonalityIcons.Person,
                        title = "基本信息",
                        subtitle = currentConfig.description.take(15).let {
                            if (currentConfig.description.length > 15) "$it…" else it.ifBlank { "点击设置名称、描述、背景" }
                        },
                        onClick = { activeSheet = SheetType.BASIC_INFO }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Heart,
                        title = "性格类型",
                        subtitle = when (currentConfig.personalityType) {
                            PersonalityType.WARM_SISTER -> "温柔姐姐"
                            PersonalityType.PLAYFUL_CUTE -> "活泼可爱"
                            PersonalityType.COLD_COOL -> "冷淡酷"
                            PersonalityType.MATURE_MENTOR -> "成熟导师"
                            PersonalityType.NEEDY_CLINGY -> "粘人撒娇"
                            PersonalityType.CALM_STEADY -> "冷静稳重"
                            PersonalityType.PROTECTIVE -> "保护关心"
                            else -> "点击选择预设模板"
                        },
                        tint = MorandiColors.AccentWarm,
                        onClick = { activeSheet = SheetType.PERSONALITY_TYPE }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Star,
                        title = "性格参数",
                        subtitle = "温柔${currentConfig.warmthLevel}% · 活泼${currentConfig.livelinessLevel}%",
                        tint = MorandiColors.Secondary,
                        onClick = { activeSheet = SheetType.PERSONALITY_PARAMS }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Mood,
                        title = "情感边界",
                        subtitle = buildList {
                            if (currentConfig.canExpressAnger) add("愤怒")
                            if (currentConfig.canExpressSadness) add("悲伤")
                            if (currentConfig.canExpressVulnerability) add("脆弱")
                        }.ifEmpty { listOf("点击设置可表达的情绪") }.joinToString("、"),
                        tint = MorandiColors.HappyTint,
                        onClick = { activeSheet = SheetType.EMOTION_BOUNDARY }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Chat,
                        title = "说话风格",
                        subtitle = buildString {
                            append(when (currentConfig.responseLength) {
                                ResponseLengthType.SHORT -> "简短"
                                ResponseLengthType.LONG -> "详细"
                                else -> "适中"
                            })
                            if (currentConfig.toneKeywords.isNotEmpty()) {
                                append(" · ")
                                append(currentConfig.toneKeywords.take(3).joinToString("、"))
                            }
                            append(" · ")
                            append(if (currentConfig.useEmoji) "Emoji开启" else "Emoji关闭")
                        },
                        tint = MorandiColors.PrimaryLight,
                        onClick = { activeSheet = SheetType.SPEAKING_STYLE }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Emotion,
                        title = "情绪风格",
                        subtitle = buildList {
                            val hasContent: (EmotionStyleConfig) -> Boolean = {
                                it.toneKeywords.isNotEmpty() || it.responseStyle != "自然回复"
                            }
                            if (hasContent(currentConfig.happyStyle)) add("开心")
                            if (hasContent(currentConfig.sadStyle)) add("难过")
                            if (hasContent(currentConfig.angryStyle)) add("生气")
                            if (hasContent(currentConfig.caringStyle)) add("安慰")
                        }.ifEmpty { listOf("点击配置各情绪下的说话风格") }.let {
                            if (it.size <= 1 || it.first() == "点击配置各情绪下的说话风格") it.joinToString("")
                            else "已配置：${it.joinToString("、")}"
                        },
                        tint = MorandiColors.CaringTint,
                        onClick = { activeSheet = SheetType.EMOTION_STYLE }
                    )

                    ConfigCard(
                        icon = PersonalityIcons.Image,
                        title = "参考图配置",
                        subtitle = "已添加 ${referenceImagesConfig.images.size}/${ReferenceImagesConfig.MAX_COUNT} 张",
                        tint = MorandiColors.AngryTint,
                        onClick = { activeSheet = SheetType.REFERENCE_IMAGES }
                    )
                }
            }
        }

        // 2. 遮罩层 — 淡入淡出
        AnimatedVisibility(
            visible = activeSheet != null,
            enter = fadeIn(animationSpec = tween(180, easing = FastOutSlowInEasing)),
            exit = fadeOut(animationSpec = tween(140, easing = FastOutLinearInEasing)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MorandiColors.OverlayDim)
                    .clickable { activeSheet = null }
            )
        }

        // 3. 底部弹窗 — 滑入滑出
        // 优化：使用更短的退出动画 (200ms) + FastOutLinearInEasing 让消失更利落；
        //     exit 时保留 90% 内容区（不全 0），保留 layout cache 避免下次重测
        AnimatedVisibility(
            visible = activeSheet != null,
            enter = slideInVertically(
                animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
                initialOffsetY = { it }
            ),
            exit = slideOutVertically(
                animationSpec = tween(durationMillis = 200, easing = FastOutLinearInEasing),
                targetOffsetY = { it }
            ),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            // 在 key 切换时重建，避免不同 sheet 类型之间的状态污染
            // 用 remember(activeSheet) 包一层：退出期间 activeSheet 已被清空，
            // 内容区也彻底消失，下次打开重新创建
            when (activeSheet) {
                SheetType.BASIC_INFO -> BasicInfoSheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.PERSONALITY_TYPE -> PersonalityTypeSheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.PERSONALITY_PARAMS -> PersonalityParamsSheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.EMOTION_BOUNDARY -> EmotionBoundarySheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.SPEAKING_STYLE -> SpeakingStyleSheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.EMOTION_STYLE -> EmotionStyleSheet(
                    config = currentConfig,
                    onConfirm = { newConfig ->
                        currentConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null }
                )
                SheetType.PREVIEW -> PreviewSheet(
                    config = currentConfig,
                    onDismiss = { activeSheet = null }
                )
                SheetType.REFERENCE_IMAGES -> ReferenceImagesSheet(
                    config = referenceImagesConfig,
                    onConfirm = { newConfig ->
                        referenceImagesConfig = newConfig
                        saveConfig()
                        activeSheet = null
                    },
                    onDismiss = { activeSheet = null },
                    interactive = sheetVisible
                )
                else -> Spacer(Modifier)
            }
        }
    }

    BackHandler(enabled = activeSheet != null) {
        activeSheet = null
    }
}
