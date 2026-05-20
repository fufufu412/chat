package com.example.chat.infra.scheduler.executor

import android.util.Log
import com.example.chat.infra.scheduler.model.ScheduleItem
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 照片 Prompt 构建器
 * 根据行程上下文构建高质量的生图Prompt
 *
 * 核心思想：不要让LLM随机生成Prompt，而是用结构化方式组合
 * 确保生成的照片符合人物设定和场景
 */
@Singleton
class PhotoPromptBuilder @Inject constructor() {

    private val tag = "PhotoPromptBuilder"

    /**
     * 从 ScheduleItem 构建生图Prompt
     */
    fun buildFromScheduleItem(item: ScheduleItem, roleProfile: RoleProfile?): String {
        return buildString {
            // 1. 人物基础描述
            append("一个${roleProfile?.age ?: ""}${roleProfile?.gender ?: ""}，")

            // 2. 地点
            if (!item.location.isNullOrBlank()) {
                append("地点：${item.location}，")
            }

            // 3. 活动场景
            append("正在${item.activity}，")

            // 4. 穿着打扮
            if (!item.dressCode.isNullOrBlank()) {
                append("穿着${item.dressCode}，")
            } else {
                // 根据活动推断默认穿着
                append("穿着${inferDressCode(item.activity)}，")
            }

            // 5. 风格
            append("${roleProfile?.style ?: "自然真实"}，")

            // 6. 摄影风格
            append("写实风格，iPhone自拍视角")
        }.also {
            Log.d(tag, "Built photo prompt: $it")
        }
    }

    /**
     * 根据活动推断穿着
     */
    private fun inferDressCode(activity: String): String {
        val keywords = activity.lowercase()
        return when {
            keywords.contains("会议") || keywords.contains("商务") ||
            keywords.contains("拜访") || keywords.contains("客户") -> "商务正装"
            keywords.contains("运动") || keywords.contains("跑步") ||
            keywords.contains("健身") -> "运动装"
            keywords.contains("休闲") -> "休闲装"
            keywords.contains("晚宴") || keywords.contains("派对") -> "正装"
            else -> "商务休闲装"
        }
    }

    /**
     * 根据LLM执行结果构建Prompt
     */
    fun buildFromExecutionResult(
        activity: String,
        location: String?,
        executionResult: String,
        roleProfile: RoleProfile?
    ): String {
        return buildString {
            append("一个${roleProfile?.age ?: ""}${roleProfile?.gender ?: ""}，")

            if (!location.isNullOrBlank()) {
                append("地点：$location，")
            }

            append("正在$activity，")

            if (!roleProfile?.style.isNullOrBlank()) {
                append("${roleProfile?.style}，")
            }

            append("写实风格，iPhone自拍视角")
        }
    }

    /**
     * 角色形象描述
     */
    data class RoleProfile(
        val age: String = "年轻人",
        val gender: String = "男性",
        val style: String = "自然真实",
        val appearance: String = ""  // 外貌特征描述
    )
}
