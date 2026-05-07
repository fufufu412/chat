package com.example.chat.infra.localtool

import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.FunctionDefinition

/**
 * 设备控制工具提供者
 * 提供本机操作相关的工具定义，用于 Function Calling
 */
object DeviceControlToolProvider {

    /**
     * 获取所有设备控制工具定义
     */
    fun getDeviceControlTools(): List<ToolDefinition> {
        return listOf(
            launchAppTool(),
            openAppSettingsTool(),
            getInstalledAppsTool(),
            getAppInfoTool(),
            uninstallAppTool(),
            isAppInstalledTool(),
            getAppPermissionsTool(),
            createReminderTool(),
            createDailyReminderTool(),
            createIntervalReminderTool(),
            cancelReminderTool()
        )
    }

    /**
     * 启动指定应用
     */
    private fun launchAppTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "launchApp",
            description = "启动指定的应用。注意：仅支持打开已安装的应用。参数：packageName (应用包名，如 com.tencent.mm 是微信，com.android.settings 是设置)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "应用包名，如 com.tencent.mm 是微信，com.android.settings 是设置"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 打开应用详情设置页面
     */
    private fun openAppSettingsTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "openAppSettings",
            description = "打开指定应用的详情设置页面，可用于查看权限、卸载应用等。参数：packageName (应用包名)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "应用包名"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 获取已安装应用列表
     */
    private fun getInstalledAppsTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "getInstalledApps",
            description = "获取设备上所有已安装的应用列表，返回每个应用的包名、版本名、应用名称等信息",
            parameters = mapOf(
                "type" to "object",
                "properties" to emptyMap<String, Any>(),
                "required" to emptyList<String>()
            )
        )
    )

    /**
     * 获取指定应用信息
     */
    private fun getAppInfoTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "getAppInfo",
            description = "获取指定应用的信息，包括版本名、版本号、应用名称、是否为系统应用等",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "应用包名，如 com.tencent.mm 是微信"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 卸载指定应用
     */
    private fun uninstallAppTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "uninstallApp",
            description = "卸载指定应用，会跳转到系统卸载界面确认后卸载",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "要卸载的应用包名"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 检查应用是否已安装
     */
    private fun isAppInstalledTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "isAppInstalled",
            description = "检查指定应用是否已安装在设备上",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "应用包名"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 获取应用权限列表
     */
    private fun getAppPermissionsTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "getAppPermissions",
            description = "获取指定应用请求的所有权限列表",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "packageName" to mapOf(
                        "type" to "string",
                        "description" to "应用包名"
                    )
                ),
                "required" to listOf("packageName")
            )
        )
    )

    /**
     * 创建一次性提醒
     */
    private fun createReminderTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "createOneTimeReminder",
            description = "创建一次性提醒。当用户说'提醒我XXX时候做XXX'、'帮我记一下XXX时间要XXX'等时调用。参数：title(提醒标题), description(提醒描述，可选), triggerTime(触发时间，ISO8601格式如2024-01-15T14:30:00或时间戳毫秒), prompt(提醒触发时要执行的内容或消息)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "title" to mapOf(
                        "type" to "string",
                        "description" to "提醒标题，如'开会'、'吃药'"
                    ),
                    "description" to mapOf(
                        "type" to "string",
                        "description" to "提醒详细描述（可选）"
                    ),
                    "triggerTime" to mapOf(
                        "type" to "string",
                        "description" to "触发时间，支持ISO8601格式(yyyy-MM-ddTHH:mm:ss)或时间戳毫秒，如2024-01-15T14:30:00"
                    ),
                    "prompt" to mapOf(
                        "type" to "string",
                        "description" to "提醒触发时要执行的内容或消息，如'该开会了，记得带笔记本'"
                    )
                ),
                "required" to listOf("title", "triggerTime", "prompt")
            )
        )
    )

    /**
     * 创建每日提醒
     */
    private fun createDailyReminderTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "createDailyReminder",
            description = "创建每日重复提醒。当用户说'每天XXX时候提醒我XXX'、'每天早上XXX叫我'等时调用。参数：title(提醒标题), description(提醒描述，可选), times(触发时间列表，HH:mm格式如[\"08:30\", \"18:00\"]), prompt(提醒触发时要执行的内容)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "title" to mapOf(
                        "type" to "string",
                        "description" to "提醒标题"
                    ),
                    "description" to mapOf(
                        "type" to "string",
                        "description" to "提醒详细描述（可选）"
                    ),
                    "times" to mapOf(
                        "type" to "array",
                        "items" to mapOf("type" to "string"),
                        "description" to "触发时间列表，HH:mm格式，如[\"08:30\", \"18:00\"]"
                    ),
                    "prompt" to mapOf(
                        "type" to "string",
                        "description" to "提醒触发时要执行的内容或消息"
                    )
                ),
                "required" to listOf("title", "times", "prompt")
            )
        )
    )

    /**
     * 创建间隔提醒
     */
    private fun createIntervalReminderTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "createIntervalReminder",
            description = "创建间隔提醒。当用户说'每隔XXX提醒我一次'、'每XXX分钟提醒我'等时调用。参数：title(提醒标题), description(提醒描述，可选), intervalMinutes(间隔分钟数), prompt(提醒触发时要执行的内容)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "title" to mapOf(
                        "type" to "string",
                        "description" to "提醒标题"
                    ),
                    "description" to mapOf(
                        "type" to "string",
                        "description" to "提醒详细描述（可选）"
                    ),
                    "intervalMinutes" to mapOf(
                        "type" to "integer",
                        "description" to "间隔分钟数，最小为1"
                    ),
                    "prompt" to mapOf(
                        "type" to "string",
                        "description" to "提醒触发时要执行的内容或消息"
                    )
                ),
                "required" to listOf("title", "intervalMinutes", "prompt")
            )
        )
    )

    /**
     * 取消提醒
     */
    private fun cancelReminderTool() = ToolDefinition(
        function = FunctionDefinition(
            name = "cancelReminder",
            description = "取消已创建的提醒。当用户说'取消提醒'、'删除定时任务'等时调用。参数：ruleId(规则ID)",
            parameters = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "ruleId" to mapOf(
                        "type" to "string",
                        "description" to "要取消的提醒规则ID"
                    )
                ),
                "required" to listOf("ruleId")
            )
        )
    )

    /**
     * 根据工具名获取工具定义
     */
    fun getToolByName(name: String): ToolDefinition? {
        return getDeviceControlTools().find { it.function.name == name }
    }

    /**
     * 设备控制工具名称集合
     */
    val DEVICE_CONTROL_TOOL_NAMES = setOf(
        "launchApp",
        "openAppSettings",
        "getInstalledApps",
        "getAppInfo",
        "uninstallApp",
        "isAppInstalled",
        "getAppPermissions",
        "createOneTimeReminder",
        "createDailyReminder",
        "createIntervalReminder",
        "cancelReminder"
    )
}