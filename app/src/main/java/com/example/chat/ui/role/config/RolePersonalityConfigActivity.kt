package com.example.chat.ui.role.config

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import com.example.chat.R
import com.example.chat.core.personality.*
import com.example.chat.core.response.ReferenceImageConfig
import com.example.chat.core.response.ReferenceImagesConfig
import com.example.chat.core.role.RoleConfig
import com.example.chat.core.role.RoleManager
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

// ============================================================
// Morandi 色彩系统
// ============================================================

object MorandiColors {
    val Primary = Color(0xFF8B9A82)
    val PrimaryDark = Color(0xFF6B7A62)
    val PrimaryLight = Color(0xFFA8B89F)
    val Secondary = Color(0xFFB4A7C7)
    val Accent = Color(0xFFC4A484)
    val AccentWarm = Color(0xFFD4B896)

    val Background = Color(0xFFF5F4F2)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceVariant = Color(0xFFF0EFE9)

    val TextPrimary = Color(0xFF3D3D3D)
    val TextSecondary = Color(0xFF8A8A8A)
    val TextHint = Color(0xFFB0B0B0)

    val Divider = Color(0xFFE8E6E3)
    val CardShadow = Color(0x0A000000)

    val SliderTrack = Color(0xFFE8E6E3)
    val SliderActive = Color(0xFF8B9A82)

    val ChipSelectedBg = Color(0xFF8B9A82)
    val ChipUnselectedBg = Color(0xFFF0EFE9)
    val ChipUnselectedBorder = Color(0xFFE0DED8)

    val SwitchTrackOn = Color(0xFFA8B89F)
    val SwitchTrackOff = Color(0xFFD0CEC8)

    val OverlayDim = Color(0x99000000)

    val HappyTint = Color(0xFFE8D5B7)
    val SadTint = Color(0xFFB8C4D4)
    val AngryTint = Color(0xFFD4B8B8)
    val CaringTint = Color(0xFFB8D4C0)
}

// ============================================================
// 主题
// ============================================================

private val PersonalityColorScheme = lightColorScheme(
    primary = MorandiColors.Primary,
    onPrimary = Color.White,
    primaryContainer = MorandiColors.PrimaryLight,
    onPrimaryContainer = MorandiColors.TextPrimary,
    secondary = MorandiColors.Secondary,
    onSecondary = Color.White,
    background = MorandiColors.Background,
    onBackground = MorandiColors.TextPrimary,
    surface = MorandiColors.Surface,
    onSurface = MorandiColors.TextPrimary,
    surfaceVariant = MorandiColors.SurfaceVariant,
    onSurfaceVariant = MorandiColors.TextSecondary,
    outline = MorandiColors.Divider,
    outlineVariant = MorandiColors.ChipUnselectedBorder,
)

@Composable
fun PersonalityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PersonalityColorScheme,
        content = content
    )
}

// ============================================================
// Activity
// ============================================================

@AndroidEntryPoint
class RolePersonalityConfigActivity : ComponentActivity() {

    @Inject lateinit var roleManager: RoleManager
    @Inject lateinit var gson: Gson

    // 头像选择器 — 在 Activity 层面注册，Composable 通过引用调用
    val avatarPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val path = copyUriToInternalStorage(selectedUri, "avatars")
                if (path != null) {
                    // 通知 Compose 状态更新通过 SharedPreferences 或广播
                    // 简化处理：直接保存配置
                }
            }
        }
    }

    private suspend fun copyUriToInternalStorage(uri: Uri, subDir: String): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val dir = File(filesDir, subDir)
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "${UUID.randomUUID()}.jpg")
            withContext(Dispatchers.IO) {
                file.outputStream().use { out -> inputStream.use { it.copyTo(out) } }
            }
            file.absolutePath
        } catch (_: Exception) { null }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)

        val roleId = intent.getStringExtra("role_id")

        setContent {
            PersonalityTheme {
                PersonalityConfigScreen(
                    roleId = roleId,
                    roleManager = roleManager,
                    gson = gson,
                    onBack = { finish() },
                    activity = this
                )
            }
        }
    }
}

