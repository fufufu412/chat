package com.example.chat.ui.calendar

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.example.chat.R
import com.example.chat.databinding.ActivityItineraryBinding
import com.example.chat.infra.scheduler.EventEngine
import com.example.chat.infra.scheduler.IcsParser
import com.example.chat.infra.scheduler.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.SyncResult
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

/**
 * 行程管理独立界面
 * 支持三种模式：
 * 1. 文本输入 - 自然语言描述行程
 * 2. 文件导入 - 导入ICS日历文件
 * 3. 历史行程 - 查看和管理历史行程
 */
@AndroidEntryPoint
class ItineraryActivity : AppCompatActivity() {

    @Inject
    lateinit var eventEngine: EventEngine

    @Inject
    lateinit var icsParser: IcsParser

    private lateinit var binding: ActivityItineraryBinding

    private val viewModel: ItineraryViewModel by viewModels()

    // File picker result
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                handleFileSelected(uri)
            }
        }
    }

    // Current selected date
    private var selectedDate: LocalDate = LocalDate.now()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityItineraryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initViews()
        setupViewPager()
        observeState()
    }

    private fun initViews() {
        binding.btnBack.setOnClickListener { finish() }
    }

    private fun setupViewPager() {
        binding.viewPagerContent.adapter = ItineraryPagerAdapter(this)

        TabLayoutMediator(binding.tabLayout, binding.viewPagerContent) { tab, position ->
            tab.text = when (position) {
                0 -> "文本输入"
                1 -> "导入文件"
                2 -> "历史行程"
                else -> ""
            }
        }.attach()
    }

    private fun observeState() {
        viewModel.uploadState.observe(this) { state ->
            when (state) {
                is UploadState.Loading -> {
                    // Show loading in fragments if needed
                }
                is UploadState.Success -> {
                    showSuccessAndFinish(state.result)
                }
                is UploadState.Error -> {
                    Snackbar.make(binding.root, "解析失败：${state.message}", Snackbar.LENGTH_LONG).show()
                    viewModel.resetState()
                }
                is UploadState.Idle -> {}
            }
        }
    }

    private fun showSuccessAndFinish(result: SyncResult) {
        Snackbar.make(
            binding.root,
            "行程已创建：${result.added}个任务",
            Snackbar.LENGTH_LONG
        ).setAction("确定") {
            finish()
        }.show()
        viewModel.resetState()
    }

    /**
     * Handle file selection from file picker
     */
    fun handleFileSelected(uri: Uri) {
        try {
            val contentResolver = contentResolver
            val inputStream = contentResolver.openInputStream(uri)

            if (inputStream == null) {
                Snackbar.make(binding.root, "无法读取文件", Snackbar.LENGTH_SHORT).show()
                return
            }

            val reader = BufferedReader(InputStreamReader(inputStream))
            val content = reader.readText()
            reader.close()

            // Detect if it's ICS format
            if (icsParser.isIcsFormat(content)) {
                // Parse ICS
                val items = icsParser.parse(content, selectedDate)
                if (items.isEmpty()) {
                    Snackbar.make(binding.root, "未能从文件中解析出日程", Snackbar.LENGTH_SHORT).show()
                } else {
                    // Show preview and confirm
                    showPreviewDialog(items) {
                        // User confirmed, import
                        val jsonContent = ScheduleItemJsonConverter.fromScheduleItems(items)
                        viewModel.setSelectedDate(selectedDate)
                        viewModel.uploadItinerary(jsonContent)
                    }
                }
            } else {
                Snackbar.make(binding.root, "不支持的文件格式，请选择ICS文件", Snackbar.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Snackbar.make(binding.root, "读取文件失败：${e.message}", Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * Show preview dialog before importing
     */
    private fun showPreviewDialog(items: List<ScheduleItem>, onConfirm: () -> Unit) {
        val dateFormatter = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")

        val itemStrings = items.map { item ->
            "${item.datetime.format(dateFormatter)} - ${item.activity}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this, R.style.PixelDialog)
            .setTitle("即将导入 ${items.size} 个日程")
            .setItems(itemStrings) { _, _ -> }
            .setPositiveButton("确认导入") { _, _ -> onConfirm() }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * Open file picker
     */
    fun openFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "text/calendar",
                "application/x-ics",
                "text/plain"
            ))
        }
        filePickerLauncher.launch(intent)
    }

    /**
     * Get current selected date
     */
    fun getSelectedDate(): LocalDate = selectedDate

    /**
     * Set selected date
     */
    fun setSelectedDate(date: LocalDate) {
        selectedDate = date
    }

    /**
     * Show date picker
     */
    fun showDatePicker(currentDate: LocalDate = selectedDate, onDateSelected: (LocalDate) -> Unit) {
        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("选择行程日期")
            .setSelection(
                if (currentDate == LocalDate.now()) {
                    MaterialDatePicker.todayInUtcMilliseconds()
                } else {
                    currentDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
            )
            .build()

        datePicker.addOnPositiveButtonClickListener { selection ->
            val date = Instant.ofEpochMilli(selection)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
            onDateSelected(date)
        }

        datePicker.show(supportFragmentManager, "DATE_PICKER")
    }

    /**
     * Trigger itinerary parsing
     */
    fun parseItinerary(text: String) {
        if (text.isBlank()) {
            Snackbar.make(binding.root, "请输入行程描述", Snackbar.LENGTH_SHORT).show()
            return
        }
        viewModel.setSelectedDate(selectedDate)
        viewModel.uploadItinerary(text)
    }

    /**
     * ViewPager Adapter
     */
    private inner class ItineraryPagerAdapter(activity: AppCompatActivity) :
        FragmentStateAdapter(activity) {

        override fun getItemCount(): Int = 3

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> TextInputFragment()
                1 -> FileImportFragment()
                2 -> HistoryFragment()
                else -> throw IllegalArgumentException("Invalid position: $position")
            }
        }
    }
}

/**
 * Text Input Fragment
 */
class TextInputFragment : Fragment(R.layout.fragment_itinerary_text_input) {

    private var selectedDate: LocalDate = LocalDate.now()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        updateDateDisplay(view, selectedDate)

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSelectDate)
            .setOnClickListener {
                activity.showDatePicker(selectedDate) { date ->
                    selectedDate = date
                    activity.setSelectedDate(date)
                    updateDateDisplay(view, date)
                }
            }

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnParse)
            .setOnClickListener {
                val text = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editItinerary)
                    .text?.toString() ?: ""
                activity.parseItinerary(text)
            }
    }

    private fun updateDateDisplay(view: View, date: LocalDate) {
        val textView = view.findViewById<TextView>(R.id.textSelectedDate)
        val dateFormatter = DateTimeFormatter.ofPattern("yyyy年 MM月 dd日")

        textView.text = if (date == LocalDate.now()) {
            "今天"
        } else {
            date.format(dateFormatter)
        }
    }
}

