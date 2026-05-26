package com.example.chat.core.agent.parser

import android.util.Log
import com.example.chat.core.agent.model.config.ProtocolVersion

/**
 * 协议版本检测与校验工具
 *
 * 从 MarkdownActionParser 提取，负责：
 * - 从 Action 段的 key-value 中检测协议版本
 * - 校验字段与版本的兼容性
 */
object ProtocolVersionDetector {

    private const val TAG = "ProtocolVersionDetector"

    /**
     * 从 Action 段的 key-value 中检测协议版本
     *
     * @return 版本号（无 protocol_version 字段时返回 DEFAULT = 1）
     */
    fun detectVersion(kvMap: Map<String, String>): Int {
        return ProtocolVersion.detect(kvMap)
    }

    /**
     * 检查解析出的字段是否与检测到的版本兼容
     *
     * 当出现当前版本不认识的 type 或字段组合时，可用于区分：
     * - "旧格式合法输出"（v1 输出无 DAG 字段 → 正常）
     * - "新格式解析失败"（v2 输出缺少必要字段 → 需要报错）
     *
     * @return Pair(isCompatible, diagnosticMessage)
     */
    fun validateVersion(kvMap: Map<String, String>, detectedVersion: Int): Pair<Boolean, String> {
        val type = kvMap["type"]?.lines()?.firstOrNull()?.trim() ?: return Pair(
            false,
            "Action 段缺少 type 字段"
        )

        // v2 特有的 type 在 v1 中出现 → 版本不匹配
        val v2OnlyTypes = setOf("ask_user")
        if (detectedVersion == 1 && type in v2OnlyTypes) {
            return Pair(false, "type=$type 属于 v2 协议，但输出未声明 protocol_version")
        }

        // DAG 字段在无版本声明时出现 → 警告但兼容
        if (detectedVersion == 1 && type == "spawn_parallel") {
            val hasDAGFields = kvMap.containsKey("id") || kvMap.containsKey("depends_on")
            if (hasDAGFields) {
                Log.w(TAG, "v1 输出中出现 DAG 字段（id/depends_on），按 v2 兼容处理")
            }
        }

        return Pair(true, "版本 $detectedVersion 兼容")
    }
}
