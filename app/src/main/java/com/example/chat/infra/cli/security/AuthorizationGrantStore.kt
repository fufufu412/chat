package com.example.chat.infra.cli.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.chat.infra.cli.anno.DangerousOperation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 长期授权（"今天内不再询问"）持久化存储。
 *
 * 设计要点：
 * - key = roleId + operation + targetPackage，按角色隔离
 *   - roleId = 当前角色 ID（按角色管理授权）
 *   - roleId = "" 代表"无角色"维度（浮窗/定时任务等场景）
 * - 过期 = 自然日 23:59:59.999（跨过本地午夜自动失效）
 * - 每次读写都会 lazy prune 过期项，无需后台任务
 *
 * 不引入 Room：单文件 JSON 数组，规模上限是 DangerousOperation × 已授权包名 × 角色数，
 * 远小于 1KB。
 */
object AuthorizationGrantStore {

    private const val TAG = "AuthGrantStore"
    private const val PREFS_NAME = "auth_grants"
    private const val KEY_GRANTS = "auth_grants_v1"

    /** 一次有效授权 */
    data class Grant(
        val operation: DangerousOperation,
        val targetPackage: String?,
        /** 角色 ID；null/"" 表示"无角色"维度 */
        val roleId: String?,
        val grantedAt: Long,
        val expiresAt: Long,
    )

    @Volatile private var prefs: SharedPreferences? = null

    /** 进程启动时由 Application 调用一次；其它入口走 lazy 初始化 */
    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    private fun requirePrefs(): SharedPreferences =
        prefs ?: error("AuthorizationGrantStore.init(context) 未调用")

    // ========== 公共 API（全部按 roleId 隔离）==========

    fun isGranted(roleId: String?, op: DangerousOperation, targetPackage: String?): Boolean {
        val now = System.currentTimeMillis()
        val all = readAll()
        val (alive, dead) = all.partition { it.expiresAt > now }
        if (dead.isNotEmpty()) writeAll(alive)
        val key = makeKey(roleId, op, targetPackage)
        return alive.any { makeKey(it.roleId, it.operation, it.targetPackage) == key }
    }

    fun grant(roleId: String?, op: DangerousOperation, targetPackage: String?) {
        val now = System.currentTimeMillis()
        val expiresAt = endOfTodayMillis()
        val key = makeKey(roleId, op, targetPackage)
        val updated = readAll()
            .filter { it.expiresAt > now && makeKey(it.roleId, it.operation, it.targetPackage) != key }
            .toMutableList()
        updated += Grant(op, targetPackage, normalizeRoleId(roleId), now, expiresAt)
        writeAll(updated)
        Log.d(TAG, "授权已记录: $op pkg=$targetPackage roleId=$roleId expiresAt=$expiresAt")
    }

    fun revoke(roleId: String?, op: DangerousOperation, targetPackage: String?) {
        val key = makeKey(roleId, op, targetPackage)
        val updated = readAll().filter { makeKey(it.roleId, it.operation, it.targetPackage) != key }
        writeAll(updated)
        Log.d(TAG, "授权已撤销: $op pkg=$targetPackage roleId=$roleId")
    }

    /** 清空指定角色维度的所有授权 */
    fun revokeAll(roleId: String?) {
        val role = normalizeRoleId(roleId)
        val updated = readAll().filter { it.roleId != role }
        writeAll(updated)
        Log.d(TAG, "角色维度授权已撤销: roleId=$roleId")
    }

    /** 列出指定角色维度当前未过期的授权，按授权时间倒序 */
    fun listAll(roleId: String?): List<Grant> {
        val now = System.currentTimeMillis()
        val all = readAll()
        val role = normalizeRoleId(roleId)
        val alive = all.filter { it.expiresAt > now && it.roleId == role }
        if (alive.size != all.count { it.roleId == role }) {
            // 顺手清理过期项
            writeAll(all.filter { it.expiresAt > now })
        }
        return alive.sortedByDescending { it.grantedAt }
    }

    /** 设置页 / 管理页用：监听当前 roleId 维度的变更（包含初始值）*/
    fun observe(roleId: String?): Flow<List<Grant>> = callbackFlow {
        val sp = requirePrefs()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_GRANTS) trySend(listAll(roleId))
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        trySend(listAll(roleId))
        awaitClose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    // ========== 内部 ==========

    /** 把 null / "" 统一成 ""，避免 key 计算时出现 "null" 字面量 */
    private fun normalizeRoleId(roleId: String?): String = roleId.orEmpty()

    private fun makeKey(roleId: String?, op: DangerousOperation, targetPackage: String?): String =
        "${normalizeRoleId(roleId)}::${op.name}::${targetPackage ?: ""}"

    private fun endOfTodayMillis(): Long {
        val zone = ZoneId.systemDefault()
        return LocalDate.now(zone).atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli()
    }

    private fun readAll(): List<Grant> {
        val raw = requirePrefs().getString(KEY_GRANTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val opName = obj.optString("op").takeIf { it.isNotEmpty() } ?: continue
                    val operation = runCatching { DangerousOperation.valueOf(opName) }.getOrNull() ?: continue
                    // 兼容旧数据：旧 grant 没有 roleId 字段，归到"无角色"维度
                    val roleId = obj.optString("roleId").ifEmpty { null }
                    add(
                        Grant(
                            operation = operation,
                            targetPackage = obj.optString("pkg").takeIf { it.isNotEmpty() },
                            roleId = roleId,
                            grantedAt = obj.optLong("grantedAt"),
                            expiresAt = obj.optLong("expiresAt"),
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "解析授权数据失败，已重置: ${e.message}")
            requirePrefs().edit().remove(KEY_GRANTS).apply()
            emptyList()
        }
    }

    private fun writeAll(grants: List<Grant>) {
        val arr = JSONArray()
        grants.forEach { g ->
            arr.put(
                JSONObject().apply {
                    put("op", g.operation.name)
                    put("pkg", g.targetPackage ?: "")
                    put("roleId", g.roleId.orEmpty())
                    put("grantedAt", g.grantedAt)
                    put("expiresAt", g.expiresAt)
                }
            )
        }
        requirePrefs().edit().putString(KEY_GRANTS, arr.toString()).apply()
    }
}
