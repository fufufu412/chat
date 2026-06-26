package com.example.chat.core.agent.artifact

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.infra.ObservationEnricher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具执行落盘产物的查询/删除工具。
 *
 * 与 [ArtifactJanitor] 的区别：
 * - Janitor 负责"自动清理"（按 TTL + LRU），由 App 启动时调用
 * - 本类负责"用户手动管理"（按需查询/批量删除），由设置页调用
 *
 * scripts-output 目录当前是全局的（不分 session/role），但通过 mtime 倒序展示，
 * 方便用户管理最近产生的工具产物。
 */
@Singleton
class ToolArtifactStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "ToolArtifactStore"
    }

    /**
     * 工具产物信息
     */
    data class ArtifactInfo(
        val file: File,
        val name: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        /** 解析出的 skill/tool id（来自文件名前缀 `script_<id>_*` 或 `tool_<id>_*`） */
        val sourceId: String,
        /** skill 脚本产物 / 普通 tool 截断产物 */
        val kind: Kind,
        /** 扩展名（json / txt） */
        val extension: String
    ) {
        enum class Kind { SCRIPT, TOOL, OTHER }
    }

    /**
     * 加载所有工具产物（按 mtime 倒序）。
     */
    suspend fun listAll(): List<ArtifactInfo> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR)
        if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()

        dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith("-.jsonl") }
            ?.map { file ->
                ArtifactInfo(
                    file = file,
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    sourceId = parseSourceId(file.name),
                    kind = parseKind(file.name),
                    extension = file.name.substringAfterLast('.', "")
                )
            }
            ?.sortedByDescending { it.lastModifiedMs }
            ?: emptyList()
    }

    /**
     * 统计信息：总数 + 总大小
     */
    suspend fun stats(): Stats = withContext(Dispatchers.IO) {
        val items = listAll()
        Stats(
            count = items.size,
            totalSizeBytes = items.sumOf { it.sizeBytes }
        )
    }

    /**
     * 删除单个产物
     */
    suspend fun delete(fileName: String): Boolean = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR)
        val file = File(dir, fileName)
        // 防御性：路径必须在 scripts-output 目录内
        if (!file.canonicalPath.startsWith(dir.canonicalPath)) {
            Log.w(TAG, "拒绝删除越界路径: $fileName")
            return@withContext false
        }
        if (file.exists() && file.delete()) {
            Log.i(TAG, "删除产物: $fileName")
            true
        } else {
            false
        }
    }

    /**
     * 清空所有产物
     *
     * @return 实际删除的数量
     */
    suspend fun clearAll(): Int = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, ObservationEnricher.ARTIFACT_DIR)
        if (!dir.exists() || !dir.isDirectory) return@withContext 0
        var deleted = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.delete()) deleted++
        }
        Log.i(TAG, "清空所有产物: deleted=$deleted")
        deleted
    }

    data class Stats(val count: Int, val totalSizeBytes: Long)

    /**
     * 解析文件名前缀分类
     */
    private fun parseKind(name: String): ArtifactInfo.Kind = when {
        name.startsWith(ObservationEnricher.ARTIFACT_PREFIX) -> ArtifactInfo.Kind.SCRIPT
        name.startsWith(ObservationEnricher.ARTIFACT_PREFIX_TOOL) -> ArtifactInfo.Kind.TOOL
        else -> ArtifactInfo.Kind.OTHER
    }

    /**
     * 从文件名解析出 skill/tool id。
     * 文件名格式：`<prefix><id>_<YYYYMMDD>_<HHmmss>_<nano>.<ext>`
     * id 可能包含下划线（如 `mcp_filesystem_read`），所以从右往左按固定格式拆出 ts/nano。
     */
    private fun parseSourceId(name: String): String {
        val rest = when {
            name.startsWith(ObservationEnricher.ARTIFACT_PREFIX) ->
                name.removePrefix(ObservationEnricher.ARTIFACT_PREFIX)
            name.startsWith(ObservationEnricher.ARTIFACT_PREFIX_TOOL) ->
                name.removePrefix(ObservationEnricher.ARTIFACT_PREFIX_TOOL)
            else -> return ""
        }
        val parts = rest.split("_")
        if (parts.size < 4) return rest
        val nano = parts.last().substringBefore(".")
        val time = parts[parts.size - 2]
        val date = parts[parts.size - 3]
        if (nano.length != 6 || !nano.all { it.isDigit() }) return rest
        if (time.length != 6 || !time.all { it.isDigit() }) return rest
        if (date.length != 8 || !date.all { it.isDigit() }) return rest
        return parts.take(parts.size - 3).joinToString("_")
    }
}
