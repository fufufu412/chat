package com.example.chat.ui.chat.widget

/**
 * 工具名 → 友好显示信息映射
 *
 * 为灵动岛提供中文友好的工具描述和分类信息。
 */
object ToolDisplayInfo {

    data class DisplayInfo(
        val title: String,      // 友好描述，如 "正在启动应用"
        val category: String    // 分类标签，如 "应用管理"
    )

    private val toolMap = mapOf(
        // 应用管理
        "launchApp" to DisplayInfo("正在启动应用", "应用管理"),
        "openAppSettings" to DisplayInfo("打开应用设置", "应用管理"),
        "getInstalledApps" to DisplayInfo("获取应用列表", "应用管理"),
        "getAppInfo" to DisplayInfo("查询应用信息", "应用管理"),
        "uninstallApp" to DisplayInfo("卸载应用", "应用管理"),
        "isAppInstalled" to DisplayInfo("检查应用安装", "应用管理"),
        "getAppPermissions" to DisplayInfo("查询应用权限", "应用管理"),

        // 提醒与定时
        "createOneTimeReminder" to DisplayInfo("创建提醒", "定时提醒"),
        "createDailyReminder" to DisplayInfo("创建每日提醒", "定时提醒"),
        "createIntervalReminder" to DisplayInfo("创建间隔提醒", "定时提醒"),
        "cancelReminder" to DisplayInfo("取消提醒", "定时提醒"),

        // 屏幕感知
        "captureScreen" to DisplayInfo("正在截屏", "屏幕感知"),
        "analyzeImage" to DisplayInfo("分析屏幕内容", "屏幕感知"),

        // Shell 交互
        "tap" to DisplayInfo("点击屏幕", "设备操控"),
        "longPress" to DisplayInfo("长按屏幕", "设备操控"),
        "swipe" to DisplayInfo("滑动屏幕", "设备操控"),
        "inputText" to DisplayInfo("输入文本", "设备操控"),
        "keyEvent" to DisplayInfo("发送按键", "设备操控"),
        "startActivity" to DisplayInfo("启动页面", "设备操控"),
        "executeCommand" to DisplayInfo("执行命令", "设备操控"),

        // 信息获取
        "getLatestNews" to DisplayInfo("获取最新新闻", "信息获取"),
        "getSportsNews" to DisplayInfo("获取体育新闻", "信息获取"),
        "getTechNews" to DisplayInfo("获取科技新闻", "信息获取"),
        "getEntertainmentNews" to DisplayInfo("获取娱乐新闻", "信息获取"),
        "getHealthNews" to DisplayInfo("获取健康新闻", "信息获取"),
        "getBusinessNews" to DisplayInfo("获取财经新闻", "信息获取"),
        "getLocation" to DisplayInfo("获取位置", "信息获取"),

        // 编排器动作
        "spawn_agent" to DisplayInfo("分派子任务", "任务编排"),
        "spawn_parallel" to DisplayInfo("并行执行任务", "任务编排")
    )

    /**
     * 根据工具名获取友好显示信息
     */
    fun getDisplayInfo(toolName: String): DisplayInfo {
        return toolMap[toolName] ?: DisplayInfo(
            title = formatUnknownTool(toolName),
            category = "工具调用"
        )
    }

    /**
     * 构建灵动岛标题行: 友好描述
     */
    fun getTitle(toolName: String): String {
        return getDisplayInfo(toolName).title
    }

    /**
     * 构建灵动岛副标题行: 分类 · 工具名
     */
    fun getSubtitle(toolName: String): String {
        val info = getDisplayInfo(toolName)
        return "${info.category} · $toolName"
    }

    /**
     * 格式化未知工具名为可读形式
     */
    private fun formatUnknownTool(name: String): String {
        // MCP 工具名通常带下划线或连字符
        val readable = name
            .replace("_", " ")
            .replace("-", " ")
            .replace("([a-z])([A-Z])".toRegex(), "$1 $2")
            .trim()
        return if (readable.length > 15) readable.take(15) + "…" else readable
    }
}
