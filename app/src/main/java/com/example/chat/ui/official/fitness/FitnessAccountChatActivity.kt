package com.example.chat.ui.official.fitness

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.cli.core.ToolResult
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.security.AuthOutcome
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.service.fitness.FitnessNotificationService
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.components.AuthDialogHelper
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.official.fitness.components.*
import com.example.chat.ui.official.fitness.theme.FitnessColors
import com.example.chat.ui.official.fitness.theme.FitnessTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject
import androidx.core.net.toUri

@AndroidEntryPoint
class FitnessAccountChatActivity : FragmentActivity() {

    @Inject
    lateinit var fitnessService: FitnessService

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var llmProviderFactory: LLMProviderFactory

    // LocalToolCenter 实例
    private val toolCenter: LocalToolCenter by lazy { LocalToolCenter.getInstance(this, llmProviderFactory, preferencesStorage) }

    // UI 状态
    private var fitnessData by mutableStateOf<FitnessData?>(null)
    private var weeklyStats by mutableStateOf<WeeklyStats?>(null)
    private var isLoading by mutableStateOf(true)
    private var hasPermission by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 设置 Activity 提供者
        toolCenter.setActivityProvider { this }

        // 设置授权回调 - 使用公共授权对话框
        toolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            showAuthorizationDialog(operation, targetPackage, onResult)
        }

        // 启动运动健康前台服务
        startFitnessNotificationService()

        setContent {
            FitnessTheme {
                if (isLoading) {
                    // 加载状态
                    LoadingContent()
                } else if (!hasPermission) {
                    // 权限提示
                    PermissionRequiredContent(
                        onGrantPermission = { openAppSettings() }
                    )
                } else {
                    // 主内容
                    HealthDashboardScreen(
                        steps = fitnessData?.steps ?: 0,
                        stepGoal = fitnessData?.stepGoal ?: 10000,
                        distance = fitnessData?.distance ?: 0f,
                        calories = fitnessData?.calories ?: 0,
                        activeMinutes = fitnessData?.activeMinutes ?: 0,
                        weeklySteps = weeklyStats?.dailySteps ?: emptyList(),
                        weeklyTotalSteps = weeklyStats?.totalSteps ?: 0,
                        weeklyAverageSteps = weeklyStats?.averageSteps ?: 0,
                        healthAdvices = getDefaultHealthAdvices(),
                        onBackClick = { finish() },
                        onAdviceClick = { advice -> handleAdviceClick(advice) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        loadFitnessData()
    }

    /**
     * 显示授权对话框 - 使用公共组件
     */
    private fun showAuthorizationDialog(
        operation: DangerousOperation,
        targetPackage: String?,
        onResult: (AuthOutcome) -> Unit
    ) {
        val appName = getAppNameFromPackage(targetPackage)
        val operationName = toolCenter.getOperationName(operation)
        val description = toolCenter.getDangerousOperationDescription(operation)

        val config = AuthDialogConfig(
            title = "$operationName 授权",
            message = if (appName != null) {
                "即将打开「$appName」应用\n$description"
            } else {
                "$description"
            },
            iconRes = R.drawable.ic_shield,
            confirmText = "确认打开",
            cancelText = "取消"
        )

        AuthDialogHelper.show(
            context = this,
            config = config,
            onConfirm = { rememberToday -> onResult(AuthOutcome(granted = true, rememberToday = rememberToday)) },
            onCancel = { onResult(AuthOutcome(granted = false)) }
        )
    }

    /**
     * 从包名获取应用名称
     */
    private fun getAppNameFromPackage(packageName: String?): String? {
        if (packageName == null) return null
        return try {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            when (packageName) {
                "com.gotokeep.keep" -> "Keep"
                "com.midea.vm.washer" -> "U净"
                else -> null
            }
        }
    }

    /**
     * 处理健康建议点击 - 使用阻塞式授权调用
     */
    private fun handleAdviceClick(advice: HealthAdvice) {
        val packageName = advice.packageName
        if (packageName == null) {
            ToastTop.show(findViewById(android.R.id.content), "暂无关联应用")
            return
        }

        lifecycleScope.launch {
            // 使用阻塞式授权调用
            val result = toolCenter.callByMethodNameSuspend(
                methodName = "launchApp",
                args = mapOf("packageName" to packageName),
                roleId = null,  // 官方账号 fitness 场景不绑角色，授权走"无角色"维度
            )

            when (result) {
                is ToolResult.Success -> {
                    if (result.value == true) {
                        // 启动成功
                    } else {
                        // 启动失败，尝试应用商店
                        openAppStore(packageName, advice.title)
                    }
                }
                is ToolResult.Error -> {
                    // 用户取消授权时不显示错误提示
                    if (result.message?.contains("Authorization denied") == true) {
                        // 用户主动取消，静默处理
                        return@launch
                    }
                    // 错误处理
                    if (result.message?.contains("not found") == true ||
                        result.message?.contains("Package not found") == true) {
                        // 应用未安装，跳转应用商店
                        openAppStore(packageName, advice.title)
                    } else {
                        ToastTop.show(findViewById(android.R.id.content), "无法打开 ${advice.title}: ${result.message}")
                    }
                }
                is ToolResult.PendingAuthorization -> {
                    // 不应该到达这里，因为已经在 suspend 函数中处理了授权
                }
            }
        }
    }

    /**
     * 打开应用商店
     */
    private fun openAppStore(packageName: String, title: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = "market://details?id=$packageName".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            // 应用商店不可用，跳转浏览器
            try {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    data = "https://play.google.com/store/apps/details?id=$packageName".toUri()
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            } catch (e2: Exception) {
                ToastTop.show(findViewById(android.R.id.content), "请安装 $title 相关应用")
            }
        }
    }

    private fun loadFitnessData() {
        lifecycleScope.launch {
            // 检查权限
            if (!fitnessService.hasActivityRecognitionPermission()) {
                isLoading = false
                hasPermission = false
                return@launch
            }

            hasPermission = true

            // 获取今日数据
            val todayResult = fitnessService.getTodayFitnessData()
            // 获取周统计
            val weeklyResult = fitnessService.getWeeklyStats()

            todayResult.onSuccess { data ->
                fitnessData = data
                weeklyResult.onSuccess { stats ->
                    weeklyStats = stats
                }
                // 保存预览
                preferencesStorage.latestFitnessPreview = "今日 ${data.steps} 步"
            }

            isLoading = false
        }
    }

    private fun openAppSettings() {
        try {
            val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (e: Exception) {
            // 忽略
        }
    }

    /**
     * 启动运动健康前台服务
     */
    private fun startFitnessNotificationService() {
        // 启动服务
        FitnessNotificationService.start(this)

        // 检查并请求电池优化豁免
        if (!FitnessNotificationService.isBatteryOptimizationIgnored(this)) {
            FitnessNotificationService.requestBatteryOptimizationIgnored(this)
        }
    }
}

/**
 * 获取默认健康建议列表
 */
fun getDefaultHealthAdvices(): List<HealthAdvice> {
    return listOf(
        HealthAdvice(
            title = "保持运动",
            content = "每天步行10000步，有助于保持健康体重和心血管健康。",
            iconType = AdviceIconType.WALK,
            iconColor = FitnessColors.Primary,
            packageName = "com.gotokeep.keep"  // Keep 运动应用
        ),
        HealthAdvice(
            title = "多喝水",
            content = "每天饮用8杯水，保持身体水分平衡，促进新陈代谢。",
            iconType = AdviceIconType.WATER,
            iconColor = androidx.compose.ui.graphics.Color(0xFF64B5F6),
            packageName = "com.midea.vm.washer"  // U净 应用
        ),
        HealthAdvice(
            title = "规律作息",
            content = "保持7-8小时睡眠，早睡早起，让身体充分休息恢复。",
            iconType = AdviceIconType.SLEEP,
            iconColor = androidx.compose.ui.graphics.Color(0xFF9575CD)
        )
    )
}