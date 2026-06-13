package com.example.chat.ui.role.config

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.role.config.theme.PersonalityTheme
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

/**
 * 角色人格配置 Activity
 *
 * 入口：使用 setContent 启动 Compose UI。
 * 实际的 UI 逻辑拆分到：
 *  - theme/          — 主题/颜色
 *  - components/     — 通用组件（卡片、Chip、滑块、输入框等）
 *  - sheets/         — 7 个底部弹窗
 *  - util/           — 工具函数
 *  - PersonalityConfigScreen.kt — 主屏幕 Composable
 */
@AndroidEntryPoint
class RolePersonalityConfigActivity : ComponentActivity() {

    @Inject lateinit var roleManager: RoleManager
    @Inject lateinit var gson: Gson

    /**
     * 头像选择器 — 在 Activity 层注册，Composable 通过引用调用
     */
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
        } catch (_: Exception) {
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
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
