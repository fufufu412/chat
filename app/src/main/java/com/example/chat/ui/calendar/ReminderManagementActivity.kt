package com.example.chat.ui.calendar

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.notification.ReminderScheduler
import com.example.chat.infra.storage.CalendarEventDao
import com.example.chat.infra.storage.CalendarEventEntity
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class ReminderManagementActivity : AppCompatActivity() {

    @Inject
    lateinit var calendarEventDao: CalendarEventDao

    private lateinit var reminderScheduler: ReminderScheduler
    private lateinit var adapter: ReminderListAdapter

    private val dateFormat = SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINESE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reminder_management)

        reminderScheduler = ReminderScheduler(this)

        initViews()
        observeReminders()
    }

    private fun initViews() {
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }

        val recyclerView = findViewById<RecyclerView>(R.id.recyclerReminders)
        recyclerView.layoutManager = LinearLayoutManager(this)
        adapter = ReminderListAdapter(
            onItemClick = { event -> showEventDetail(event) },
            onCompleteToggle = { event -> toggleComplete(event) }
        )
        recyclerView.adapter = adapter

        // Swipe to delete
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                val event = adapter.currentList[position]
                deleteEventWithUndo(event, position)
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(recyclerView)
    }

    private fun observeReminders() {
        lifecycleScope.launch {
            calendarEventDao.getAllEvents().collectLatest { events ->
                // Sort: upcoming first, then by time
                val sorted = events.sortedBy { it.eventTime }
                adapter.submitList(sorted)
                updateEmptyState(sorted.isEmpty())
            }
        }
    }

    private fun updateEmptyState(isEmpty: Boolean) {
        findViewById<View>(R.id.emptyState).visibility = if (isEmpty) View.VISIBLE else View.GONE
        findViewById<RecyclerView>(R.id.recyclerReminders).visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun showEventDetail(event: CalendarEventEntity) {
        val eventTime = Calendar.getInstance().apply { timeInMillis = event.eventTime }
        val dateStr = dateFormat.format(eventTime.time)
        val status = if (event.isCompleted) "已完成" else "未完成"

        com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle(event.title)
            .setMessage("日期: $dateStr\n状态: $status\n\n${event.content}")
            .setNeutralButton(if (event.isCompleted) "标记未完成" else "标记完成") { _, _ -> toggleComplete(event) }
            .setPositiveButton("删除") { _, _ -> deleteEvent(event) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun toggleComplete(event: CalendarEventEntity) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.setEventCompleted(event.id, !event.isCompleted)
            }
        }
    }

    private fun deleteEvent(event: CalendarEventEntity) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.deleteEvent(event)
            }
            reminderScheduler.cancelReminder(event.id)
            Snackbar.make(findViewById(R.id.rootContainer), "提醒已删除", Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun deleteEventWithUndo(event: CalendarEventEntity, position: Int) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.deleteEvent(event)
            }
            reminderScheduler.cancelReminder(event.id)

            Snackbar.make(findViewById(R.id.rootContainer), "提醒已删除", Snackbar.LENGTH_LONG)
                .setAction("撤销") {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            calendarEventDao.insertEvent(event)
                        }
                        if (event.eventTime > System.currentTimeMillis()) {
                            reminderScheduler.scheduleReminder(event)
                        }
                    }
                }
                .show()
        }
    }
}