// ============================================================
// 主屏幕
// ============================================================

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

    val context = LocalContext.current

    // 加载数据
    LaunchedEffect(resolvedRoleId) {
        val id = resolvedRoleId ?: run { isLoading = false; return@LaunchedEffect }
        val role = withContext(Dispatchers.IO) { roleManager.getRole(id) }
        if (role != null) {
            avatarPath = role.avatar
            currentConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
                try { gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java) }
                catch (_: Exception) { parseFromPromptTemplate(role, gson) }
            } else {
                parseFromPromptTemplate(role, gson)
            }
            referenceImagesConfig = if (!role.referenceImagesJson.isNullOrEmpty()) {
                try { gson.fromJson(role.referenceImagesJson, ReferenceImagesConfig::class.java) }
                catch (_: Exception) { ReferenceImagesConfig() }
            } else ReferenceImagesConfig()
        }
        isLoading = false
    }

    // 保存逻辑
    fun saveConfig() {
        activity.lifecycleScope.launch {
            val promptTemplate = currentConfig.generatePromptTemplate()
            val personalityConfigJson = gson.toJson(currentConfig)
            val referenceImagesJson = gson.toJson(referenceImagesConfig)

            if (resolvedRoleId != null) {
                val existingRole = withContext(Dispatchers.IO) { roleManager.getRole(resolvedRoleId!!) }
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
                    withContext(Dispatchers.IO) { roleManager.updateRole(resolvedRoleId!!, updatedConfig) }
                    Toast.makeText(activity, "已保存", Toast.LENGTH_SHORT).show()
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
                resolvedRoleId = newRole.id
                Toast.makeText(activity, "已创建并保存", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 头像选择器 — 使用 Activity 的 registerForActivityResult
    val avatarPickerLauncher = (activity as RolePersonalityConfigActivity).avatarPickerLauncher

    Box(modifier = Modifier.fillMaxSize().background(MorandiColors.Background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶栏
            TopBar(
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
                            val hasContent: (EmotionStyleConfig) -> Boolean = { it.toneKeywords.isNotEmpty() || it.responseStyle != "自然回复" }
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

        // 底部弹窗
        AnimatedVisibility(
            visible = activeSheet != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            // 遮罩
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MorandiColors.OverlayDim)
                    .clickable { activeSheet = null }
            )
        }

        AnimatedVisibility(
            visible = activeSheet != null,
            enter = slideInVertically { it },
            exit = androidx.compose.animation.slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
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
                SheetType.REFERENCE_IMAGES -> {
                    // 参考图保留原有 XML 实现（复杂度太高，不值得迁移）
                    // 关闭 Compose sheet，由外部处理
                    LaunchedEffect(Unit) { activeSheet = null }
                    Spacer(Modifier)
                }
                else -> Spacer(Modifier)
            }
        }
    }

    BackHandler(enabled = activeSheet != null) {
        activeSheet = null
    }
}

// ============================================================
// Sheet 类型枚举
// ============================================================

enum class SheetType {
    BASIC_INFO, PERSONALITY_TYPE, PERSONALITY_PARAMS, EMOTION_BOUNDARY,
    SPEAKING_STYLE, EMOTION_STYLE, REFERENCE_IMAGES, PREVIEW
}

// ============================================================
// 顶栏
// ============================================================

@Composable
private fun TopBar(title: String, onBack: () -> Unit, onPreview: () -> Unit) {
    Surface(
        color = MorandiColors.Surface,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .height(52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("← 返回", color = MorandiColors.Primary, fontWeight = FontWeight.Medium)
            }
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = MorandiColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            TextButton(onClick = onPreview) {
                Text("预览", color = MorandiColors.Primary, fontWeight = FontWeight.Medium)
            }
        }
    }
}

// ============================================================
// 头像卡片
// ============================================================

@Composable
private fun AvatarCard(avatarPath: String?, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MorandiColors.Surface,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(MorandiColors.PrimaryLight, MorandiColors.Primary)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (avatarPath != null) {
                    AsyncImage(
                        model = File(avatarPath),
                        contentDescription = "头像",
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text("📷", fontSize = 24.sp)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("角色头像", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = MorandiColors.TextPrimary)
                Text("点击更换头像", fontSize = 12.sp, color = MorandiColors.TextSecondary)
            }
        }
    }
}

