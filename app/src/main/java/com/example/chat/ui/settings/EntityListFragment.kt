package com.example.chat.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemKnowledgeGraphEntityBinding
import com.example.chat.infra.storage.KnowledgeEntity
import com.example.chat.infra.storage.KnowledgeEntityDao
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class EntityListFragment : Fragment() {

    @Inject
    lateinit var entityDao: KnowledgeEntityDao

    private var sessionId: String = ""
    private lateinit var recyclerView: RecyclerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sessionId = arguments?.getString("sessionId") ?: "default"
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        recyclerView = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            setPadding(0, 16, 0, 16)
            clipToPadding = false
            setBackgroundColor(android.graphics.Color.parseColor("#fdfdfd"))
        }
        return recyclerView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadEntities()
    }

    private fun loadEntities() {
        CoroutineScope(Dispatchers.Main).launch {
            val entities = withContext(Dispatchers.IO) {
                if (sessionId == "default") {
                    entityDao.getAllEntities()
                } else {
                    entityDao.getEntitiesBySessionOnce(sessionId)
                }
            }
            recyclerView.adapter = EntityAdapter(entities)
        }
    }

    class EntityAdapter(private val entities: List<KnowledgeEntity>) :
        RecyclerView.Adapter<EntityAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemKnowledgeGraphEntityBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemKnowledgeGraphEntityBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entity = entities[position]
            holder.binding.textEntityName.text = entity.name
            holder.binding.textEntityType.text = entity.type.name
            holder.binding.textEntitySummary.text = entity.summary
            holder.binding.textImportance.text = "重要性: ${String.format("%.1f", entity.importance)}"
            holder.binding.textMentionCount.text = "提及: ${entity.mentionCount}次"
        }

        override fun getItemCount(): Int = entities.size
    }

    companion object {
        fun newInstance(sessionId: String) = EntityListFragment().apply {
            arguments = Bundle().apply { putString("sessionId", sessionId) }
        }
    }
}
