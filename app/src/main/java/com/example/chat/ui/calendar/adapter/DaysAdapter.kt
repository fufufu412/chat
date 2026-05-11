package com.example.chat.ui.calendar.adapter
import com.example.chat.ui.calendar.model.DayItem

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R

class DaysAdapter(
    private val onDayClick: (Int) -> Unit
) : ListAdapter<DayItem, DaysAdapter.DayViewHolder>(DayDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DayViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_calendar_day, parent, false)
        return DayViewHolder(view, onDayClick)
    }

    override fun onBindViewHolder(holder: DayViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class DayViewHolder(
        itemView: View,
        private val onDayClick: (Int) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val textDay: TextView = itemView.findViewById(R.id.textDay)
        private val todayBackground: View = itemView.findViewById(R.id.todayBackground)
        private val dayContainer: FrameLayout = itemView.findViewById(R.id.dayContainer)
        private val eventIndicator: View = itemView.findViewById(R.id.eventIndicator)

        fun bind(item: DayItem) {
            textDay.text = item.day

            if (!item.isDay) {
                // Empty cell
                textDay.text = ""
                textDay.isClickable = false
                todayBackground.visibility = View.GONE
                eventIndicator.visibility = View.GONE
                dayContainer.isClickable = false
                return
            }

            // Set text color based on day type
            val context = itemView.context
            if (item.isToday) {
                // Today: white text on primary background
                textDay.setTextColor(ContextCompat.getColor(context, R.color.miku_white))
                todayBackground.visibility = View.VISIBLE
            } else {
                // Regular day
                todayBackground.visibility = View.GONE
                val textColor = when (item.dayOfWeek) {
                    0, 6 -> ContextCompat.getColor(context, R.color.error)  // Sunday or Saturday
                    else -> ContextCompat.getColor(context, R.color.text_primary)
                }
                textDay.setTextColor(textColor)
            }

            // Show event indicator
            eventIndicator.visibility = if (item.hasEvents) View.VISIBLE else View.GONE

            // Set click listener
            dayContainer.isClickable = true
            dayContainer.setOnClickListener {
                item.day.toIntOrNull()?.let { day -> onDayClick(day) }
            }
        }
    }

    class DayDiffCallback : DiffUtil.ItemCallback<DayItem>() {
        override fun areItemsTheSame(oldItem: DayItem, newItem: DayItem): Boolean {
            return oldItem.day == newItem.day && oldItem.isToday == newItem.isToday
        }

        override fun areContentsTheSame(oldItem: DayItem, newItem: DayItem): Boolean {
            return oldItem == newItem
        }
    }
}