/**
 * File Import Fragment
 */
class FileImportFragment : Fragment(R.layout.fragment_itinerary_file_import) {

    private var selectedDate: LocalDate = LocalDate.now()
    private var parsedItems: List<ScheduleItem> = emptyList()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        updateDateDisplay(view, selectedDate)

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSelectDate)
            .setOnClickListener {
                activity.showDatePicker(selectedDate) { date ->
                    selectedDate = date
                    activity.setSelectedDate(date)
                    updateDateDisplay(view, date)
                }
            }

        view.findViewById<View>(R.id.cardFileImport).setOnClickListener {
            activity.openFilePicker()
        }

        view.findViewById<ImageButton>(R.id.btnClearFile).setOnClickListener {
            clearFileSelection(view)
        }

        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport)
            .setOnClickListener {
                if (parsedItems.isNotEmpty()) {
                    val jsonContent = ScheduleItemJsonConverter.fromScheduleItems(parsedItems)
                    activity.parseItinerary(jsonContent)
                }
            }
    }

    private fun updateDateDisplay(view: View, date: LocalDate) {
        val textView = view.findViewById<TextView>(R.id.textSelectedDate)
        textView.text = if (date == LocalDate.now()) {
            "今天"
        } else {
            date.format(DateTimeFormatter.ofPattern("yyyy年 MM月 dd日"))
        }
    }

    private fun clearFileSelection(view: View) {
        parsedItems = emptyList()
        view.findViewById<View>(R.id.cardFileImport).visibility = View.VISIBLE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.GONE
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport).isEnabled = false
    }

    private fun updateFileSelection(view: View, fileName: String, itemCount: Int) {
        view.findViewById<View>(R.id.cardFileImport).visibility = View.GONE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.textFileName).text = fileName
        view.findViewById<TextView>(R.id.textFileInfo).text = "找到 $itemCount 个日程"
        view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnImport).isEnabled = true
    }
}

