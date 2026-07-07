package com.example.chat.core.agent.artifact

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 产物清理工(P1 协议化重构)。
 *
 * 职责:
 *  1. 按 [PreferencesStorage.artifactRetentionDays] 清理过期产物文件(默认 7 天)
 *  2. 按 skill 维度 LRU 截断(同 skill 保留最近 50 个,超出按 mtime 删旧)
 *
 * 设计取舍:不再按"单产物大小"清理。大文件落盘是按需读链路的关键一环,
 * LLM 在 TTL 窗口内会通过 readFile 访问,清理时悄悄删大文件会破坏这条链路。
 * 写盘阈值由 [com.example.chat.core.agent.infra.ObservationEnricher] 按文本长度决定,
 * 与文件字节数无关。
 *
 * 接入点:
 *  - [com.example.chat.ChatApplication.onCreate] 启动时清一次
 *
 * 失败容错:任何 IO 异常都不抛出,只 log warn。
 */
@Singleton
class ArtifactJanitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: PreferencesStorage,
    private val config: AgentConfigLoader,
) {
    companion object {
        private const val TAG = "ArtifactJanitor"

        /** 同 skill 维度 LRU 保留上限(超出后按 mtime 删旧) */
        private const val PER_SKILL_LRU_LIMIT = 50

        /** 同 skill 维度单次扫描最多删除的文件数(防止单次清理耗时过长) */
        private const val PER_SKILL_CLEAN_CAP = 100
    }

    /**
     * 执行一次清理。
     *
     * @return Pair(deleted count, retained count) — 仅供日志和测试使用
     */
    fun cleanup(): Pair<Int, Int> {
        val days = config.effectiveArtifactRetentionDays(prefs)
        val dir = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR)
        if (!dir.exists() || !dir.isDirectory) return 0 to 0

        val files = dir.listFiles() ?: return 0 to 0
        val now = System.currentTimeMillis()
        val ttlCutoff = now - TimeUnit.DAYS.toMillis(days.toLong())
        var deleted = 0

        // 阶段 1:按 TTL 删过期
        for (file in files) {
            if (days > 0 && file.lastModified() < ttlCutoff) {
                if (file.delete()) deleted++
            }
        }

        // 阶段 2:同 skill LRU(按文件名前缀分组)
        val refreshed = dir.listFiles() ?: return deleted to 0
        val bySkill = refreshed.groupBy { f -> skillKeyOf(f.name) }
        for ((_, group) in bySkill) {
            if (group.size <= PER_SKILL_LRU_LIMIT) continue
            val toDelete = group
                .sortedByDescending { it.lastModified() }
                .drop(PER_SKILL_LRU_LIMIT)
                .take(PER_SKILL_CLEAN_CAP)
            for (f in toDelete) {
                if (f.delete()) deleted++
            }
        }

        val retained = dir.listFiles()?.size ?: 0
        if (deleted > 0) {
            Log.i(TAG, "cleanup 删除 $deleted 个产物文件,剩余 $retained 个")
        }
        return deleted to retained
    }

    /**
     * 从文件名前缀解析分组 key。
     *
     * 支持两类前缀(P1 协议化重构后):
     *  - `script_<skillId>_*` → key = `<skillId>`(skill 脚本产物)
     *  - `tool_<toolName>_*` → key = `<toolName>`(普通 tool 截断产物)
     *  - 其它文件 → key = `_other`(不进 LRU 计数)
     *
     * 解析规则:文件名为 `<prefix><id>_<YYYYMMDD>_<HHmmss>_<nano>.<ext>`。
     * id 可以包含下划线(MCP 工具名常见,如 `mcp_filesystem_read`),所以
     * 从右往左按固定格式拆出 ts/nano,剩余段拼回 id。
     */
    @androidx.annotation.VisibleForTesting
    internal fun skillKeyOf(fileName: String): String {
        val rest = when {
            fileName.startsWith(ObservationEnricher.ARTIFACT_PREFIX) ->
                fileName.removePrefix(ObservationEnricher.ARTIFACT_PREFIX)
            fileName.startsWith(ObservationEnricher.ARTIFACT_PREFIX_TOOL) ->
                fileName.removePrefix(ObservationEnricher.ARTIFACT_PREFIX_TOOL)
            else -> return "_other"
        }
        // 末尾固定 3 段:YYYYMMDD(8数字) / HHmmss(6数字) / nano(6数字).ext
        val parts = rest.split("_")
        if (parts.size < 4) return "_other"
        val nano = parts.last().substringBefore(".")
        val time = parts[parts.size - 2]
        val date = parts[parts.size - 3]
        if (nano.length != 6 || !nano.all { it.isDigit() }) return "_other"
        if (time.length != 6 || !time.all { it.isDigit() }) return "_other"
        if (date.length != 8 || !date.all { it.isDigit() }) return "_other"
        // id 是前 parts.size - 3 段拼回(允许下划线)
        return parts.take(parts.size - 3).joinToString("_")
    }
}
