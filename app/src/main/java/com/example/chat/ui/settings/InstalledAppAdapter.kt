package com.example.chat.ui.settings

import android.content.pm.PackageInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R

class InstalledAppAdapter(
    private val apps: List<PackageInfo>,
    private val onAppClick: (PackageInfo) -> Unit = {}
) : RecyclerView.Adapter<InstalledAppAdapter.AppViewHolder>() {

    class AppViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageAppIcon: ImageView = itemView.findViewById(R.id.imageAppIcon)
        val textAppName: TextView = itemView.findViewById(R.id.textAppName)
        val textPackageName: TextView = itemView.findViewById(R.id.textPackageName)
        val textVersion: TextView = itemView.findViewById(R.id.textVersion)
        val textSystemApp: TextView = itemView.findViewById(R.id.textSystemApp)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_installed_app, parent, false)
        return AppViewHolder(view)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val packageInfo = apps[position]
        val context = holder.itemView.context

        try {
            val appInfo = packageInfo.applicationInfo
            if (appInfo != null) {
                holder.imageAppIcon.setImageDrawable(appInfo.loadIcon(context.packageManager))
                holder.textAppName.text = appInfo.loadLabel(context.packageManager).toString()
            } else {
                holder.imageAppIcon.setImageResource(R.drawable.ic_launcher_foreground)
                holder.textAppName.text = packageInfo.packageName
            }
        } catch (e: Exception) {
            holder.imageAppIcon.setImageResource(R.drawable.ic_launcher_foreground)
            holder.textAppName.text = packageInfo.packageName
        }

        holder.textPackageName.text = packageInfo.packageName
        holder.textVersion.text = "v${packageInfo.versionName ?: "?"}"

        val isSystemApp = try {
            val appInfo = packageInfo.applicationInfo
            appInfo != null && (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        } catch (e: Exception) {
            false
        }

        holder.textSystemApp.visibility = if (isSystemApp) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener {
            onAppClick(packageInfo)
        }
    }

    override fun getItemCount(): Int = apps.size
}
