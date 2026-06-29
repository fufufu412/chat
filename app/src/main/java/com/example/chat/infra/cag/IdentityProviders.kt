package com.example.chat.infra.cag

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 当前用户 ID 提供者。
 *
 * 优先从 PreferencesStorage 读取（用户在设置中可改），
 * 默认 "testuser"（gateway 端白名单内）。
 */
@Singleton
class UserIdProvider @Inject constructor(
    private val preferences: PreferencesStorage,
) {
    fun get(): String = preferences.cagUserId ?: DEFAULT_USER_ID

    fun set(userId: String) {
        preferences.cagUserId = userId
    }

    companion object {
        const val DEFAULT_USER_ID = "testuser"
    }
}

/**
 * 设备 ID 提供者。
 *
 * 首次启动时生成稳定 UUID（写入 PreferencesStorage），
 * 后续保持稳定（gateway 用于标识 Android 设备）。
 */
@Singleton
class DeviceIdProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: PreferencesStorage,
) {
    fun get(): String {
        preferences.cagDeviceId?.let { return it }
        val newId = generateStableId()
        preferences.cagDeviceId = newId
        return newId
    }

    @SuppressLint("HardwareIds")
    private fun generateStableId(): String {
        // 优先使用 ANDROID_ID（无需权限，重置设备时变化）
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                ?.takeIf { it.isNotBlank() }
                ?: java.util.UUID.randomUUID().toString()
        } catch (e: Exception) {
            java.util.UUID.randomUUID().toString()
        }
    }
}
