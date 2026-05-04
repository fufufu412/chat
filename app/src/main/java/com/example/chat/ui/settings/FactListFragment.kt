package com.example.chat.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemKnowledgeGraphFactBinding
import com.example.chat.infra.storage.KnowledgeFact
import com.example.chat.infra.storage.KnowledgeFactDao
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class FactListFragment : Fragment() {

    @Inject
    lateinit var factDao: KnowledgeFactDao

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
        loadFacts()
    }

    private fun loadFacts() {
        CoroutineScope(Dispatchers.Main).launch {
            val facts = withContext(Dispatchers.IO) {
                if (sessionId == "default") {
                    factDao.getAllFacts()
                } else {
                    factDao.getFactsBySessionOnce(sessionId)
                }
            }
            recyclerView.adapter = FactAdapter(facts)
        }
    }

    class FactAdapter(private val facts: List<KnowledgeFact>) :
        RecyclerView.Adapter<FactAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemKnowledgeGraphFactBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemKnowledgeGraphFactBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val fact = facts[position]
            holder.binding.textFactContent.text = fact.content
            holder.binding.textFactCategory.text = fact.category.name
            holder.binding.textFactVerified.text = if (fact.verified) "已验证" else "未验证"
        }

        override fun getItemCount(): Int = facts.size
    }

    companion object {
        fun newInstance(sessionId: String) = FactListFragment().apply {
            arguments = Bundle().apply { putString("sessionId", sessionId) }
        }
    }
}
