package com.example.chat.ui.role.config

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.role.config.theme.PersonalityTheme
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 角色人格配置 Activity
 *
 * 入口：使用 setContent 启动 Compose UI。
 * 实际的 UI 逻辑拆分到：
 *  - theme/          — 主题/颜色
 *  - components/     — 通用组件（卡片、Chip、滑块、输入框等）
 *  - sheets/         — 8 个底部弹窗（含参考图）
 *  - util/           — 工具函数
 *  - PersonalityConfigScreen.kt — 主屏幕 Composable
 */
@AndroidEntryPoint
class RolePersonalityConfigActivity : ComponentActivity() {

    @Inject lateinit var roleManager: RoleManager
    @Inject lateinit var gson: Gson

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
