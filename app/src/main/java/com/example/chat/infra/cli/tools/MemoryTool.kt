package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.core.memory.file.MemoryAction
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.file.RoleFileStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 长期记忆工具
 *
 * 让编排器能将用户明确透露的关键信息持久化到 memory.md，
 * 后续润色器在生成回复时会自动读取这份文件作为人格延续上下文。
 *
 * 注意：此工具**只在编排器规划层暴露**，真正的写入由 AgentMemoryRepository 完成。
 * memory.md 不会注入到编排器自身的 system prompt（避免污染规划），
 * 仅在 RolePersonalizerResponse 润色阶段使用。
 */
@Tool(name = "MemoryTool", category = "长期记忆")
class MemoryTool(private val context: Context) {

    companion object {
        private const val TAG = "MemoryTool"

        /** 文件 IO 超时（纯文件操作，5s 充足） */
        private const val FILE_IO_TIMEOUT_MS = 5_000L
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MemoryToolEntryPoint {
        fun roleManager(): RoleManager
        fun memoryRepository(): AgentMemoryRepository
    }

    private val roleManager: RoleManager by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            MemoryToolEntryPoint::class.java
        ).roleManager()
    }

    private val repository: AgentMemoryRepository by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            MemoryToolEntryPoint::class.java
        ).memoryRepository()
    }

    /**
     * 更新当前角色的长期记忆
     *
     * @param action 操作类型：upsert（替换段落 body）/ append（末尾追加 bullet，自动加 ISO 日期前缀）/ delete（删除段落）
     * @param section H2 段落标题（大小写不敏感），固定为：User Profile / Preferences / Key Facts / Conversation Anchors / Open Threads
     * @param body upsert 时使用：段落新的完整 body
     * @param bullet append 时使用：要追加的内容（无需手动加 "- " 或日期，工具自动处理）
     */
    @ToolMethod(
        name = "updateMemory",
        title = "更新长期记忆",
        description = "将用户明确透露的关键信息（姓名、偏好、关键事实等）记录到角色的 memory.md。" +
            "**正向**（喜欢、想要）和**负向**（不喜欢、讨厌、不要、过敏、不能）信息都要记录。" +
            "段落名固定（大小写不敏感）：User Profile / Preferences / Key Facts / Conversation Anchors / Open Threads。" +
            "action 取值：upsert 替换段落 body；append 在段落末尾追加一条 bullet（自动加 [YYYY-MM-DD] 日期前缀，**bullet 字段不要手写日期**）；delete 删除整段。" +
            "仅记录用户**明确说出**的信息，不要脑补。写入后无需向用户提及。"
    )
    @JvmOverloads
    suspend fun updateMemory(
        @ToolParam("action", description = "操作类型：upsert | append | delete") action: String,
        @ToolParam("section", description = "段落标题（大小写不敏感）") section: String,
        @ToolParam("body", defaultValue = "", description = "upsert 时段落的完整 body") body: String? = null,
        @ToolParam("bullet", defaultValue = "", description = "append 时要追加的一条记忆内容") bullet: String? = null
    ): Map<String, Any> = withContext(Dispatchers.IO) {
        // 文件 IO 加超时保护，防止 ToolDispatcher 因磁盘 IO 卡死拖死主 Agent
        withTimeoutOrNull(FILE_IO_TIMEOUT_MS) {
            val roleId = roleManager.getActiveRole()?.id ?: RoleFileStore.DEFAULT_ROLE_ID

            val parsedAction = MemoryAction.from(action) ?: return@withTimeoutOrNull mapOf(
                "success" to false,
                "error" to "未知 action: $action。允许的值：upsert / append / delete"
            )

            if (section.isBlank()) {
                return@withTimeoutOrNull mapOf(
                    "success" to false,
                    "error" to "section 不能为空"
                )
            }

            val result = when (parsedAction) {
                MemoryAction.UPSERT -> {
                    if (body.isNullOrBlank()) {
                        return@withTimeoutOrNull mapOf(
                            "success" to false,
                            "error" to "upsert 操作必须提供 body"
                        )
                    }
                    repository.upsertSection(roleId, section, body)
                }
                MemoryAction.APPEND -> {
                    if (bullet.isNullOrBlank()) {
                        return@withTimeoutOrNull mapOf(
                            "success" to false,
                            "error" to "append 操作必须提供 bullet"
                        )
                    }
                    repository.appendBullet(roleId, section, bullet)
                }
                MemoryAction.DELETE -> {
                    repository.deleteSection(roleId, section)
                }
            }

            result.fold(
                onSuccess = {
                    Log.d(TAG, "memory updated: action=$parsedAction section=$section roleId=$roleId")
                    mapOf(
                        "success" to true,
                        "message" to "记忆已更新（$parsedAction: $section）"
                    )
                },
                onFailure = { e ->
                    Log.w(TAG, "memory update failed: ${e.message}")
                    mapOf(
                        "success" to false,
                        "error" to (e.message ?: "写入失败")
                    )
                }
            )
        } ?: run {
            Log.w(TAG, "memory file io timeout after ${FILE_IO_TIMEOUT_MS}ms")
            mapOf(
                "success" to false,
                "error" to "memory file io timeout"
            )
        }
    }
}
