package com.example.chat.ui.settings.skill

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleCoroutineScope
import com.example.chat.core.agent.orchestrator.OrchestratorAgent
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.DynamicSkillStore
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 技能列表上的两个 UI 动作（删除 / 切换禁用）的统一入口。
 *
 * 集中放在工具类里，避免 [SkillsActivity] 被业务细节撑爆，也方便未来从
 * 详情页 / 长按菜单 / 工具栏菜单等多处复用。
 *
 * 线程模型：
 * - 删除：DynamicSkillStore.delete 内部已经走 Dispatchers.IO，这里只做 UI 调度
 * - 禁用：纯内存 + SharedPreferences 写，立即在调用方 scope 上完成
 */
object SkillMenuActions {

    /**
     * 弹出确认框并执行删除（仅动态 skill 可用）。
     *
     * @param onDone 任意结果后回调（成功/失败都触发），通常用于刷新列表
     */
    fun confirmAndDelete(
        context: Context,
        scope: LifecycleCoroutineScope,
        entry: SkillEntry,
        dynamicSkillStore: DynamicSkillStore,
        onDone: () -> Unit,
    ) {
        val displayName = entry.metadata.name.ifBlank { entry.skillDir }
        val isMcp = entry.skillDir.startsWith("mcp_")
        val message = if (isMcp) {
            "确认删除 MCP 动态技能「$displayName」吗？\n\n" +
                "注意：MCP 服务下次编排时仍会重新生成该 skill。"
        } else {
            "确认删除动态技能「$displayName」吗？\n该操作不可撤销。"
        }

        AlertDialog.Builder(context)
            .setTitle("删除技能")
            .setMessage(message)
            .setPositiveButton("删除") { dialog, _ ->
                dialog.dismiss()
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        dynamicSkillStore.delete(entry.skillDir)
                    }
                    result.fold(
                        onSuccess = {
                            Toast.makeText(
                                context,
                                "已删除「$displayName」",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDone()
                        },
                        onFailure = { e ->
                            Toast.makeText(
                                context,
                                "删除失败: ${e.message ?: "未知错误"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 切换 skill 的禁用状态。
     *
     * 同步更新三处：内存 loader 集合 / SharedPreferences / OrchestratorAgent 协议缓存。
     * 调用方在回调后自行刷新 UI 列表。
     */
    fun toggleDisable(
        context: Context,
        entry: SkillEntry,
        disable: Boolean,
        preferencesStorage: PreferencesStorage,
        agentSkillLoader: AgentSkillLoader,
        orchestratorAgent: OrchestratorAgent,
    ) {
        val current = preferencesStorage.disabledSkillIds.toMutableSet()
        if (disable) current.add(entry.skillDir) else current.remove(entry.skillDir)
        preferencesStorage.disabledSkillIds = current
        agentSkillLoader.setDisabledIds(current)
        // 协议层缓存的 availableSkillIds 已变，下次 run() 必须重注册
        orchestratorAgent.invalidateProtocolCache()

        val displayName = entry.metadata.name.ifBlank { entry.skillDir }
        val msg = if (disable) "已禁用「$displayName」" else "已启用「$displayName」"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
}
