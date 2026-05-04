package com.example.chat.ui.calendar

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.storage.CalendarEventEntity
import java.util.Calendar

/**
 * ViewPager2 adapter for swiping between months in the calendar
 */
class CalendarMonthPagerAdapter(
    private val context: Context,
    private val onDayClick: (Int) -> Unit,
    private val onDayLongClick: () -> Unit
) : RecyclerView.Adapter<CalendarMonthPagerAdapter.MonthViewHolder>() {

    // Generate months from -120 to +120 months from current (10 years range)
    private val calendarOffset = 120
    private val totalMonths = calendarOffset * 2 + 1

    // Cache for month data
    private val monthDataCache = mutableMapOf<Int, Pair<Calendar, List<DayItem>>>()
    private val monthEventsCache = mutableMapOf<Int, Map<Int, List<CalendarEventEntity>>>()

    // Reference to the current ViewPager
    private var viewPager: androidx.viewpager2.widget.ViewPager2? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MonthViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_calendar_month, parent, false)
        return MonthViewHolder(view)
    }

    override fun onBindViewHolder(holder: MonthViewHolder, position: Int) {
        val monthData = getMonthData(position)
        holder.bind(monthData.first, monthData.second)
    }

    override fun getItemCount(): Int = totalMonths

    fun getInitialPosition(): Int = calendarOffset

    fun getMonthData(position: Int): Pair<Calendar, List<DayItem>> {
        if (monthDataCache.containsKey(position)) {
            return monthDataCache[position]!!
        }

        val baseCalendar = Calendar.getInstance()
        baseCalendar.add(Calendar.MONTH, position - calendarOffset)
        baseCalendar.set(Calendar.DAY_OF_MONTH, 1)
        baseCalendar.set(Calendar.HOUR_OF_DAY, 0)
        baseCalendar.set(Calendar.MINUTE, 0)
        baseCalendar.set(Calendar.SECOND, 0)
        baseCalendar.set(Calendar.MILLISECOND, 0)

        val days = generateDaysForMonth(baseCalendar)
        val result = Pair(baseCalendar.clone() as Calendar, days)
        monthDataCache[position] = result
        return result
    }

    fun updateMonthEvents(position: Int, events: List<CalendarEventEntity>) {
        val eventsMap = events.groupBy { event ->
            val eventCal = Calendar.getInstance().apply { timeInMillis = event.eventTime }
            eventCal.get(Calendar.DAY_OF_MONTH)
        }
        monthEventsCache[position] = eventsMap
        notifyItemChanged(position)
    }

    fun refreshMonth(position: Int) {
        // Clear cache for this position to force regeneration
        monthDataCache.remove(position)
        // Re-bind to refresh
        notifyItemChanged(position)
    }

    private fun generateDaysForMonth(baseCalendar: Calendar): List<DayItem> {
        val days = mutableListOf<DayItem>()

        val tempCalendar = baseCalendar.clone() as Calendar
        tempCalendar.set(Calendar.DAY_OF_MONTH, 1)

        val firstDayOfWeek = tempCalendar.get(Calendar.DAY_OF_WEEK) - 1
        val daysInMonth = tempCalendar.getActualMaximum(Calendar.DAY_OF_MONTH)

        // Add empty days for padding
        repeat(firstDayOfWeek) {
            days.add(DayItem("", false, false, dayOfWeek = 0))
        }

        val today = Calendar.getInstance()
        val isCurrentMonth = baseCalendar.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
                baseCalendar.get(Calendar.MONTH) == today.get(Calendar.MONTH)

        for (day in 1..daysInMonth) {
            tempCalendar.set(Calendar.DAY_OF_MONTH, day)
            val dayOfWeek = tempCalendar.get(Calendar.DAY_OF_WEEK) - 1  // 0=Sunday
            val isToday = isCurrentMonth && day == today.get(Calendar.DAY_OF_MONTH)
            days.add(DayItem(day.toString(), true, isToday, dayOfWeek = dayOfWeek))
        }

        return days
    }

    inner class MonthViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val recyclerView: RecyclerView = itemView.findViewById(R.id.recyclerDays)

        fun bind(baseCalendar: Calendar, days: List<DayItem>) {
            // Apply events to days
            val position = adapterPosition
            val eventsMap = monthEventsCache[position] ?: emptyMap()
            val daysWithEvents = days.map { dayItem ->
                if (dayItem.isDay && eventsMap.containsKey(dayItem.day.toIntOrNull())) {
                    dayItem.copy(hasEvents = true, eventCount = eventsMap[dayItem.day.toIntOrNull()]?.size ?: 0)
                } else {
                    dayItem
                }
            }

            recyclerView.layoutManager = GridLayoutManager(context, 7)
            val adapter = DaysAdapter { day ->
                if (day > 0) {
                    onDayClick(day)
                }
            }
            recyclerView.adapter = adapter
            adapter.submitList(daysWithEvents)

            recyclerView.setOnLongClickListener {
                onDayLongClick()
                true
            }
        }
    }
}
