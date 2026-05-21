package com.example.chat.ui.components

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.DialogModernDatePickerBinding
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

/**
 * 现代化莫兰迪风格日期选择器
 *
 * 使用方式：
 * ```kotlin
 * ModernDatePicker.show(childFragmentManager) { selectedDate ->
 *     // 处理选择的日期
 * }
 * ```
 */
class ModernDatePicker : DialogFragment() {

    private var _binding: DialogModernDatePickerBinding? = null
    private val binding get() = _binding!!

    // 当前显示的年月
    private var currentYearMonth: YearMonth = YearMonth.now()

    // 当前选中的日期
    private var selectedDate: LocalDate = LocalDate.now()

    // 最小可选日期（默认为今天）
    private var minDate: LocalDate? = null

    // 最大可选日期
    private var maxDate: LocalDate? = null

    // 日期选择回调
    private var onDateSelected: ((LocalDate) -> Unit)? = null

    // 日期适配器
    private lateinit var dateAdapter: DateGridAdapter

    companion object {
        /**
         * 创建并显示日期选择器
         */
        fun show(
            fragmentManager: androidx.fragment.app.FragmentManager,
            minDate: LocalDate? = null,
            maxDate: LocalDate? = null,
            initialDate: LocalDate? = null,
            onSelected: (LocalDate) -> Unit
        ): ModernDatePicker {
            val picker = ModernDatePicker().apply {
                this.minDate = minDate
                this.maxDate = maxDate
                this.selectedDate = initialDate ?: LocalDate.now()
                this.onDateSelected = onSelected
            }
            picker.show(fragmentManager, "ModernDatePicker")
            return picker
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogModernDatePickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupHeader()
        setupDateGrid()
        setupQuickSelect()
        setupButtons()

        updateDisplay()
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.6f)
            setGravity(android.view.Gravity.BOTTOM)
        }
    }

    private fun setupHeader() {
        binding.btnPrevYear.setOnClickListener {
            currentYearMonth = currentYearMonth.minusMonths(1)
            updateDisplay()
        }

        binding.btnNextYear.setOnClickListener {
            currentYearMonth = currentYearMonth.plusMonths(1)
            updateDisplay()
        }

        binding.layoutYearMonth.setOnClickListener {
            showYearMonthPicker()
        }
    }

    private fun setupDateGrid() {
        dateAdapter = DateGridAdapter(
            minDate = minDate,
            maxDate = maxDate,
            onDateClick = { date ->
                selectedDate = date
                dateAdapter.updateSelected(date)
                updateQuickChips()
            }
        )

        binding.recyclerDates.apply {
            layoutManager = GridLayoutManager(requireContext(), 7)
            adapter = dateAdapter
        }
    }

    private fun setupQuickSelect() {
        binding.chipToday.setOnClickListener {
            selectedDate = LocalDate.now()
            currentYearMonth = YearMonth.from(selectedDate)
            updateDisplay()
        }

        binding.chipTomorrow.setOnClickListener {
            selectedDate = LocalDate.now().plusDays(1)
            currentYearMonth = YearMonth.from(selectedDate)
            updateDisplay()
        }

        binding.chipNextWeek.setOnClickListener {
            selectedDate = LocalDate.now().plusWeeks(1)
            currentYearMonth = YearMonth.from(selectedDate)
            updateDisplay()
        }
    }

    private fun setupButtons() {
        binding.btnConfirm.setOnClickListener {
            onDateSelected?.invoke(selectedDate)
            dismiss()
        }
    }

    private fun updateDisplay() {
        binding.textYear.text = "${currentYearMonth.year}年"
        binding.textMonth.text = "${currentYearMonth.monthValue}月"
        dateAdapter.updateMonth(currentYearMonth, selectedDate)
        updateQuickChips()
    }

    private fun updateQuickChips() {
        val today = LocalDate.now()
        val tomorrow = today.plusDays(1)
        val nextWeek = today.plusWeeks(1)

        binding.chipToday.isChecked = selectedDate == today
        binding.chipTomorrow.isChecked = selectedDate == tomorrow
        binding.chipNextWeek.isChecked = selectedDate == nextWeek
    }

    private fun showYearMonthPicker() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_year_month_picker, null)
        val yearPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.pickerYear)
        val monthPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.pickerMonth)

        val currentYear = java.time.Year.now().value
        yearPicker.minValue = currentYear - 5
        yearPicker.maxValue = currentYear + 5
        yearPicker.value = currentYearMonth.year
        yearPicker.wrapSelectorWheel = false

        monthPicker.minValue = 1
        monthPicker.maxValue = 12
        monthPicker.value = currentYearMonth.monthValue
        monthPicker.wrapSelectorWheel = true
        val monthNames = arrayOf("1月", "2月", "3月", "4月", "5月", "6月", "7月", "8月", "9月", "10月", "11月", "12月")
        monthPicker.displayedValues = monthNames

        // 设置 NumberPicker 文字颜色为黑色
        setNumberPickerTextColor(yearPicker, Color.BLACK)
        setNumberPickerTextColor(monthPicker, Color.BLACK)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("选择年月")
            .setView(dialogView)
            .setPositiveButton("确认") { _, _ ->
                currentYearMonth = YearMonth.of(yearPicker.value, monthPicker.value)
                updateDisplay()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun setNumberPickerTextColor(picker: android.widget.NumberPicker, color: Int) {
        try {
            val field = android.widget.NumberPicker::class.java.getDeclaredField("mSelectorWheelPaint")
            field.isAccessible = true
            val paint = field.get(picker) as? android.graphics.Paint
            paint?.color = color

            val count = picker.childCount
            for (i in 0 until count) {
                val child = picker.getChildAt(i)
                if (child is TextView) {
                    child.setTextColor(color)
                }
            }
            picker.invalidate()
        } catch (e: Exception) {
            // 忽略反射异常
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    inner class DateGridAdapter(
        private var minDate: LocalDate?,
        private var maxDate: LocalDate?,
        private val onDateClick: (LocalDate) -> Unit
    ) : RecyclerView.Adapter<DateViewHolder>() {

        private var dates: List<DateItem> = emptyList()
        private var selectedDate: LocalDate = LocalDate.now()
        private var currentMonth: YearMonth = YearMonth.now()

        fun updateMonth(yearMonth: YearMonth, selected: LocalDate) {
            currentMonth = yearMonth
            selectedDate = selected
            dates = generateDates(yearMonth)
            notifyDataSetChanged()
        }

        fun updateSelected(date: LocalDate) {
            selectedDate = date
            // 如果选择的日期不在当前月份，切换到该月份
            val newMonth = YearMonth.from(date)
            if (newMonth != currentMonth) {
                currentMonth = newMonth
                dates = generateDates(currentMonth)
            } else {
                // 只更新选中状态
                dates = dates.map { item ->
                    if (item.date == null) item
                    else item.copy(isSelected = item.date == selectedDate)
                }
            }
            notifyDataSetChanged()
        }

        private fun generateDates(yearMonth: YearMonth): List<DateItem> {
            val result = mutableListOf<DateItem>()
            val firstDayOfMonth = yearMonth.atDay(1)
            val lastDayOfMonth = yearMonth.atEndOfMonth()

            val firstDayOfWeek = when (firstDayOfMonth.dayOfWeek) {
                DayOfWeek.SUNDAY -> 0
                else -> firstDayOfMonth.dayOfWeek.value
            }

            for (i in 0 until firstDayOfWeek) {
                result.add(DateItem(null, false, false, false))
            }

            val today = LocalDate.now()
            for (day in 1..lastDayOfMonth.dayOfMonth) {
                val date = yearMonth.atDay(day)
                val isToday = date == today
                val isSelected = date == selectedDate
                val isDisabled = (minDate != null && date < minDate!!) ||
                                 (maxDate != null && date > maxDate!!)
                result.add(DateItem(date, isToday, isSelected, isDisabled))
            }

            return result
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DateViewHolder {
            val view = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    (44 * resources.displayMetrics.density).toInt()
                )
                gravity = android.view.Gravity.CENTER
                textSize = 15f
            }
            return DateViewHolder(view)
        }

        override fun onBindViewHolder(holder: DateViewHolder, position: Int) {
            val item = dates[position]
            holder.bind(item, onDateClick)
        }

        override fun getItemCount(): Int = dates.size
    }

    inner class DateViewHolder(private val view: TextView) : RecyclerView.ViewHolder(view) {

        fun bind(item: DateItem, onDateClick: (LocalDate) -> Unit) {
            if (item.date == null) {
                view.text = ""
                view.isEnabled = false
                view.background = null
                return
            }

            view.text = item.date.dayOfMonth.toString()
            view.isEnabled = !item.isDisabled

            when {
                item.isDisabled -> {
                    view.setTextColor(ContextCompat.getColor(view.context, R.color.text_hint))
                    view.background = null
                }
                item.isSelected -> {
                    view.setTextColor(ContextCompat.getColor(view.context, R.color.white))
                    view.background = ContextCompat.getDrawable(view.context, R.drawable.miku_button_primary)
                }
                item.isToday -> {
                    view.setTextColor(ContextCompat.getColor(view.context, R.color.primary))
                    view.background = ContextCompat.getDrawable(view.context, R.drawable.miku_button_secondary_modern)
                }
                else -> {
                    view.setTextColor(ContextCompat.getColor(view.context, R.color.text_primary))
                    view.background = null
                }
            }

            if (!item.isDisabled) {
                view.setOnClickListener {
                    onDateClick(item.date)
                }
            } else {
                view.setOnClickListener(null)
            }
        }
    }

    data class DateItem(
        val date: LocalDate?,
        val isToday: Boolean,
        val isSelected: Boolean,
        val isDisabled: Boolean
    )
}
