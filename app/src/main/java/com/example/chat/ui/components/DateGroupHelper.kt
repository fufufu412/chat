package com.example.chat.ui.components

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 日期分组工具
 * 用于行程列表按日期分组显示
 */
object DateGroupHelper {

    /**
     * 格式化日期为分组标题
     * - 七天之内：显示相对日期（今天、明天、昨天、X天前）
     * - 七天之外：显示"七天前"
     */
    fun formatGroupTitle(date: LocalDate): String {
        val today = LocalDate.now()
        val daysDiff = ChronoUnit.DAYS.between(date, today).toInt()

        return when {
            daysDiff == 0 -> "今天"
            daysDiff == -1 -> "明天"
            daysDiff == 1 -> "昨天"
            daysDiff in 2..6 -> "${daysDiff}天前"
            daysDiff in -6..-1 -> "${-daysDiff}天后"
            daysDiff > 6 -> "七天前"
            else -> "七天后"
        }
    }

    /**
     * 格式化完整日期
     */
    fun formatFullDate(date: LocalDate): String {
        return date.format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"))
    }

    /**
     * 判断是否为同一天
     */
    fun isSameDay(date1: LocalDate?, date2: LocalDate?): Boolean {
        if (date1 == null || date2 == null) return false
        return date1 == date2
    }
}