// ============================================================
// 配置卡片
// ============================================================

@Composable
private fun ConfigCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color = MorandiColors.Primary,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MorandiColors.Surface,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 图标圆
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = tint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = MorandiColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Icon(
                PersonalityIcons.ChevronRight,
                contentDescription = "展开",
                tint = MorandiColors.TextHint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

// ============================================================
// 通用底部弹窗布局
// ============================================================

@Composable
fun SheetScaffold(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MorandiColors.Surface,
        shadowElevation = 16.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            // 顶部把手
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MorandiColors.Divider)
            )

            // 标题行
            Row(
                modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    color = MorandiColors.TextPrimary
                )
                TextButton(onClick = onDismiss) {
                    Text("取消", color = MorandiColors.TextSecondary, fontSize = 14.sp)
                }
            }

            Divider(color = MorandiColors.Divider, thickness = 0.5.dp)

            // 内容
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
                    .heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content
            )

            // 底部确认按钮
            Button(
                onClick = onConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .height(44.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MorandiColors.Primary)
            ) {
                Text("确定", fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
        }
    }
}

// ============================================================
// Sheet: 基本信息
// ============================================================

@Composable
fun BasicInfoSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(config.name) }
    var description by remember { mutableStateOf(config.description) }
    var background by remember { mutableStateOf(config.background) }

    SheetScaffold("基本信息", onDismiss, {
        onConfirm(config.copy(
            name = name.ifBlank { "未命名角色" },
            description = description,
            background = background
        ))
    }) {
        LabeledField("名称") {
            OutlinedTextField(value = name, onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(), singleLine = true)
        }
        LabeledField("描述") {
            OutlinedTextField(value = description, onValueChange = { description = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                colors = outlinedFieldColors(), maxLines = 2)
        }
        LabeledField("背景故事") {
            OutlinedTextField(value = background, onValueChange = { background = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                shape = RoundedCornerShape(12.dp), colors = outlinedFieldColors(), maxLines = 5)
        }
    }
}

// ============================================================
// Sheet: 性格类型
// ============================================================

@Composable
fun PersonalityTypeSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var localConfig by remember { mutableStateOf(config) }

    SheetScaffold("性格类型", onDismiss, { onConfirm(localConfig) }) {
        Text("选择预设模板，快速设定角色性格", fontSize = 13.sp, color = MorandiColors.TextSecondary)

        val presets = listOf(
            "温柔姐姐" to PersonalityType.WARM_SISTER,
            "活泼可爱" to PersonalityType.PLAYFUL_CUTE,
            "冷淡酷" to PersonalityType.COLD_COOL,
            "成熟导师" to PersonalityType.MATURE_MENTOR,
            "粘人撒娇" to PersonalityType.NEEDY_CLINGY
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().wrapContentHeight()) {
            presets.forEach { (name, _) ->
                val preset = RolePersonalityConfig.PRESETS[name]
                val isSelected = preset != null && matchesPreset(localConfig, preset)
                MorandiChip(
                    text = name,
                    selected = isSelected,
                    onClick = {
                        if (preset != null) {
                            localConfig = localConfig.copy(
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
                    }
                )
            }
            MorandiChip(
                text = "自定义",
                selected = presets.none { (name, _) -> RolePersonalityConfig.PRESETS[name]?.let { p -> matchesPreset(localConfig, p) } == true },
                onClick = { /* 自定义模式，不应用预设 */ }
            )
        }
    }
}

// ============================================================
// Sheet: 性格参数
// ============================================================

@Composable
fun PersonalityParamsSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var warmth by remember { mutableStateOf(config.warmthLevel) }
    var liveliness by remember { mutableStateOf(config.livelinessLevel) }
    var maturity by remember { mutableStateOf(config.maturityLevel) }
    var proactiveness by remember { mutableStateOf(config.proactiveness) }
    var careStyle by remember { mutableStateOf(config.careStyle) }

    SheetScaffold("性格参数", onDismiss, {
        onConfirm(config.copy(
            warmthLevel = warmth,
            livelinessLevel = liveliness,
            maturityLevel = maturity,
            proactiveness = proactiveness,
            careStyle = careStyle
        ))
    }) {
        ParamSlider("温柔程度", "决定角色的亲和力", warmth, "冷淡疏远", "温柔体贴", MorandiColors.Primary) { warmth = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider("活泼程度", "决定角色的活跃度", liveliness, "沉稳内敛", "活泼外向", MorandiColors.Secondary) { liveliness = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider("成熟程度", "决定角色的稳重感", maturity, "可爱撒娇", "成熟稳重", MorandiColors.AccentWarm) { maturity = (it / 5 * 5).toInt().coerceIn(0, 100) }
        ParamSlider("关心主动性", "决定角色的主动程度", proactiveness, "被动回应", "主动关心", MorandiColors.CaringTint) { proactiveness = (it / 5 * 5).toInt().coerceIn(0, 100) }

        // 关心风格
        Text("关心风格", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().wrapContentHeight()) {
            listOf("主动关心" to CareStyleType.PROACTIVE, "适度关心" to CareStyleType.MODERATE,
                   "被动回应" to CareStyleType.RESPONSIVE, "不主动关心" to CareStyleType.NONE).forEach { (label, type) ->
                MorandiChip(text = label, selected = careStyle == type, onClick = { careStyle = type })
            }
        }
    }
}

// ============================================================
// Sheet: 情感边界
// ============================================================

@Composable
fun EmotionBoundarySheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var canAnger by remember { mutableStateOf(config.canExpressAnger) }
    var canSadness by remember { mutableStateOf(config.canExpressSadness) }
    var canVulnerability by remember { mutableStateOf(config.canExpressVulnerability) }

    SheetScaffold("情感边界", onDismiss, {
        onConfirm(config.copy(canExpressAnger = canAnger, canExpressSadness = canSadness, canExpressVulnerability = canVulnerability))
    }) {
        Text("选择角色可以自然表达的情绪", fontSize = 13.sp, color = MorandiColors.TextSecondary)
        EmotionSwitch("可以表达愤怒", "生气时可以冷淡或表达不满", canAnger, MorandiColors.AngryTint) { canAnger = it }
        EmotionSwitch("可以表达悲伤", "难过时可以低落或沉默", canSadness, MorandiColors.SadTint) { canSadness = it }
        EmotionSwitch("可以表达脆弱", "可以撒娇或展现依赖", canVulnerability, MorandiColors.HappyTint) { canVulnerability = it }
    }
}

// ============================================================
// Sheet: 说话风格
// ============================================================

@Composable
fun SpeakingStyleSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var toneKeywords by remember { mutableStateOf(config.toneKeywords.joinToString(" ")) }
    var catchphrases by remember { mutableStateOf(config.catchphrases.joinToString(" ")) }
    var responseLength by remember { mutableStateOf(config.responseLength) }
    var useEmoji by remember { mutableStateOf(config.useEmoji) }

    SheetScaffold("说话风格", onDismiss, {
        onConfirm(config.copy(
            toneKeywords = toneKeywords.split(Regex("\\s+")).filter { it.isNotBlank() },
            catchphrases = catchphrases.split(Regex("\\s+")).filter { it.isNotBlank() },
            responseLength = responseLength,
            useEmoji = useEmoji
        ))
    }) {
        LabeledField("常用语气词", hint = "用空格分隔，如：嗯 好的 呢") {
            OutlinedTextField(value = toneKeywords, onValueChange = { toneKeywords = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = outlinedFieldColors(), singleLine = true)
        }
        LabeledField("口头禅", hint = "标志性用语，如：哼 才不是呢") {
            OutlinedTextField(value = catchphrases, onValueChange = { catchphrases = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = outlinedFieldColors(), singleLine = true)
        }
        LabeledField("回复长度") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("简短" to ResponseLengthType.SHORT, "适中" to ResponseLengthType.MEDIUM, "详细" to ResponseLengthType.LONG).forEach { (label, type) ->
                    MorandiChip(text = label, selected = responseLength == type, onClick = { responseLength = type })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("使用 Emoji", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                Text("开启后可在情绪风格中设置频率", fontSize = 11.sp, color = MorandiColors.TextSecondary)
            }
            Switch(checked = useEmoji, onCheckedChange = { useEmoji = it },
                colors = SwitchDefaults.colors(checkedTrackColor = MorandiColors.Primary, checkedThumbColor = MorandiColors.Surface))
        }
    }
}

// ============================================================
// Sheet: 情绪风格
// ============================================================

@Composable
fun EmotionStyleSheet(
    config: RolePersonalityConfig,
    onConfirm: (RolePersonalityConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var localConfig by remember { mutableStateOf(config) }
    var currentEmotion by remember { mutableStateOf("happy") }

    val currentStyle = when (currentEmotion) {
        "happy" -> localConfig.happyStyle
        "sad" -> localConfig.sadStyle
        "angry" -> localConfig.angryStyle
        "caring" -> localConfig.caringStyle
        else -> localConfig.happyStyle
    }

    var responseStyle by remember(currentEmotion) { mutableStateOf(currentStyle.responseStyle) }
    var toneKw by remember(currentEmotion) { mutableStateOf(currentStyle.toneKeywords.joinToString(" ")) }
    var emojiFreq by remember(currentEmotion) { mutableStateOf(currentStyle.emojiFrequency) }

    // 切换前保存
    fun saveCurrentEdit() {
        val newStyle = EmotionStyleConfig(
            toneKeywords = toneKw.split(Regex("\\s+")).filter { it.isNotBlank() },
            responseStyle = responseStyle,
            emojiFrequency = emojiFreq
        )
        localConfig = when (currentEmotion) {
            "happy" -> localConfig.copy(happyStyle = newStyle)
            "sad" -> localConfig.copy(sadStyle = newStyle)
            "angry" -> localConfig.copy(angryStyle = newStyle)
            "caring" -> localConfig.copy(caringStyle = newStyle)
            else -> localConfig
        }
    }

    val emotionTint = when (currentEmotion) {
        "happy" -> MorandiColors.HappyTint
        "sad" -> MorandiColors.SadTint
        "angry" -> MorandiColors.AngryTint
        "caring" -> MorandiColors.CaringTint
        else -> MorandiColors.PrimaryLight
    }

    SheetScaffold("情绪风格", onDismiss, {
        saveCurrentEdit()
        onConfirm(localConfig)
    }) {
        // 情绪切换芯片
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().wrapContentHeight()) {
            listOf("开心" to "happy", "难过" to "sad", "生气" to "angry", "安慰" to "caring").forEach { (label, key) ->
                MorandiChip(text = label, selected = currentEmotion == key,
                    tint = if (currentEmotion == key) emotionTint else MorandiColors.Primary,
                    onClick = {
                        saveCurrentEdit()
                        currentEmotion = key
                    }
                )
            }
        }

        LabeledField("回复风格") {
            OutlinedTextField(value = responseStyle, onValueChange = { responseStyle = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = outlinedFieldColors(), singleLine = true)
        }
        LabeledField("语气词") {
            OutlinedTextField(value = toneKw, onValueChange = { toneKw = it },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = outlinedFieldColors(), singleLine = true)
        }
        LabeledField("Emoji 频率") {
            Column {
                Slider(value = emojiFreq.toFloat(), onValueChange = { emojiFreq = it.toInt() },
                    valueRange = 0f..100f, steps = 19,
                    colors = SliderDefaults.colors(thumbColor = emotionTint, activeTrackColor = emotionTint, inactiveTrackColor = MorandiColors.SliderTrack))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("从不", fontSize = 11.sp, color = MorandiColors.TextHint)
                    Text("$emojiFreq%", fontSize = 13.sp, color = MorandiColors.TextPrimary, fontWeight = FontWeight.Medium)
                    Text("频繁", fontSize = 11.sp, color = MorandiColors.TextHint)
                }
            }
        }
    }
}

// ============================================================
// Sheet: 预览
// ============================================================

@Composable
fun PreviewSheet(config: RolePersonalityConfig, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MorandiColors.Surface,
        shadowElevation = 16.dp,
        modifier = Modifier.fillMaxWidth().fillMaxHeight(0.7f)
    ) {
        Column {
            Box(Modifier.padding(top = 12.dp).align(Alignment.CenterHorizontally)
                .width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(MorandiColors.Divider))
            Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("角色设定预览", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = MorandiColors.TextPrimary)
                TextButton(onClick = onDismiss) { Text("关闭", color = MorandiColors.TextSecondary) }
            }
            Divider(color = MorandiColors.Divider, thickness = 0.5.dp)
            val scroll = rememberScrollState()
            Text(
                text = config.generatePromptTemplate(),
                modifier = Modifier.verticalScroll(scroll).padding(20.dp),
                fontSize = 13.sp, color = MorandiColors.TextPrimary, lineHeight = 20.sp
            )
        }
    }
}

// ============================================================
// 通用组件
// ============================================================

@Composable
fun LabeledField(label: String, hint: String? = null, content: @Composable () -> Unit) {
    Column {
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
        if (hint != null) Text(hint, fontSize = 11.sp, color = MorandiColors.TextSecondary)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
fun MorandiChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    tint: Color = MorandiColors.Primary
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) tint else MorandiColors.ChipUnselectedBg,
        border = if (!selected) ButtonDefaults.outlinedButtonBorder else null,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = if (selected) Color.White else MorandiColors.TextSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

@Composable
fun ParamSlider(
    label: String,
    description: String,
    value: Int,
    lowLabel: String,
    highLabel: String,
    tint: Color,
    onValueChange: (Float) -> Unit
) {
    Surface(shape = RoundedCornerShape(12.dp), color = MorandiColors.SurfaceVariant) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                    Text(description, fontSize = 11.sp, color = MorandiColors.TextSecondary)
                }
                Text("$value%", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = tint)
            }
            Slider(value = value.toFloat(), onValueChange = onValueChange,
                valueRange = 0f..100f, steps = 19,
                colors = SliderDefaults.colors(thumbColor = tint, activeTrackColor = tint, inactiveTrackColor = MorandiColors.SliderTrack))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(lowLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
                Text(highLabel, fontSize = 11.sp, color = MorandiColors.TextHint)
            }
        }
    }
}

