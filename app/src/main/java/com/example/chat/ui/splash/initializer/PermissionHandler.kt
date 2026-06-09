package com.example.chat.ui.splash.initializer

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AlarmManager
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.util.Log
import android.view.LayoutInflater
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.components.AuthDialogHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 权限项数据类
 */
data class PermissionItem(
    val type: PermissionType,
    val name: String,
    val description: String,
    @DrawableRes val iconRes: Int,
    val isGranted: Boolean
)

enum class PermissionType {
    ACTIVITY_RECOGNITION,
    EXACT_ALARM,
    OVERLAY,
    LOCATION,
    ACCESSIBILITY,
    ALL_FILES_ACCESS
}

/**
 * 权限处理器
 *
 * 负责应用启动时的权限检查和请求，支持：
 * - 健身运动权限（Android 10+）
 * - 精确闹钟权限（Android 12+）
 * - 悬浮窗权限
 * - 定位权限
 *
 * 注意：此类是 Singleton，但权限请求状态通过 Activity-scoped 参数传递，
 * 确保 Activity 销毁时不会遗留未完成的 Deferred。
 */
@Singleton
class PermissionHandler @Inject constructor() {
    companion object {
        private const val TAG = "PermissionHandler"
        const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        const val EXACT_ALARM_PERMISSION_REQUEST_CODE = 1002
        const val ACTIVITY_RECOGNITION_REQUEST_CODE = 1003

        // 默认超时时间
        private const val DEFAULT_PERMISSION_TIMEOUT_MS = 30000L
    }

    /**
     * 权限请求会话
     *
     * 与 Activity 生命周期绑定，Activity 销毁时会话自动失效
     */
    data class PermissionSession(
        val deferred: CompletableDeferred<Boolean>,
        val createdAt: Long = System.currentTimeMillis(),
        val activityHash: Int,
        var isCompleted: Boolean = false
    ) {
        fun isExpired(timeoutMs: Long = DEFAULT_PERMISSION_TIMEOUT_MS): Boolean {
            return System.currentTimeMillis() - createdAt > timeoutMs
        }
    }

    // 当前活跃的权限请求会话（Activity-scoped）
    private var currentSession: PermissionSession? = null

    /**
     * 获取或创建当前会话
     * 如果会话已过期或不属于当前 Activity，创建新会话
     */
    private fun getOrCreateSession(activityHash: Int): PermissionSession {
        val existing = currentSession
        if (existing != null && !existing.isCompleted && !existing.isExpired() && existing.activityHash == activityHash) {
            return existing
        }
        // 创建新会话
        return PermissionSession(
            deferred = CompletableDeferred(),
            activityHash = activityHash
        ).also { currentSession = it }
    }

    /**
     * 完成当前会话
     */
    private fun completeSession(result: Boolean) {
        currentSession?.let { session ->
            session.isCompleted = true
            session.deferred.complete(result)
        }
        currentSession = null
    }

    /**
     * 取消当前会话（Activity 销毁时调用）
     */
    fun cancelCurrentSession() {
        currentSession?.let { session ->
            if (!session.isCompleted) {
                Log.d(TAG, "Cancelling permission session for activity ${session.activityHash}")
                session.deferred.complete(false)
                session.isCompleted = true
            }
        }
        currentSession = null
    }

    // 合并权限请求的 Deferred（向后兼容，已废弃）
    @Deprecated("Use Activity-scoped PermissionSession instead", ReplaceWith("currentSession"))
    private var permissionsDeferred: CompletableDeferred<Boolean>? = null

    // 健身运动权限请求的 Deferred
    private var activityRecognitionDeferred: CompletableDeferred<Boolean>? = null

    // 精确闹钟权限请求的 Deferred
    private var exactAlarmDeferred: CompletableDeferred<Boolean>? = null

    // 悬浮窗权限请求的 Deferred
    private var overlayDeferred: CompletableDeferred<Boolean>? = null

    // 定位权限请求的 Deferred
    private var locationDeferred: CompletableDeferred<Boolean>? = null

