package com.example.chat.core.agent.infra

/**
 * 统一的 observation/结果文本错误判断工具
 *
 * 集中管理错误前缀和失败关键词的判断逻辑，
 * 避免各模块分散硬编码 "错误:"/"错误："/"失败" 等字符串匹配。
 */
object ObservationUtils {

    /** 判断 observation 文本是否表示错误（以错误前缀开头） */
    fun isErrorObservation(observation: String?): Boolean {
        if (observation.isNullOrBlank()) return false
        return observation.startsWith("错误:") ||
            observation.startsWith("错误：") ||
            observation.startsWith("[工具 ") && observation.contains("失败]")
    }

    /** 判断 observation 文本是否包含失败信号（错误前缀或失败关键词） */
    fun hasFailureSignal(observation: String?): Boolean {
        if (observation.isNullOrBlank()) return false
        return isErrorObservation(observation) ||
            observation.contains("失败") ||
            observation.contains("STUCK")
    }
}
