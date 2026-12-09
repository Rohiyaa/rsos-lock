package com.rsos.lock

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.rsos.lock.databinding.ItemLauncherBinding

class LauncherAdapter(
    private val launchers: List<LauncherAppInfo>,
    private val selectedPackageName: String?,
    private val onItemClick: (LauncherAppInfo) -> Unit
) : RecyclerView.Adapter<LauncherAdapter.LauncherViewHolder>() {

    inner class LauncherViewHolder(val binding: ItemLauncherBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LauncherViewHolder {
        val binding = ItemLauncherBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return LauncherViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LauncherViewHolder, position: Int) {
        val item = launchers[position]
        with(holder.binding) {
            tvAppName.text = item.label
            tvPackageName.text = item.packageName
            if (item.icon != null) {
                imgAppIcon.setImageDrawable(item.icon)
            } else {
                imgAppIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            }

            tvSelectedBadge.visibility =
                if (item.packageName == selectedPackageName) View.VISIBLE else View.GONE

            root.setOnClickListener {
                onItemClick(item)
            }
        }
    }

    override fun getItemCount(): Int = launchers.size
}
