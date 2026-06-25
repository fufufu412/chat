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
 *  3. 按 [PreferencesStorage.artifactMaxBytes] 截断超大单产物
 *
 * 接入点:
 *  - [com.example.chat.ChatApplication.onCreate] 启动时清一次
 *  - [com.example.chat.core.agent.skill.DynamicSkillStore.restoreOnBoot] 之后
 *  - 每次 ObservationEnricher 写盘后异步触发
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
        val maxBytes = config.effectiveArtifactMaxBytes(prefs)
        val dir = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR)
        if (!dir.exists() || !dir.isDirectory) return 0 to 0

        val files = dir.listFiles() ?: return 0 to 0
        val now = System.currentTimeMillis()
        val ttlCutoff = now - TimeUnit.DAYS.toMillis(days.toLong())
        var deleted = 0
        var retained = files.size

        // 阶段 1:按 TTL 删过期
        for (file in files) {
            if (days > 0 && file.lastModified() < ttlCutoff) {
                if (file.delete()) deleted++
            }
        }

        // 阶段 2:超尺寸单产物删除
        for (file in files) {
            if (file.exists() && file.length() > maxBytes) {
                if (file.delete()) deleted++
            }
        }

        // 阶段 3:同 skill LRU(按文件名前缀分组)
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

        retained = (dir.listFiles()?.size ?: 0)
        if (deleted > 0) {
            Log.i(TAG, "cleanup 删除 $deleted 个产物文件,剩余 $retained 个")
        }
        return deleted to retained
    }

    /**
     * 从文件名前缀解析 skillId。
     * 文件名格式:`script_{skillId}_{ts}_{nano}.{ext}`(由 ObservationEnricher.writeArtifact 生成)
     */
    private fun skillKeyOf(fileName: String): String {
        if (!fileName.startsWith(ObservationEnricher.ARTIFACT_PREFIX)) return "_other"
        val rest = fileName.removePrefix(ObservationEnricher.ARTIFACT_PREFIX)
        val firstUnderscore = rest.indexOf('_')
        return if (firstUnderscore > 0) rest.substring(0, firstUnderscore) else "_other"
    }
}
