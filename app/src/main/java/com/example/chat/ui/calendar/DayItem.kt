package com.example.chat.ui.calendar

data class DayItem(
    val day: String,
    val isDay: Boolean,
    val isToday: Boolean,
    val hasEvents: Boolean = false,
    val eventCount: Int = 0,
    val dayOfWeek: Int = 0  // 0=Sunday, 1=Monday, ..., 6=Saturday
)
