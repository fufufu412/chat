package com.example.chat.ui.itinerary.fragment

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.example.chat.R
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.ui.itinerary.ItineraryActivity
import com.google.android.material.button.MaterialButton

/**
 * File Import Fragment
 */
class FileImportFragment : Fragment(R.layout.fragment_itinerary_file_import) {

    private var selectedFileName: String = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        view.findViewById<View>(R.id.cardFileImport).setOnClickListener {
            activity.openFilePicker()
        }

        view.findViewById<android.widget.ImageButton>(R.id.btnClearFile).setOnClickListener {
            clearFileSelection(view)
        }

        view.findViewById<MaterialButton>(R.id.btnImport)
            .setOnClickListener {
                val items = activity.pendingParsedItems
                if (items.isNotEmpty()) {
                    val jsonContent = ScheduleItemJsonConverter.fromScheduleItems(items)
                    activity.parseItinerary(jsonContent)
                }
            }
    }

    private fun clearFileSelection(view: View) {
        activity?.let { act ->
            (act as ItineraryActivity).clearPendingParsedItems()
        }
        view.findViewById<View>(R.id.cardFileImport).visibility = View.VISIBLE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.GONE
        view.findViewById<MaterialButton>(R.id.btnImport).isEnabled = false
    }

    fun updateFileSelection(view: View, fileName: String, itemCount: Int) {
        selectedFileName = fileName
        view.findViewById<View>(R.id.cardFileImport).visibility = View.GONE
        view.findViewById<View>(R.id.cardSelectedFile).visibility = View.VISIBLE
        view.findViewById<TextView>(R.id.textFileName).text = fileName
        view.findViewById<TextView>(R.id.textFileInfo).text = "找到 $itemCount 个日程"
        view.findViewById<MaterialButton>(R.id.btnImport).isEnabled = true
    }
}