    /**
     * 检查定位权限
     */
    fun hasLocationPermission(context: Context): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    /**
     * 检查健身运动权限
     */
    fun hasActivityRecognitionPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true // Android 10 以下不需要此权限
        }
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 检查精确闹钟权限
     */
    fun hasExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true // Android 12 以下不需要此权限
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    /**
     * 检查悬浮窗权限
     */
    fun hasOverlayPermission(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /**
     * 检查无障碍服务是否已启用
     */
    fun hasAccessibilityPermission(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
        return enabledServices.any {
            it.resolveInfo?.serviceInfo?.packageName == context.packageName
        }
    }

    /**
     * 检查所有文件访问权限 (Android 11+)
     */
    fun hasAllFilesAccessPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            // Android 10 及以下不需要此权限
            true
        }
    }

    /**
     * 显示健身运动权限请求对话框（阻塞式）
     * @return 用户是否授权
     */
    suspend fun showActivityRecognitionPermissionDialogBlocking(
        context: Context,
        onRequestPermission: () -> Unit
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        activityRecognitionDeferred = deferred

        withContext(Dispatchers.Main) {
            AuthDialogHelper.show(
                context = context,
                config = AuthDialogConfig(
                    title = "需要健身运动权限",
                    message = "为了提供步数统计、运动记录等功能，需要获取健身运动权限。\n\n授权后可以：\n• 记录每日步数\n• 追踪运动数据\n• 提供健康建议",
                    iconRes = R.drawable.ic_directions_run,
                    confirmText = "授权",
                    cancelText = "暂不需要"
                ),
                onConfirm = {
                    onRequestPermission()
                },
                onCancel = {
                    Log.d(TAG, "用户拒绝健身运动权限")
                    deferred.complete(false)
                },
                onDismiss = {
                    if (!deferred.isCompleted) {
                        deferred.complete(false)
                    }
                }
            )
        }

        return deferred.await()
    }

    /**
     * 显示精确闹钟权限引导对话框（阻塞式）
     * @return 用户是否授权
     */
    suspend fun showExactAlarmPermissionDialogBlocking(
        context: Context
    ): Boolean {
        if (hasExactAlarmPermission(context)) return true

        val deferred = CompletableDeferred<Boolean>()
        exactAlarmDeferred = deferred

        withContext(Dispatchers.Main) {
            AuthDialogHelper.showPermissionGuide(
                context = context,
                title = "需要精确闹钟权限",
                message = "为了让定时提醒能够准时触发，需要授权「设置精确闹钟」权限。\n\n请在设置页面中找到并开启「闹钟和提醒」权限。",
                iconRes = R.drawable.ic_timer,
                onGoSettings = {
                    openExactAlarmSettings(context)
                    // 用户去设置后，不立即完成，等待返回后检查
                },
                onLater = {
                    Log.d(TAG, "用户选择稍后设置精确闹钟权限")
                    deferred.complete(false)
                }
            )
        }

        return deferred.await()
    }

    /**
     * 检查精确闹钟权限结果（从设置页返回后调用）
     */
    fun checkExactAlarmPermissionResult(context: Context): Boolean {
        val granted = hasExactAlarmPermission(context)
        exactAlarmDeferred?.complete(granted)
        exactAlarmDeferred = null
        return granted
    }

    /**
     * 显示悬浮窗权限引导对话框（阻塞式）
     * @return 用户是否授权
     */
    suspend fun showOverlayPermissionDialogBlocking(
        context: Context
    ): Boolean {
        if (hasOverlayPermission(context)) return true

        val deferred = CompletableDeferred<Boolean>()
        overlayDeferred = deferred

        withContext(Dispatchers.Main) {
            AuthDialogHelper.showPermissionGuide(
                context = context,
                title = "需要悬浮窗权限",
                message = "为了显示语音助手悬浮窗、灵动岛等功能，需要授权「悬浮窗」权限。\n\n请在设置页面中找到并开启「显示在其他应用上层」权限。",
                iconRes = R.drawable.ic_overlay,
                onGoSettings = {
                    openOverlaySettings(context)
                },
                onLater = {
                    Log.d(TAG, "用户选择稍后设置悬浮窗权限")
                    deferred.complete(false)
                }
            )
        }

        return deferred.await()
    }

    /**
     * 打开悬浮窗设置页面
     */
    fun openOverlaySettings(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开悬浮窗设置页面: ${e.message}")
        }
    }

    /**
     * 打开无障碍服务设置页面
     */
    fun openAccessibilitySettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开无障碍设置页面: ${e.message}")
        }
    }

    /**
     * 打开所有文件访问设置页面 (Android 11+)
     */
    fun openAllFilesAccessSettings(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "无法打开所有文件访问设置页面: ${e.message}")
            // 回退到通用设置页
            try {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                context.startActivity(intent)
            } catch (e2: Exception) {
                Log.e(TAG, "无法打开通用文件访问设置页面: ${e2.message}")
            }
        }
    }

    /**
     * 检查悬浮窗权限结果（从设置页返回后调用）
     */
    fun checkOverlayPermissionResult(context: Context): Boolean {
        val granted = hasOverlayPermission(context)
        overlayDeferred?.complete(granted)
        overlayDeferred = null
        return granted
    }

    /**
     * 显示定位权限请求对话框（阻塞式）
     * @return 用户是否授权
     */
    suspend fun showLocationPermissionDialogBlocking(
        context: Context,
        onRequestPermission: () -> Unit
    ): Boolean {
        if (hasLocationPermission(context)) return true

        val deferred = CompletableDeferred<Boolean>()
        locationDeferred = deferred

        withContext(Dispatchers.Main) {
            AuthDialogHelper.show(
                context = context,
                config = AuthDialogConfig(
                    title = "需要定位权限",
                    message = "为了提供天气查询、位置提醒、导航等功能，需要获取定位权限。\n\n授权后可以：\n• 获取当地天气\n• 提供位置相关服务\n• 记录位置信息",
                    iconRes = R.drawable.ic_location,
                    confirmText = "授权",
                    cancelText = "暂不需要"
                ),
                onConfirm = {
                    onRequestPermission()
                },
                onCancel = {
                    Log.d(TAG, "用户拒绝定位权限")
                    deferred.complete(false)
                },
                onDismiss = {
                    if (!deferred.isCompleted) {
                        deferred.complete(false)
                    }
                }
            )
        }

        return deferred.await()
    }

    /**
     * 完成定位权限等待（权限结果回调时调用）
     */
    fun completeLocationPermissionResult(granted: Boolean) {
        locationDeferred?.complete(granted)
        locationDeferred = null
    }

    /**
     * 显示精确闹钟权限引导对话框
     */
    fun showExactAlarmPermissionDialog(
        context: Context,
        onGoSettings: () -> Unit
    ) {
        AuthDialogHelper.showPermissionGuide(
            context = context,
            title = "需要精确闹钟权限",
            message = "为了让定时提醒能够准时触发，需要授权「设置精确闹钟」权限。\n\n请在设置页面中找到并开启「闹钟和提醒」权限。",
            iconRes = R.drawable.ic_timer,
            onGoSettings = onGoSettings,
            onLater = {
                Log.d(TAG, "用户选择稍后设置精确闹钟权限")
            }
        )
    }

    /**
     * 打开精确闹钟设置页面
     */
    fun openExactAlarmSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开应用设置页面: ${e.message}")
        }
    }

    /**
     * 处理权限请求结果
     * @return 是否处理了该请求
     */
    fun handlePermissionResult(
        requestCode: Int,
        grantResults: IntArray,
        onLocationGranted: () -> Unit = {},
        onLocationDenied: () -> Unit = {},
        onActivityRecognitionGranted: () -> Unit = {},
        onActivityRecognitionDenied: () -> Unit = {}
    ): Boolean {
        when (requestCode) {
            LOCATION_PERMISSION_REQUEST_CODE -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Log.d(TAG, "Location permission granted")
                    onLocationGranted()
                } else {
                    Log.w(TAG, "Location permission denied")
                    onLocationDenied()
                }
                // 完成阻塞式等待
                locationDeferred?.complete(granted)
                locationDeferred = null
                return true
            }
            ACTIVITY_RECOGNITION_REQUEST_CODE -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Log.d(TAG, "Activity recognition permission granted")
                    onActivityRecognitionGranted()
                } else {
                    Log.w(TAG, "Activity recognition permission denied")
                    onActivityRecognitionDenied()
                }
                // 完成阻塞式等待
                activityRecognitionDeferred?.complete(granted)
                activityRecognitionDeferred = null
                return true
            }
        }
        return false
    }

    /**
     * 清理资源（Activity 销毁时调用）
     */
    fun cleanup() {
        // 取消当前会话
        cancelCurrentSession()

        // 清理旧的 Deferred（向后兼容）
        permissionsDeferred?.complete(false)
        permissionsDeferred = null
        activityRecognitionDeferred?.complete(false)
        activityRecognitionDeferred = null
        exactAlarmDeferred?.complete(false)
        exactAlarmDeferred = null
        overlayDeferred?.complete(false)
        overlayDeferred = null
        locationDeferred?.complete(false)
        locationDeferred = null

        // 清理待处理的请求
        clearPendingRequests()
    }

    /**
     * 获取缺失的权限列表
     */
    fun getMissingPermissions(context: Context): List<PermissionItem> {
        val items = mutableListOf<PermissionItem>()

        // 健身运动权限 (Android 10+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val granted = hasActivityRecognitionPermission(context)
            items.add(PermissionItem(
                type = PermissionType.ACTIVITY_RECOGNITION,
                name = "健身运动",
                description = "记录步数、运动数据",
                iconRes = R.drawable.ic_directions_run,
                isGranted = granted
            ))
        }

        // 精确闹钟权限 (Android 12+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = hasExactAlarmPermission(context)
            items.add(PermissionItem(
                type = PermissionType.EXACT_ALARM,
                name = "精确闹钟",
                description = "定时提醒准时触发",
                iconRes = R.drawable.ic_timer,
                isGranted = granted
            ))
        }

        // 悬浮窗权限
        val overlayGranted = hasOverlayPermission(context)
        items.add(PermissionItem(
            type = PermissionType.OVERLAY,
            name = "悬浮窗",
            description = "显示语音助手悬浮窗",
            iconRes = R.drawable.ic_overlay,
            isGranted = overlayGranted
        ))

        // 定位权限
        val locationGranted = hasLocationPermission(context)
        items.add(PermissionItem(
            type = PermissionType.LOCATION,
            name = "定位",
            description = "天气查询、位置服务",
            iconRes = R.drawable.ic_location,
            isGranted = locationGranted
        ))

        // 无障碍服务权限
        val accessibilityGranted = hasAccessibilityPermission(context)
        items.add(PermissionItem(
            type = PermissionType.ACCESSIBILITY,
            name = "无障碍服务",
            description = "AI 读取屏幕 UI 结构",
            iconRes = R.drawable.ic_preview,
            isGranted = accessibilityGranted
        ))

        // 所有文件访问权限 (Android 11+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val allFilesGranted = hasAllFilesAccessPermission(context)
            items.add(PermissionItem(
                type = PermissionType.ALL_FILES_ACCESS,
                name = "所有文件访问",
                description = "读取 Termux 脚本执行结果",
                iconRes = R.drawable.ic_gallery,
                isGranted = allFilesGranted
            ))
        }

        return items
    }

    /**
     * 显示合并权限请求对话框（阻塞式，生命周期安全）
     *
     * @param context Context
     * @param activityHash Activity 的 hashCode，用于检测 Activity 重建
     * @param onLocationPermissionRequest 定位权限请求回调
     * @param timeoutMs 超时时间，默认 30 秒
     * @return 是否所有权限都已授权
     */
    suspend fun showCombinedPermissionDialogBlocking(
        context: Context,
        activityHash: Int,
        onLocationPermissionRequest: () -> Unit,
        timeoutMs: Long = DEFAULT_PERMISSION_TIMEOUT_MS
    ): Boolean {
        val missingPermissions = getMissingPermissions(context).filter { !it.isGranted }

        if (missingPermissions.isEmpty()) {
            Log.d(TAG, "所有权限已授权")
            return true
        }

        Log.d(TAG, "缺失权限: ${missingPermissions.map { it.name }}")

        // 获取或创建会话（Activity-scoped）
        val session = getOrCreateSession(activityHash)

        // 检查会话是否已过期
        if (session.isExpired(timeoutMs)) {
            Log.w(TAG, "Permission session expired, creating new one")
            completeSession(false)
            return getOrCreateSession(activityHash).let { newSession ->
                showPermissionDialogInternal(context, missingPermissions, onLocationPermissionRequest, newSession)
                withTimeoutOrNull(timeoutMs) { newSession.deferred.await() } ?: false
            }
        }

        // 如果会话已开始，等待结果
        if (session.deferred.isCompleted) {
            return session.deferred.getCompleted()
        }

        withContext(Dispatchers.Main) {
            showPermissionDialog(context, missingPermissions, onLocationPermissionRequest, session.deferred)
        }

        return withTimeoutOrNull(timeoutMs) {
            session.deferred.await()
        } ?: run {
            Log.w(TAG, "Permission request timed out")
            false
        }
    }

    /**
     * 内部方法：显示权限对话框
     */
    private suspend fun showPermissionDialogInternal(
        context: Context,
        permissions: List<PermissionItem>,
        onLocationPermissionRequest: () -> Unit,
        session: PermissionSession
    ) {
        withContext(Dispatchers.Main) {
            showPermissionDialog(context, permissions, onLocationPermissionRequest, session.deferred)
        }
    }

    /**
     * 显示权限对话框
     */
    private fun showPermissionDialog(
        context: Context,
        permissions: List<PermissionItem>,
        onLocationPermissionRequest: () -> Unit,
        deferred: CompletableDeferred<Boolean>
    ): Dialog {
        return Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setOnCancelListener {
                Log.d(TAG, "用户取消权限对话框")
                deferred.complete(false)
            }

            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_permission_request, null)
            setContentView(dialogView)

            // 填充权限列表
            val container = dialogView.findViewById<LinearLayout>(R.id.containerPermissions)
            container.removeAllViews()

            for (permission in permissions) {
                val itemView = LayoutInflater.from(context).inflate(R.layout.item_permission, container, false)

                itemView.findViewById<ImageView>(R.id.imageIcon).setImageResource(permission.iconRes)
                itemView.findViewById<TextView>(R.id.textPermissionName).text = permission.name
                itemView.findViewById<TextView>(R.id.textPermissionDesc).text = permission.description
                itemView.findViewById<TextView>(R.id.textStatus).text = "未授权"

                container.addView(itemView)
            }

            // 取消按钮
            dialogView.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                Log.d(TAG, "用户点击稍后再说")
                deferred.complete(false)
                dismiss()
            }

            // 确认按钮 - 开始依次请求权限
            dialogView.findViewById<TextView>(R.id.btnConfirm).setOnClickListener {
                Log.d(TAG, "用户点击去授权")
                // 不关闭对话框，开始请求权限
                startPermissionRequests(context, permissions, onLocationPermissionRequest, deferred, this)
            }

            // 设置窗口属性
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.attributes?.windowAnimations = R.style.PermissionDialogAnimation

            show()
        }
    }

    /**
     * 开始依次请求权限
     */
    private fun startPermissionRequests(
        context: Context,
        permissions: List<PermissionItem>,
        onLocationPermissionRequest: () -> Unit,
        deferred: CompletableDeferred<Boolean>,
        dialog: Dialog
    ) {
        // 按优先级排序：运行时权限优先（健身运动、定位），然后是设置页权限（精确闹钟、悬浮窗、无障碍）
        val sortedPermissions = permissions.sortedBy { permission ->
            when (permission.type) {
                PermissionType.ACTIVITY_RECOGNITION -> 0
                PermissionType.LOCATION -> 1
                PermissionType.EXACT_ALARM -> 2
                PermissionType.OVERLAY -> 3
                PermissionType.ACCESSIBILITY -> 4
                PermissionType.ALL_FILES_ACCESS -> 5
            }
        }

        // 先关闭对话框
        dialog.dismiss()

        // 记录需要请求的权限
        pendingPermissionRequests = sortedPermissions
        pendingOnLocationPermissionRequest = onLocationPermissionRequest
        pendingDeferred = deferred
        currentPermissionIndex = 0

        // 开始请求第一个权限
        requestNextPermission(context)
    }

    // 待处理的权限请求
    private var pendingPermissionRequests: List<PermissionItem> = emptyList()
    private var pendingOnLocationPermissionRequest: (() -> Unit)? = null
    private var pendingDeferred: CompletableDeferred<Boolean>? = null
    private var currentPermissionIndex = 0

    /**
     * 请求下一个权限
     */
    private fun requestNextPermission(context: Context) {
        if (currentPermissionIndex >= pendingPermissionRequests.size) {
            // 所有权限请求完成
            val allGranted = pendingPermissionRequests.all {
                checkPermissionGranted(context, it.type)
            }
            pendingDeferred?.complete(allGranted)
            clearPendingRequests()
            return
        }

        val permission = pendingPermissionRequests[currentPermissionIndex]

        when (permission.type) {
            PermissionType.ACTIVITY_RECOGNITION -> {
                // 请求健身运动权限
                ActivityCompat.requestPermissions(
                    context as android.app.Activity,
                    arrayOf(Manifest.permission.ACTIVITY_RECOGNITION),
                    ACTIVITY_RECOGNITION_REQUEST_CODE
                )
            }
            PermissionType.LOCATION -> {
                // 请求定位权限
                pendingOnLocationPermissionRequest?.invoke()
            }
            PermissionType.EXACT_ALARM -> {
                // 打开精确闹钟设置页
                openExactAlarmSettings(context)
            }
            PermissionType.OVERLAY -> {
                // 打开悬浮窗设置页
                openOverlaySettings(context)
            }
            PermissionType.ACCESSIBILITY -> {
                // 打开无障碍服务设置页
                openAccessibilitySettings(context)
            }
            PermissionType.ALL_FILES_ACCESS -> {
                // 打开所有文件访问设置页
                openAllFilesAccessSettings(context)
            }
        }
    }

    /**
     * 检查权限是否已授权
     */
    private fun checkPermissionGranted(context: Context, type: PermissionType): Boolean {
        return when (type) {
            PermissionType.ACTIVITY_RECOGNITION -> hasActivityRecognitionPermission(context)
            PermissionType.EXACT_ALARM -> hasExactAlarmPermission(context)
            PermissionType.OVERLAY -> hasOverlayPermission(context)
            PermissionType.LOCATION -> hasLocationPermission(context)
            PermissionType.ACCESSIBILITY -> hasAccessibilityPermission(context)
            PermissionType.ALL_FILES_ACCESS -> hasAllFilesAccessPermission(context)
        }
    }

    /**
     * 清理待处理的请求
     */
    private fun clearPendingRequests() {
        pendingPermissionRequests = emptyList()
        pendingOnLocationPermissionRequest = null
        pendingDeferred = null
        currentPermissionIndex = 0
    }

    /**
     * 处理权限请求结果并继续下一个（供 Activity 调用）
     */
    fun handlePermissionResultAndContinue(
        context: Context,
        requestCode: Int,
        grantResults: IntArray
    ) {
        // 先处理结果
        handlePermissionResult(requestCode, grantResults)

        // 移动到下一个权限
        currentPermissionIndex++

        // 延迟一下再请求下一个，避免太快
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            requestNextPermission(context)
        }, 300)
    }

    /**
     * 从设置页返回后检查并继续（供 Activity 的 onResume 调用）
     */
    fun checkSettingsResultAndContinue(context: Context) {
        if (pendingPermissionRequests.isEmpty()) return

        val currentPermission = pendingPermissionRequests.getOrNull(currentPermissionIndex) ?: return

        // 检查当前权限是否是设置页类型的
        if (currentPermission.type == PermissionType.EXACT_ALARM || currentPermission.type == PermissionType.OVERLAY || currentPermission.type == PermissionType.ACCESSIBILITY || currentPermission.type == PermissionType.ALL_FILES_ACCESS) {
            val granted = checkPermissionGranted(context, currentPermission.type)
            Log.d(TAG, "从设置页返回，${currentPermission.name} 权限: ${if (granted) "已授权" else "未授权"}")

            // 移动到下一个权限
            currentPermissionIndex++

            // 继续请求下一个
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                requestNextPermission(context)
            }, 300)
        }
    }
}