package com.example.chat.ui.settings.device

import android.content.pm.PackageInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.cli.security.UITreeSecurityFilter

class BlacklistAppAdapter(
    private val allApps: List<PackageInfo>,
    private val blacklistedPackages: MutableSet<String>,
    private val onBlacklistChanged: (packageName: String, isBlocked: Boolean) -> Unit
) : RecyclerView.Adapter<BlacklistAppAdapter.ViewHolder>() {

    private var filteredApps: List<PackageInfo> = allApps

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageAppIcon: ImageView = itemView.findViewById(R.id.imageAppIcon)
        val textAppName: TextView = itemView.findViewById(R.id.textAppName)
        val textPackageName: TextView = itemView.findViewById(R.id.textPackageName)
        val textBuiltInTag: TextView = itemView.findViewById(R.id.textBuiltInTag)
        val switchBlacklist: SwitchCompat = itemView.findViewById(R.id.switchBlacklist)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_blacklist_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val packageInfo = filteredApps[position]
        val context = holder.itemView.context
        val packageName = packageInfo.packageName

        val isBuiltIn = UITreeSecurityFilter.isBuiltInSensitiveApp(packageName)

        try {
            val appInfo = packageInfo.applicationInfo
            if (appInfo != null) {
                holder.imageAppIcon.setImageDrawable(appInfo.loadIcon(context.packageManager))
                holder.textAppName.text = appInfo.loadLabel(context.packageManager).toString()
            } else {
                holder.imageAppIcon.setImageResource(R.drawable.ic_launcher_foreground)
                holder.textAppName.text = packageName
            }
        } catch (e: Exception) {
            holder.imageAppIcon.setImageResource(R.drawable.ic_launcher_foreground)
            holder.textAppName.text = packageName
        }

        holder.textPackageName.text = packageName

        if (isBuiltIn) {
            holder.textBuiltInTag.visibility = View.VISIBLE
            holder.switchBlacklist.setOnCheckedChangeListener(null)
            holder.switchBlacklist.isChecked = true
            holder.switchBlacklist.isEnabled = false
            holder.switchBlacklist.alpha = 0.5f
        } else {
            holder.textBuiltInTag.visibility = View.GONE
            holder.switchBlacklist.isEnabled = true
            holder.switchBlacklist.alpha = 1.0f
            holder.switchBlacklist.setOnCheckedChangeListener(null)
            holder.switchBlacklist.isChecked = packageName in blacklistedPackages
            holder.switchBlacklist.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    blacklistedPackages.add(packageName)
                } else {
                    blacklistedPackages.remove(packageName)
                }
                onBlacklistChanged(packageName, isChecked)
            }
        }

        holder.itemView.setOnClickListener {
            if (!isBuiltIn) {
                holder.switchBlacklist.toggle()
            }
        }
    }

    override fun getItemCount(): Int = filteredApps.size

    fun filterByQuery(query: String, context: android.content.Context) {
        val lowerQuery = query.lowercase().trim()
        filteredApps = if (lowerQuery.isEmpty()) {
            allApps
        } else {
            allApps.filter { pkg ->
                val appName = try {
                    pkg.applicationInfo?.loadLabel(context.packageManager)?.toString()?.lowercase() ?: ""
                } catch (e: Exception) {
                    ""
                }
                pkg.packageName.lowercase().contains(lowerQuery) || appName.contains(lowerQuery)
            }
        }
        notifyDataSetChanged()
    }

    fun getBlockedCount(): Int {
        val builtInCount = allApps.count { UITreeSecurityFilter.isBuiltInSensitiveApp(it.packageName) }
        return builtInCount + blacklistedPackages.size
    }

    fun getBuiltInCount(): Int {
        return allApps.count { UITreeSecurityFilter.isBuiltInSensitiveApp(it.packageName) }
    }
}
