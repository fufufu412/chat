package com.example.chat.ui.calendar

import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.example.chat.R
import com.example.chat.infra.notification.ReminderScheduler
import com.example.chat.infra.storage.CalendarEventDao
import com.example.chat.infra.storage.CalendarEventEntity
import com.example.chat.ui.calendar.adapter.CalendarMonthPagerAdapter
import com.example.chat.ui.calendar.adapter.ReminderListAdapter
import com.example.chat.ui.calendar.widget.WheelTimePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class CalendarActivity : AppCompatActivity() {

    @Inject
    lateinit var calendarEventDao: CalendarEventDao

    private lateinit var calendar: Calendar
    private lateinit var monthYearText: TextView
    private lateinit var reminderScheduler: ReminderScheduler
    private lateinit var todayRemindersAdapter: ReminderListAdapter

    private val dateFormat = SimpleDateFormat("yyyy年 MM月", Locale.CHINESE)
    private val fullDateFormat = SimpleDateFormat("yyyy年 MM月 dd日", Locale.CHINESE)

    // ViewPager2 adapter for month pages
    private lateinit var monthPagerAdapter: CalendarMonthPagerAdapter

    // Reference to ViewPager2
    private lateinit var viewPager: ViewPager2

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_calendar)

        calendar = Calendar.getInstance()
        reminderScheduler = ReminderScheduler(this)

        initViews()
        setupCalendar()
        observeTodayReminders()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun initViews() {
        monthYearText = findViewById(R.id.textMonthYear)

        // Click on month/year text to show year-month picker
        monthYearText.setOnClickListener {
            showYearMonthPicker()
        }

        // Month navigation buttons
        findViewById<ImageButton>(R.id.btnPrevMonth).setOnClickListener {
            val currentPos = viewPager.currentItem
            if (currentPos > 0) {
                viewPager.setCurrentItem(currentPos - 1, true)
            }
        }

        findViewById<ImageButton>(R.id.btnNextMonth).setOnClickListener {
            val currentPos = viewPager.currentItem
            viewPager.setCurrentItem(currentPos + 1, true)
        }

        // Setup ViewPager2 for swipe month navigation
        viewPager = findViewById(R.id.viewPagerCalendar)
        monthPagerAdapter = CalendarMonthPagerAdapter(
            context = this,
            onDayClick = { day -> showDayEvents(day) },
            onDayLongClick = { showAddEventDialog() }
        )
        viewPager.adapter = monthPagerAdapter

        // Set initial month
        viewPager.post {
            // Start with current month in the middle of the pager
            val initialPosition = monthPagerAdapter.getInitialPosition()
            viewPager.setCurrentItem(initialPosition, false)
        }

        // Listen for page changes to update the header text
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                val monthData = monthPagerAdapter.getMonthData(position)
                calendar.time = monthData.first.time
                monthYearText.text = dateFormat.format(calendar.time)
                loadMonthEvents(position)
            }
        })

        // Today's reminders RecyclerView
        val todayRecyclerView = findViewById<RecyclerView>(R.id.recyclerTodayReminders)
        todayRecyclerView.layoutManager = LinearLayoutManager(this)
        todayRemindersAdapter = ReminderListAdapter(
            onItemClick = { event -> showEventDetail(event) },
            onCompleteToggle = { event -> toggleComplete(event) }
        )
        todayRecyclerView.adapter = todayRemindersAdapter

        // Swipe to delete for today's reminders
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                val event = todayRemindersAdapter.currentList[position]
                deleteEventWithUndo(event)
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(todayRecyclerView)

        // FAB to add new reminder
        findViewById<ImageButton>(R.id.fabAddReminder).setOnClickListener {
            showAddEventDialog()
        }
    }

    private fun setupCalendar() {
        monthYearText.text = dateFormat.format(calendar.time)
    }

    private fun showYearMonthPicker() {
        val currentYear = calendar.get(Calendar.YEAR)
        val currentMonth = calendar.get(Calendar.MONTH) + 1

        val dialogView = layoutInflater.inflate(R.layout.dialog_year_month_picker, null)
        val yearPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.pickerYear)
        val monthPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.pickerMonth)

        // Year picker: from 2000 to 2100
        yearPicker.minValue = 2000
        yearPicker.maxValue = 2100
        yearPicker.value = currentYear
        yearPicker.wrapSelectorWheel = false

        // Month picker: 1-12
        monthPicker.minValue = 1
        monthPicker.maxValue = 12
        monthPicker.value = currentMonth
        monthPicker.wrapSelectorWheel = true
        // Display month names
        val monthNames = arrayOf("1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月")
        monthPicker.displayedValues = monthNames

        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle("选择年月")
            .setView(dialogView)
            .setPositiveButton("确认") { _, _ ->
                val selectedYear = yearPicker.value
                val selectedMonth = monthPicker.value
                jumpToYearMonth(selectedYear, selectedMonth)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun jumpToYearMonth(year: Int, month: Int) {
        // Calculate position for target year/month
        val targetCalendar = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }

        val baseCalendar = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        // Calculate month difference
        val monthOffset = ((year - baseCalendar.get(Calendar.YEAR)) * 12 +
                (month - 1 - baseCalendar.get(Calendar.MONTH)))
        val targetPosition = monthPagerAdapter.getInitialPosition() + monthOffset

        // Update text
        calendar.time = targetCalendar.time
        monthYearText.text = dateFormat.format(calendar.time)

        // Jump to position
        viewPager.setCurrentItem(targetPosition, true)
        loadMonthEvents(targetPosition)
    }

    private fun observeTodayReminders() {
        lifecycleScope.launch {
            val (startOfDay, endOfDay) = getTodayRange()
            calendarEventDao.getEventsForDay(startOfDay, endOfDay).collectLatest { events ->
                val sorted = events.sortedBy { it.eventTime }
                todayRemindersAdapter.submitList(sorted)
                findViewById<View>(R.id.textNoReminders).visibility =
                    if (sorted.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun getTodayRange(): Pair<Long, Long> {
        val today = Calendar.getInstance()
        today.set(Calendar.HOUR_OF_DAY, 0)
        today.set(Calendar.MINUTE, 0)
        today.set(Calendar.SECOND, 0)
        today.set(Calendar.MILLISECOND, 0)
        val startOfDay = today.timeInMillis

        today.add(Calendar.DAY_OF_MONTH, 1)
        val endOfDay = today.timeInMillis

        return Pair(startOfDay, endOfDay)
    }

    private fun loadMonthEvents(position: Int) {
        lifecycleScope.launch {
            val monthData = monthPagerAdapter.getMonthData(position)
            val (startOfDay, endOfDay) = getMonthRange(monthData.first)
            calendarEventDao.getEventsForDay(startOfDay, endOfDay).collectLatest { events ->
                monthPagerAdapter.updateMonthEvents(position, events)
            }
        }
    }

    private fun getMonthRange(baseCalendar: Calendar): Pair<Long, Long> {
        val startCalendar = baseCalendar.clone() as Calendar
        startCalendar.set(Calendar.DAY_OF_MONTH, 1)
        startCalendar.set(Calendar.HOUR_OF_DAY, 0)
        startCalendar.set(Calendar.MINUTE, 0)
        startCalendar.set(Calendar.SECOND, 0)
        startCalendar.set(Calendar.MILLISECOND, 0)

        val endCalendar = baseCalendar.clone() as Calendar
        endCalendar.set(Calendar.DAY_OF_MONTH, 1)
        endCalendar.add(Calendar.MONTH, 1)
        endCalendar.set(Calendar.HOUR_OF_DAY, 0)
        endCalendar.set(Calendar.MINUTE, 0)
        endCalendar.set(Calendar.SECOND, 0)
        endCalendar.set(Calendar.MILLISECOND, 0)

        return Pair(startCalendar.timeInMillis, endCalendar.timeInMillis)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun showDayEvents(day: Int) {
        val dayCalendar = calendar.clone() as Calendar
        dayCalendar.set(Calendar.DAY_OF_MONTH, day)
        dayCalendar.set(Calendar.HOUR_OF_DAY, 0)
        dayCalendar.set(Calendar.MINUTE, 0)
        dayCalendar.set(Calendar.SECOND, 0)
        dayCalendar.set(Calendar.MILLISECOND, 0)

        val startOfDay = dayCalendar.timeInMillis
        val endOfDay = startOfDay + 24 * 60 * 60 * 1000

        lifecycleScope.launch {
            val events = withContext(Dispatchers.IO) {
                calendarEventDao.getUpcomingEvents(0)
                    .filter { it.eventTime in startOfDay..<endOfDay }
            }

            if (events.isEmpty()) {
                showAddEventDialog(day)
            } else {
                showEventsListDialog(day, events.sortedBy { it.eventTime })
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun showAddEventDialog(day: Int? = null) {
        val targetDay = day ?: calendar.get(Calendar.DAY_OF_MONTH)

        val eventCalendar = calendar.clone() as Calendar
        eventCalendar.set(Calendar.DAY_OF_MONTH, targetDay)
        eventCalendar.set(Calendar.HOUR_OF_DAY, 12)
        eventCalendar.set(Calendar.MINUTE, 0)

        val selectedDate = eventCalendar.timeInMillis
        var selectedHour = eventCalendar.get(Calendar.HOUR_OF_DAY)
        var selectedMinute = eventCalendar.get(Calendar.MINUTE)

        val dialogView = layoutInflater.inflate(R.layout.dialog_add_event, null)
        val editTitle = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editEventTitle)
        val editContent = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editEventContent)
        val textDate = dialogView.findViewById<TextView>(R.id.textSelectedDate)
        val wheelTimePicker = dialogView.findViewById<WheelTimePicker>(R.id.wheelTimePicker)

        wheelTimePicker.setTime(selectedHour, selectedMinute)
        updateDateDisplay(selectedDate, textDate)

        textDate.setOnClickListener {
            // 将时间戳转换为 LocalDate
            val initialDate = java.time.Instant.ofEpochMilli(selectedDate)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDate()

            com.example.chat.ui.components.ModernDatePicker.show(
                fragmentManager = supportFragmentManager,
                initialDate = initialDate
            ) { date ->
                // 将 LocalDate 转换回时间戳
                val newDateMillis = date.atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant().toEpochMilli()
                updateDateDisplay(newDateMillis, textDate)
            }
        }

        wheelTimePicker.setOnTimeChangedListener { hour, minute ->
            selectedHour = hour
            selectedMinute = minute
        }

        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle("添加提醒")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val title = editTitle.text.toString().trim()
                val content = editContent.text.toString().trim()

                if (title.isNotEmpty()) {
                    val finalCalendar = Calendar.getInstance().apply {
                        timeInMillis = selectedDate
                        set(Calendar.HOUR_OF_DAY, selectedHour)
                        set(Calendar.MINUTE, selectedMinute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    saveEvent(title, content, finalCalendar.timeInMillis)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun showEventsListDialog(day: Int, events: List<CalendarEventEntity>) {
        val timeFormat = SimpleDateFormat("HH:mm", Locale.CHINESE)
        val eventStrings = events.map { event ->
            val timeStr = timeFormat.format(event.eventTime)
            val status = if (event.isCompleted) "✓" else "○"
            "$timeStr - ${event.title} $status"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle("${day}日 的提醒")
            .setItems(eventStrings) { _, which ->
                showEventDetail(events[which])
            }
            .setPositiveButton("添加") { _, _ -> showAddEventDialog(day) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showEventDetail(event: CalendarEventEntity) {
        val eventTime = Calendar.getInstance().apply { timeInMillis = event.eventTime }
        val dateStr = fullDateFormat.format(eventTime.time)
        val timeFormat = SimpleDateFormat("HH:mm", Locale.CHINESE)
        val timeStr = timeFormat.format(eventTime.time)

        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle(event.title)
            .setMessage("日期: $dateStr\n时间: $timeStr\n\n${event.content}")
            .setNeutralButton(if (event.isCompleted) "标记未完成" else "标记完成") { _, _ ->
                toggleComplete(event)
            }
            .setNegativeButton("关闭", null)
            .setPositiveButton("删除") { _, _ ->
                deleteEvent(event)
            }
            .show()
    }

    private fun updateDateDisplay(dateMillis: Long, textDate: TextView) {
        val cal = Calendar.getInstance().apply { timeInMillis = dateMillis }
        textDate.text = fullDateFormat.format(cal.time)
    }

    private fun saveEvent(title: String, content: String, eventTime: Long) {
        val event = CalendarEventEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            content = content,
            eventTime = eventTime
        )

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.insertEvent(event)
            }
            if (eventTime > System.currentTimeMillis()) {
                reminderScheduler.scheduleReminder(event)
            }
            Snackbar.make(findViewById(R.id.rootContainer), "提醒已保存", Snackbar.LENGTH_SHORT).show()
            // Refresh current month view
            val currentPos = viewPager.currentItem
            monthPagerAdapter.refreshMonth(currentPos)
        }
    }

    private fun deleteEvent(event: CalendarEventEntity) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.deleteEvent(event)
            }
            reminderScheduler.cancelReminder(event.id)
            Snackbar.make(findViewById(R.id.rootContainer), "提醒已删除", Snackbar.LENGTH_SHORT).show()
            val currentPos = viewPager.currentItem
            monthPagerAdapter.refreshMonth(currentPos)
        }
    }

    private fun deleteEventWithUndo(event: CalendarEventEntity) {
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
            val currentPos = viewPager.currentItem
            monthPagerAdapter.refreshMonth(currentPos)
        }
    }

    private fun toggleComplete(event: CalendarEventEntity) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                calendarEventDao.setEventCompleted(event.id, !event.isCompleted)
            }
            val currentPos = viewPager.currentItem
            monthPagerAdapter.refreshMonth(currentPos)
        }
    }
}
