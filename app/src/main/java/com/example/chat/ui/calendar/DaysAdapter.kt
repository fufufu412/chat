package com.example.chat.ui.calendar

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
        private val eventIndicator: View = itemView.findViewById(R.id.eventIndicator)

        fun bind(item: DayItem) {
            textDay.text = item.day

            if (!item.isDay) {
                textDay.text = ""
                textDay.setClickable(false)
                textDay.setBackgroundResource(0)
                eventIndicator.visibility = View.GONE
                return
            }

            if (item.isToday) {
                textDay.setTextColor(ContextCompat.getColor(itemView.context, R.color.miku_white))
                textDay.setBackgroundResource(R.drawable.miku_dot_pink)
            } else {
                // Black by default, red for Saturday (6) and Sunday (0)
                val textColor = when (item.dayOfWeek) {
                    0, 6 -> Color.RED  // Sunday or Saturday
                    else -> Color.BLACK
                }
                textDay.setTextColor(textColor)
                textDay.setBackgroundResource(0)
            }

            // Show event indicator
            eventIndicator.visibility = if (item.hasEvents) View.VISIBLE else View.GONE

            // Set click listener
            textDay.setClickable(true)
            textDay.setOnClickListener {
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
