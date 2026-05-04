package com.example.chat.ui.calendar

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.storage.CalendarEventEntity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class ReminderListAdapter(
    private val onItemClick: (CalendarEventEntity) -> Unit,
    private val onCompleteToggle: (CalendarEventEntity) -> Unit
) : ListAdapter<CalendarEventEntity, ReminderListAdapter.ReminderViewHolder>(ReminderDiffCallback()) {

    private val dateFormat = SimpleDateFormat("MM月dd日", Locale.CHINESE)
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.CHINESE)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ReminderViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_reminder, parent, false)
        return ReminderViewHolder(view, onItemClick, onCompleteToggle, dateFormat, timeFormat)
    }

    override fun onBindViewHolder(holder: ReminderViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ReminderViewHolder(
        itemView: View,
        private val onItemClick: (CalendarEventEntity) -> Unit,
        private val onCompleteToggle: (CalendarEventEntity) -> Unit,
        private val dateFormat: SimpleDateFormat,
        private val timeFormat: SimpleDateFormat
    ) : RecyclerView.ViewHolder(itemView) {

        private val checkComplete: android.widget.CheckBox = itemView.findViewById(R.id.checkComplete)
        private val textTitle: TextView = itemView.findViewById(R.id.textTitle)
        private val textContent: TextView = itemView.findViewById(R.id.textContent)
        private val textDateTime: TextView = itemView.findViewById(R.id.textDateTime)
        private val textStatus: TextView = itemView.findViewById(R.id.textStatus)

        fun bind(event: CalendarEventEntity) {
            textTitle.text = event.title
            textContent.text = event.content.ifEmpty { "无备注" }

            val eventTime = Calendar.getInstance().apply { timeInMillis = event.eventTime }
            val dateStr = dateFormat.format(eventTime.time)
            val timeStr = timeFormat.format(eventTime.time)
            textDateTime.text = "$dateStr $timeStr"

            checkComplete.isChecked = event.isCompleted
            checkComplete.setOnClickListener { onCompleteToggle(event) }

            if (event.isCompleted) {
                textTitle.alpha = 0.5f
                textContent.alpha = 0.5f
                textStatus.visibility = View.VISIBLE
                textStatus.text = "已完成"
                textStatus.setTextColor(ContextCompat.getColor(itemView.context, R.color.success))
            } else {
                val now = System.currentTimeMillis()
                if (event.eventTime < now) {
                    textTitle.alpha = 1f
                    textContent.alpha = 1f
                    textStatus.visibility = View.VISIBLE
                    textStatus.text = "已过期"
                    textStatus.setTextColor(ContextCompat.getColor(itemView.context, R.color.error))
                } else {
                    textTitle.alpha = 1f
                    textContent.alpha = 1f
                    textStatus.visibility = View.GONE
                }
            }

            itemView.setOnClickListener { onItemClick(event) }
        }
    }

    class ReminderDiffCallback : DiffUtil.ItemCallback<CalendarEventEntity>() {
        override fun areItemsTheSame(oldItem: CalendarEventEntity, newItem: CalendarEventEntity): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: CalendarEventEntity, newItem: CalendarEventEntity): Boolean {
            return oldItem == newItem
        }
    }
}