/**
 * History Fragment
 */
class HistoryFragment : Fragment(R.layout.fragment_itinerary_history) {

    @Inject
    lateinit var eventEngine: EventEngine

    @Inject
    lateinit var itineraryDao: com.example.chat.infra.scheduler.ItineraryDao

    private lateinit var adapter: ItineraryHistoryAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val recyclerView = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)
        adapter = ItineraryHistoryAdapter(
            onViewClick = { itinerary -> showItineraryDetail(itinerary) },
            onDeleteClick = { itinerary -> confirmDelete(itinerary) }
        )
        recyclerView.adapter = adapter
        recyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())

        loadHistory()
    }

    private fun loadHistory() {
        lifecycleScope.launch {
            itineraryDao.getAllItineraries().collect { itineraries ->
                if (itineraries.isEmpty()) {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.VISIBLE
                    view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)?.visibility = View.GONE
                } else {
                    view?.findViewById<View>(R.id.layoutEmpty)?.visibility = View.GONE
                    view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerHistory)?.visibility = View.VISIBLE
                    adapter.submitList(itineraries)
                }
            }
        }
    }

    private fun showItineraryDetail(itinerary: com.example.chat.infra.scheduler.ItineraryEntity) {
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
        val dateFormatter = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")

        val itemStrings = items.map { item ->
            "${item.datetime.format(dateFormatter)} - ${item.activity}"
        }

        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("${itinerary.date} 行程")
            .setMessage("共 ${items.size} 项：\n\n${itemStrings.joinToString("\n")}")
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun confirmDelete(itinerary: com.example.chat.infra.scheduler.ItineraryEntity) {
        MaterialAlertDialogBuilder(requireContext(), R.style.PixelDialog)
            .setTitle("删除行程")
            .setMessage("确定要删除 ${itinerary.date} 的行程吗？")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    eventEngine.deleteItinerary(
                        LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
                    )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}

/**
 * Itinerary History Adapter
 */
class ItineraryHistoryAdapter(
    private val onViewClick: (com.example.chat.infra.scheduler.ItineraryEntity) -> Unit,
    private val onDeleteClick: (com.example.chat.infra.scheduler.ItineraryEntity) -> Unit
) : androidx.recyclerview.widget.ListAdapter<com.example.chat.infra.scheduler.ItineraryEntity,
    ItineraryHistoryAdapter.ViewHolder>(
    object : androidx.recyclerview.widget.DiffUtil.ItemCallback<com.example.chat.infra.scheduler.ItineraryEntity>() {
        override fun areItemsTheSame(
            oldItem: com.example.chat.infra.scheduler.ItineraryEntity,
            newItem: com.example.chat.infra.scheduler.ItineraryEntity
        ) = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: com.example.chat.infra.scheduler.ItineraryEntity,
            newItem: com.example.chat.infra.scheduler.ItineraryEntity
        ) = oldItem == newItem
    }
) {

    class ViewHolder(view: View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
        val textDate: TextView = view.findViewById(R.id.textDate)
        val textItemCount: TextView = view.findViewById(R.id.textItemCount)
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_itinerary_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val itinerary = getItem(position)
        val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)

        // Format date
        val date = try {
            LocalDate.parse(itinerary.date, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (e: Exception) {
            null
        }

        holder.textDate.text = if (date == LocalDate.now()) {
            "今天"
        } else if (date == LocalDate.now().plusDays(1)) {
            "明天"
        } else {
            date?.format(DateTimeFormatter.ofPattern("yyyy年 MM月 dd日")) ?: itinerary.date
        }

        holder.textItemCount.text = "${items.size}项"

        holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnView)
            .setOnClickListener { onViewClick(itinerary) }

        holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDelete)
            .setOnClickListener { onDeleteClick(itinerary) }
    }
}
