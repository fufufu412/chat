package com.example.chat.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemKnowledgeGraphRelationBinding
import com.example.chat.infra.storage.KnowledgeEntity
import com.example.chat.infra.storage.KnowledgeEntityDao
import com.example.chat.infra.storage.KnowledgeRelation
import com.example.chat.infra.storage.KnowledgeRelationDao
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class RelationListFragment : Fragment() {

    @Inject
    lateinit var relationDao: KnowledgeRelationDao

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
        loadRelations()
    }

    private fun loadRelations() {
        CoroutineScope(Dispatchers.Main).launch {
            val relations = withContext(Dispatchers.IO) {
                if (sessionId == "default") {
                    relationDao.getAllRelations()
                } else {
                    relationDao.getRelationsBySessionOnce(sessionId)
                }
            }

            val entityMap = withContext(Dispatchers.IO) {
                val entities = if (sessionId == "default") {
                    entityDao.getAllEntities()
                } else {
                    entityDao.getEntitiesBySessionOnce(sessionId)
                }
                entities.associateBy { it.id }
            }

            recyclerView.adapter = RelationAdapter(relations, entityMap)
        }
    }

    class RelationAdapter(
        private val relations: List<KnowledgeRelation>,
        private val entityMap: Map<String, KnowledgeEntity>
    ) : RecyclerView.Adapter<RelationAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemKnowledgeGraphRelationBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemKnowledgeGraphRelationBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val relation = relations[position]
            val sourceEntity = entityMap[relation.sourceEntityId]
            val targetEntity = entityMap[relation.targetEntityId]

            holder.binding.textSourceEntity.text = sourceEntity?.name ?: "未知"
            holder.binding.textTargetEntity.text = targetEntity?.name ?: "未知"
            holder.binding.textRelationType.text = relation.relationType.name.lowercase()
            holder.binding.textConfidence.text = String.format("%.2f", relation.confidence)
        }

        override fun getItemCount(): Int = relations.size
    }

    companion object {
        fun newInstance(sessionId: String) = RelationListFragment().apply {
            arguments = Bundle().apply { putString("sessionId", sessionId) }
        }
    }
}
