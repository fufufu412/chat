package com.example.chat.infra.scheduler.parser

import android.util.Log
import com.example.chat.infra.scheduler.model.ScheduleItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ICS (iCalendar) 文件解析器
 * 支持导入标准ICS格式的日历文件
 */
@Singleton
class IcsParser @Inject constructor() {
    private val tag = "IcsParser"

    companion object {
        // ICS 日期时间格式
        private val DTSTART_PATTERN = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        private val DTSTART_DATE_PATTERN = DateTimeFormatter.ofPattern("yyyyMMdd")
        private val DTEND_PATTERN = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        private val DTEND_DATE_PATTERN = DateTimeFormatter.ofPattern("yyyyMMdd")
    }

    /**
     * 解析ICS文件内容
     * @param icsContent ICS文件文本内容
     * @param defaultDate 默认日期（当ICS中没有日期时使用）
     * @return 解析后的ScheduleItem列表
     */
    fun parse(icsContent: String, defaultDate: LocalDate = LocalDate.now()): List<ScheduleItem> {
        Log.d(tag, "Parsing ICS content, length: ${icsContent.length}")

        val items = mutableListOf<ScheduleItem>()

        // 按VEVENT分割每个事件
        val eventBlocks = splitEvents(icsContent)

        Log.d(tag, "Found ${eventBlocks.size} events in ICS")

        for (block in eventBlocks) {
            try {
                val item = parseEvent(block, defaultDate)
                if (item != null) {
                    items.add(item)
                }
            } catch (e: Exception) {
                Log.w(tag, "Failed to parse event block: ${e.message}")
            }
        }

        return items.sortedBy { it.datetime }
    }

    /**
     * 分割ICS内容中的各个VEVENT块
     */
    private fun splitEvents(icsContent: String): List<String> {
        val events = mutableListOf<String>()
        val lines = icsContent.lines()

        var currentEvent = StringBuilder()
        var inEvent = false

        for (line in lines) {
            val trimmedLine = line.trim()

            when {
                trimmedLine.startsWith("BEGIN:VEVENT") -> {
                    inEvent = true
                    currentEvent = StringBuilder()
                    currentEvent.appendLine(line)
                }
                trimmedLine.startsWith("END:VEVENT") -> {
                    currentEvent.appendLine(line)
                    if (inEvent) {
                        events.add(currentEvent.toString())
                    }
                    inEvent = false
                }
                inEvent -> {
                    currentEvent.appendLine(line)
                }
            }
        }

        return events
    }

    /**
     * 解析单个VEVENT块
     */
    private fun parseEvent(block: String, defaultDate: LocalDate): ScheduleItem? {
        val lines = block.lines()
        val properties = mutableMapOf<String, String>()

        // 解析每一行，处理多行值的情况
        var currentKey: String? = null
        var currentValue: StringBuilder? = null

        for (line in lines) {
            // 处理行延续（以空格或tab开头的行属于上一行）
            if (line.startsWith(" ") || line.startsWith("\t")) {
                currentValue?.append(line.trim())
                continue
            }

            // 保存上一行的值
            currentKey?.let { key ->
                currentValue?.toString()?.let { value ->
                    properties[key] = value
                }
            }

            // 解析新行
            val colonIndex = line.indexOf(':')
            if (colonIndex > 0) {
                currentKey = line.substring(0, colonIndex)
                currentValue = StringBuilder(line.substring(colonIndex + 1))
            }
        }

        // 保存最后一行
        currentKey?.let { key ->
            currentValue?.toString()?.let { value ->
                properties[key] = value
            }
        }

        // 提取关键属性
        val uid = properties["UID"] ?: return null
        val summary = properties["SUMMARY"] ?: "日程"
        val location = properties["LOCATION"]

        // 解析时间
        val datetime = parseDateTime(properties["DTSTART"], properties["DTEND"], defaultDate)
            ?: return null

        // 生成唯一ID
        val id = "ics_${uid.hashCode()}"

        // 判断是否需要拍照（默认不需要，除非是特殊活动）
        val needPhoto = isImportantActivity(summary)

        return ScheduleItem(
            id = id,
            datetime = datetime,
            activity = summary,
            location = location,
            needPhoto = needPhoto,
            photoContext = if (needPhoto) "在$location 进行 $summary" else null,
            dressCode = inferDressCode(summary)
        )
    }

    /**
     * 解析日期时间
     */
    private fun parseDateTime(
        dtstart: String?,
        dtend: String?,
        defaultDate: LocalDate
    ): LocalDateTime? {
        if (dtstart == null) return null

        return try {
            // 尝试解析完整日期时间格式 (yyyyMMdd'T'HHmmss)
            when {
                dtstart.contains("T") -> {
                    LocalDateTime.parse(dtstart, DTSTART_PATTERN)
                }
                // 纯日期格式 (yyyyMMdd)
                else -> {
                    val date = java.time.LocalDate.parse(dtstart, DTSTART_DATE_PATTERN)
                    // 如果有结束时间，用它；否则默认当天9:00
                    if (dtend != null && dtend.contains("T")) {
                        val endTime = LocalDateTime.parse(dtend, DTEND_PATTERN)
                        LocalDateTime.of(date.year, date.month, date.dayOfMonth,
                            endTime.hour, endTime.minute)
                    } else if (dtend != null && !dtend.contains("T")) {
                        val endDate = java.time.LocalDate.parse(dtend, DTEND_DATE_PATTERN)
                        LocalDateTime.of(date.year, date.month, date.dayOfMonth, 9, 0)
                    } else {
                        LocalDateTime.of(date.year, date.month, date.dayOfMonth, 9, 0)
                    }
                }
            }
        } catch (e: DateTimeParseException) {
            Log.w(tag, "Failed to parse datetime: dtstart=$dtstart, dtend=$dtend, error=${e.message}")
            // 尝试使用默认日期
            try {
                if (dtstart.length == 8) {
                    val date = java.time.LocalDate.parse(dtstart, DTSTART_DATE_PATTERN)
                    LocalDateTime.of(date.year, date.month, date.dayOfMonth, 9, 0)
                } else {
                    null
                }
            } catch (e2: Exception) {
                null
            }
        }
    }

    /**
     * 判断是否为重要活动（需要拍照）
     */
    private fun isImportantActivity(summary: String): Boolean {
        val importantKeywords = listOf(
            "会议", "拜访", "面试", "签约", "演讲", "汇报",
            "培训", "活动", "庆典", "婚礼", "生日", "纪念日",
            "商务", "谈判", "发布", "开幕", "闭幕"
        )
        return importantKeywords.any { summary.contains(it, ignoreCase = true) }
    }

    /**
     * 根据活动推断穿着要求
     */
    private fun inferDressCode(summary: String): String? {
        return when {
            summary.contains("正式", ignoreCase = true) ||
            summary.contains("会议", ignoreCase = true) ||
            summary.contains("商务", ignoreCase = true) -> "商务正装"
            summary.contains("休闲", ignoreCase = true) -> "休闲装"
            summary.contains("运动", ignoreCase = true) -> "运动装"
            summary.contains("户外", ignoreCase = true) -> "户外装"
            else -> "商务休闲"
        }
    }

    /**
     * 检测文本是否为ICS格式
     */
    fun isIcsFormat(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.startsWith("BEGIN:VCALENDAR") ||
               trimmed.contains("BEGIN:VEVENT") ||
               trimmed.contains("VERSION:2.0")
    }
}