@Composable
fun EmotionSwitch(label: String, description: String, checked: Boolean, tint: Color, onCheckedChange: (Boolean) -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MorandiColors.SurfaceVariant) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                Text(description, fontSize = 11.sp, color = MorandiColors.TextSecondary)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedTrackColor = tint, checkedThumbColor = MorandiColors.Surface))
        }
    }
}

@Composable
fun outlinedFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MorandiColors.Primary,
    unfocusedBorderColor = MorandiColors.Divider,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = MorandiColors.SurfaceVariant,
    cursorColor = MorandiColors.Primary
)

// ============================================================
// 图标
// ============================================================

object PersonalityIcons {
    val Person = Icons.Outlined.Person
    val Heart = Icons.Outlined.FavoriteBorder
    val Star = Icons.Outlined.StarBorder
    val Mood = Icons.Outlined.Mood
    val Chat = Icons.Outlined.ChatBubbleOutline
    val Emotion = Icons.Outlined.EmojiEmotions
    val Image = Icons.Outlined.Image
    val ChevronRight = Icons.Outlined.ChevronRight
}

// ============================================================
// 工具函数
// ============================================================

private fun matchesPreset(config: RolePersonalityConfig, preset: RolePersonalityConfig): Boolean {
    return config.personalityType == preset.personalityType &&
           abs(config.warmthLevel - preset.warmthLevel) <= 5 &&
           abs(config.livelinessLevel - preset.livelinessLevel) <= 5 &&
           abs(config.maturityLevel - preset.maturityLevel) <= 5 &&
           abs(config.proactiveness - preset.proactiveness) <= 5
}

private fun parseFromPromptTemplate(role: com.example.chat.core.role.BotRole, gson: Gson): RolePersonalityConfig {
    val parser = PersonalityParser()
    val parsedPersonality = parser.parse(role.promptTemplate)
    val existingConfig = if (!role.personalityConfigJson.isNullOrEmpty()) {
        try { gson.fromJson(role.personalityConfigJson, RolePersonalityConfig::class.java) } catch (_: Exception) { null }
    } else null
    return RolePersonalityConfig.fromParsedPersonality(
        name = role.name, description = role.description,
        promptTemplate = role.promptTemplate, parsed = parsedPersonality, existingConfig = existingConfig
    )
}
