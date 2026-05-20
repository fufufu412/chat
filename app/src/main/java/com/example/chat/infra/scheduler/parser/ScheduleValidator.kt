package com.example.chat.infra.scheduler.parser

import android.util.Log
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行程解析校验层
 * LLM输出的JSON可能包含格式错误、时间不完整等问题
 * 此校验层负责：
 * 1. 解析JSON（捕获异常）
 * 2. 校验字段完整性
 * 3. 修复可修复项（如补全日期）
 * 4. 丢弃无法修复的项
 */
@Singleton
class ScheduleValidator @Inject constructor(
    private val gson: Gson
) {
    private val tag = "ScheduleValidator"

    // 支持的时间格式
    private val timeFormatters = listOf(
        DateTimeFormatter.ISO_DATE_TIME,           // 2026-04-24T14:00:00
        DateTimeFormatter.ISO_LOCAL_DATE_TIME,     // 2026-04-24T14:00
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
        DateTimeFormatter.ofPattern("HH:mm"),      // 仅时间，需要补全日期
        DateTimeFormatter.ofPattern("H:mm")        // 仅时间
    )

    /**
     * 校验并修复 LLM 解析结果
     * @param rawItems 从LLM返回的JSON解析出的原始列表
     * @param defaultDate 默认日期（当LLM未提供时使用）
     * @return 校验通过的 ScheduleItem 列表
     */
    fun validate(rawItems: List<Map<String, Any?>>, defaultDate: LocalDate): List<ScheduleItem> {
        Log.d(tag, "Validating ${rawItems.size} raw items")

        return rawItems.mapNotNull { raw ->
            try {
                validateAndFix(raw, defaultDate)
            } catch (e: Exception) {
                Log.w(tag, "Failed to validate item: ${raw}, error: ${e.message}")
                null
            }
        }.also {
            Log.d(tag, "Validated ${it.size}/${rawItems.size} items passed")
        }
    }

    /**
     * 校验单个原始项并尝试修复
     */
    private fun validateAndFix(raw: Map<String, Any?>, defaultDate: LocalDate): ScheduleItem? {
        // 1. 检查必需字段
        val activity = raw["activity"]?.toString()?.takeIf { it.isNotBlank() }
            ?: return null.also { Log.w(tag, "Missing or blank 'activity' field") }

        // 2. 解析时间
        val datetime = parseDatetime(raw["datetime"]?.toString(), defaultDate)
            ?: return null.also { Log.w(tag, "Failed to parse datetime: ${raw["datetime"]}") }

        // 3. 提取可选字段
        val location = raw["location"]?.toString()?.takeIf { it.isNotBlank() }
        val needPhoto = raw["needPhoto"]?.toString()?.toBooleanStrictOrNull() ?: false
        val photoContext = raw["photoContext"]?.toString()?.takeIf { it.isNotBlank() }
            ?: if (needPhoto) buildDefaultPhotoContext(activity, location) else null
        val dressCode = raw["dressCode"]?.toString()?.takeIf { it.isNotBlank() }

        return ScheduleItem(
            id = ScheduleItem.generateId(),
            datetime = datetime,
            activity = activity,
            location = location,
            needPhoto = needPhoto,
            photoContext = photoContext,
            dressCode = dressCode
        )
    }

    /**
     * 解析时间字符串，尝试多种格式
     * 如果只提供时间，则补全默认日期
     */
    private fun parseDatetime(timeStr: String?, defaultDate: LocalDate): LocalDateTime? {
        if (timeStr.isNullOrBlank()) return null

        // 尝试每种格式化器
        for (formatter in timeFormatters) {
            try {
                val parsed = LocalDateTime.parse(timeStr.trim(), formatter)
                // 如果只解析出时间（没有日期部分），则补全日期
                if (parsed.year == 1 && parsed.monthValue == 1 && parsed.dayOfMonth == 1) {
                    return LocalDateTime.of(defaultDate, parsed.toLocalTime())
                }
                return parsed
            } catch (e: DateTimeParseException) {
                // 尝试下一个格式化器
            }
        }

        // 尝试仅解析日期
        try {
            val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            val date = LocalDate.parse(timeStr.trim(), dateFormatter)
            return date.atStartOfDay()
        } catch (e: DateTimeParseException) {
            // 忽略
        }

        // 尝试解析"下午2点"这类中文时间描述
        return parseChineseTime(timeStr, defaultDate)
    }

    /**
     * 解析中文时间描述
     * 例如："下午2点", "上午9:30", "14:00"
     */
    private fun parseChineseTime(timeStr: String, defaultDate: LocalDate): LocalDateTime? {
        val trimmed = timeStr.trim()

        // 匹配时间模式
        val timePattern = Regex("""(上午|下午|早上|晚上)?(\d{1,2})[:：]?(\d{0,2})""")
        val match = timePattern.find(trimmed) ?: return null

        val period = match.groupValues[1]
        val hour = match.groupValues[2].toIntOrNull() ?: return null
        val minute = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0

        val actualHour = when (period) {
            "下午", "晚上" -> if (hour < 12) hour + 12 else hour
            "上午", "早上" -> if (hour == 12) 0 else hour
            else -> hour
        }

        return LocalDateTime.of(
            defaultDate.year,
            defaultDate.monthValue,
            defaultDate.dayOfMonth,
            actualHour.coerceIn(0, 23),
            minute.coerceIn(0, 59)
        )
    }

    /**
     * 为需要拍照但未提供photoContext的活动生成默认值
     */
    private fun buildDefaultPhotoContext(activity: String, location: String?): String {
        return buildString {
            append("正在$activity")
            location?.let { append("，地点：$it") }
        }
    }

    /**
     * 从原始JSON字符串解析并校验
     */
    fun parseAndValidate(jsonString: String, defaultDate: LocalDate): List<ScheduleItem> {
        return try {
            // 尝试解析为 List<Map<String, Any?>>
            val type = object : com.google.gson.reflect.TypeToken<List<Map<String, Any?>>>() {}.type
            val rawItems: List<Map<String, Any?>> = gson.fromJson(jsonString, type)
            validate(rawItems, defaultDate)
        } catch (e: JsonSyntaxException) {
            Log.e(tag, "Failed to parse JSON: ${e.message}")
            emptyList()
        } catch (e: Exception) {
            Log.e(tag, "Unexpected error during validation: ${e.message}", e)
            emptyList()
        }
    }
}
