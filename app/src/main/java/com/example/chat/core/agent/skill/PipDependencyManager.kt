package com.example.chat.core.agent.skill

import android.content.Context
import android.util.Log
import com.example.chat.infra.cli.tools.TermuxTool
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * pip 依赖安装管理器
 *
 * 为动态 skill 自动安装 Python 依赖。设计要点：
 *
 * - **幂等缓存**：已装包名 + 规格记到 `filesDir/.pip_installed.json`，
 *   二次创建相同 skill 走缓存，0 网络开销。
 * - **失败前移**：在 DynamicSkillStore.create 时同步装包失败则不落盘，
 *   保证磁盘上的 skill 永远是"依赖就位"的。
 * - **复用 TermuxTool**：走 `pip install` 命令通过 ALLOWED_PREFIXES
 *   白名单免授权，复用 Termux 就绪检查/超时/.env 链路。
 * - **包名注入防护**：requirements 来自 LLM，正则白名单 + shellEscape
 *   双重防护，拒绝 `requests; rm -rf` 这种注入。
 *
 * 不做：venv 隔离（移动端 ROI 太低）；引用计数卸载（包又不大）。
 */
@Singleton
class PipDependencyManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val termuxTool: TermuxTool,
) {
    companion object {
        private const val TAG = "PipDependencyManager"
        private const val CACHE_FILE = ".pip_installed.json"

        /** 合法 PEP 440 requirement 字符。允许 [extra]、版本运算符、tilde、感叹号 */
        private val REQUIREMENT_REGEX = Regex("^[a-zA-Z0-9_.\\-\\[\\]<>=!~,*]+$")

        /** pip 输出中表示成功的标识 */
        private val SUCCESS_MARKERS = listOf(
            "Successfully installed",
            "Requirement already satisfied"
        )
    }

    private val cacheFile: File get() = File(context.filesDir, CACHE_FILE)

    /** 内存缓存：已知装好的 requirement spec 集合 */
    @Volatile
    private var installed: MutableSet<String>? = null

    private val gson = Gson()

    /**
     * 确保 requirements 全部就位。
     *
     * @param requirements 形如 ["requests", "beautifulsoup4>=4.12"]
     * @param mirror 可选镜像源（如 `https://pypi.tuna.tsinghua.edu.cn/simple`）
     * @return 安装报告
     * @throws PipInstallException 安装失败
     * @throws IllegalArgumentException 包含非法字符
     */
    suspend fun ensure(
        requirements: List<String>,
        mirror: String? = null,
    ): EnsureReport = withContext(Dispatchers.IO) {
        val normalized = requirements
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (normalized.isEmpty()) return@withContext EnsureReport()

        // 注入防护
        normalized.forEach { spec ->
            if (!REQUIREMENT_REGEX.matches(spec)) {
                throw IllegalArgumentException("非法的依赖名: $spec（仅允许字母数字与 .-_[]<>=!~,*）")
            }
        }

        val cache = loadCache()
        val toInstall = normalized.filter { it !in cache }
        if (toInstall.isEmpty()) {
            Log.d(TAG, "全部依赖命中缓存: $normalized")
            return@withContext EnsureReport(skipped = normalized)
        }

        Log.i(TAG, "开始安装 pip 依赖: $toInstall")
        val output = runPipInstall(toInstall, mirror)
        val success = !output.startsWith("错误:") &&
            SUCCESS_MARKERS.any { output.contains(it) }

        if (!success) {
            throw PipInstallException(toInstall, output)
        }

        // 装成功，更新缓存
        cache.addAll(toInstall)
        saveCache(cache)
        Log.i(TAG, "pip 依赖安装完成: $toInstall")

        EnsureReport(
            installed = toInstall,
            skipped = normalized.filter { it in cache && it !in toInstall }
        )
    }

    /** 强制忘记某些已装包，下次 ensure 会重装。用于排错。 */
    fun invalidate(requirements: List<String>) {
        val cache = loadCache()
        cache.removeAll(requirements.toSet())
        saveCache(cache)
    }

    private suspend fun runPipInstall(packages: List<String>, mirror: String?): String {
        // pip 命名通过白名单（"pip"/"pip3" 前缀），免授权弹窗。
        // --no-input：拒绝交互输入（pip 偶尔需要确认）
        // --disable-pip-version-check：避免每次输出 "A new release of pip available"
        val mirrorArg = mirror?.takeIf { it.isNotBlank() }
            ?.let { " -i ${shellEscape(it)}" }
            .orEmpty()
        val pkgArgs = packages.joinToString(" ") { shellEscape(it) }
        val cmd = "pip install --no-input --disable-pip-version-check$mirrorArg $pkgArgs"
        return termuxTool.execute(command = cmd, workDir = "")
    }

    private fun loadCache(): MutableSet<String> {
        installed?.let { return it }
        val loaded: MutableSet<String> = try {
            if (cacheFile.exists()) {
                val arr = gson.fromJson(cacheFile.readText(), Array<String>::class.java)
                arr?.toMutableSet() ?: mutableSetOf()
            } else mutableSetOf()
        } catch (e: Exception) {
            Log.w(TAG, "读取 pip 缓存失败，重置: ${e.message}")
            mutableSetOf()
        }
        installed = loaded
        return loaded
    }

    private fun saveCache(cache: Set<String>) {
        installed = cache.toMutableSet()
        try {
            cacheFile.writeText(gson.toJson(cache.toList()))
        } catch (e: Exception) {
            Log.w(TAG, "写入 pip 缓存失败: ${e.message}")
        }
    }

    /** 单引号 escape，与 TermuxTool 内部一致 */
    private fun shellEscape(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * 安装报告
     * @property installed 本次实际下载安装的包
     * @property skipped 命中缓存或已安装跳过的包
     */
    data class EnsureReport(
        val installed: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
    ) {
        fun isEmpty(): Boolean = installed.isEmpty() && skipped.isEmpty()
    }

    /** pip 安装失败时抛出，由调用方决定回滚或提示 */
    class PipInstallException(
        val packages: List<String>,
        val output: String,
    ) : RuntimeException("pip install 失败: ${packages.joinToString(",")}\n输出:\n${output.take(2000)}")
}
