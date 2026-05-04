package com.example.chat.ui.settings

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemProviderCardBinding
import com.example.chat.infra.llm.ProviderInfo

class ProviderAdapter(
    private val providers: List<ProviderInfo>,
    private val onProviderClick: (ProviderInfo) -> Unit
) : RecyclerView.Adapter<ProviderAdapter.ProviderViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProviderViewHolder {
        val binding = ItemProviderCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ProviderViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ProviderViewHolder, position: Int) {
        holder.bind(providers[position])
    }

    override fun getItemCount(): Int = providers.size

    inner class ProviderViewHolder(
        private val binding: ItemProviderCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(provider: ProviderInfo) {
            binding.textProviderName.text = provider.name
            binding.textProviderModels.text = provider.models
            binding.root.setOnClickListener {
                onProviderClick(provider)
            }
        }
    }
}
