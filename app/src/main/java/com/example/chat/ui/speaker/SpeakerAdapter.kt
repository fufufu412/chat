package com.example.chat.ui.speaker

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.speaker.SpeakerProfile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 已注册说话人列表适配器
 */
class SpeakerAdapter(
    private val onDeleteClick: (SpeakerProfile) -> Unit
) : RecyclerView.Adapter<SpeakerAdapter.ViewHolder>() {

    private val speakers = mutableListOf<SpeakerProfile>()
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    fun setData(list: List<SpeakerProfile>) {
        speakers.clear()
        speakers.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_speaker, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val speaker = speakers[position]
        holder.bind(speaker)
    }

    override fun getItemCount(): Int = speakers.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textName: TextView = itemView.findViewById(R.id.textSpeakerName)
        private val textTime: TextView = itemView.findViewById(R.id.textSpeakerTime)
        private val btnDelete: ImageButton = itemView.findViewById(R.id.btnDelete)

        fun bind(speaker: SpeakerProfile) {
            textName.text = speaker.name
            textTime.text = dateFormat.format(Date(speaker.registeredAt))

            btnDelete.setOnClickListener {
                onDeleteClick(speaker)
            }
        }
    }
}
