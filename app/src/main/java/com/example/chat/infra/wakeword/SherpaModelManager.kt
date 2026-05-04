package com.example.chat.infra.wakeword

import android.content.Context
import android.util.Log
import com.example.chat.core.wakeword.PresetKeyword
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Sherpa-onnx 模型管理器
 *
 * 负责：
 * 1. 从 assets 复制模型文件到应用私有目录
 * 2. 管理预设关键词文件
 */
class SherpaModelManager(private val context: Context) {

    companion object {
        private const val TAG = "SherpaModelManager"

        // 模型目录名
        private const val MODEL_DIR_NAME = "sherpa-onnx-kws"

        // 模型文件列表
        private val MODEL_FILES = listOf(
            "encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            "joiner-epoch-12-avg-2-chunk-16-left-64.onnx",
            "tokens.txt",
            "keywords.txt"  // 预设关键词文件
        )
    }

    /**
     * 获取模型目录路径
     */
    fun getModelDir(): File {
        return File(context.filesDir, MODEL_DIR_NAME)
    }

    /**
     * 检查模型是否已准备好
     */
    fun isModelReady(): Boolean {
        val modelDir = getModelDir()
        return MODEL_FILES.all { File(modelDir, it).exists() }
    }

    /**
     * 准备模型文件
     *
     * @return 模型目录路径，失败返回 null
     */
    suspend fun prepareModel(): File? = withContext(Dispatchers.IO) {
        val modelDir = getModelDir()

        // 如果模型已存在，直接返回
        if (isModelReady()) {
            Log.i(TAG, "模型已存在: ${modelDir.absolutePath}")
            return@withContext modelDir
        }

        // 创建目录
        if (!modelDir.exists()) {
            modelDir.mkdirs()
        }

        // 从 assets 复制
        try {
            copyFromAssets(modelDir)
            if (isModelReady()) {
                Log.i(TAG, "从 assets 复制模型成功")
                return@withContext modelDir
            }
        } catch (e: IOException) {
            Log.e(TAG, "从 assets 复制失败: ${e.message}")
        }

        Log.e(TAG, "模型准备失败")
        return@withContext null
    }

    /**
     * 从 assets 复制模型文件
     */
    private fun copyFromAssets(targetDir: File) {
        for (fileName in MODEL_FILES) {
            val assetPath = "$MODEL_DIR_NAME/$fileName"
            try {
                context.assets.open(assetPath).use { input ->
                    FileOutputStream(File(targetDir, fileName)).use { output ->
                        input.copyTo(output)
                    }
                }
                Log.d(TAG, "复制文件: $fileName")
            } catch (e: IOException) {
                Log.w(TAG, "assets 中不存在: $fileName, ${e.message}")
            }
        }
    }

    /**
     * 获取预设关键词文件路径
     */
    fun getKeywordsFile(): File {
        return File(getModelDir(), "keywords.txt")
    }

    /**
     * 根据用户选择的关键词生成过滤后的关键词文件
     *
     * @param selectedKeywords 用户选择的关键词列表
     * @return 关键词文件
     */
    fun generateFilteredKeywordsFile(selectedKeywords: List<String>): File {
        val keywordsFile = File(getModelDir(), "user_keywords.txt")

        // 从预设关键词中筛选用户选择的
        val lines = selectedKeywords.mapNotNull { keyword ->
            PresetKeyword.findByKeyword(keyword)?.let { preset ->
                "${preset.pinyin} @${preset.keyword}"
            }
        }

        keywordsFile.writeText(lines.joinToString("\n"))
        Log.i(TAG, "生成用户关键词文件: ${keywordsFile.absolutePath}, 内容: $lines")
        return keywordsFile
    }
}