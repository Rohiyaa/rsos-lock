package com.rsos.lock.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.rsos.lock.R
import com.rsos.lock.data.FaceUserSummary
import com.rsos.lock.databinding.ItemFaceUserBinding

class FaceUserAdapter(
    private val onEditName: (FaceUserSummary) -> Unit,
    private val onReenroll: (FaceUserSummary) -> Unit,
    private val onDelete: (FaceUserSummary) -> Unit
) : RecyclerView.Adapter<FaceUserAdapter.FaceUserViewHolder>() {

    private val items = mutableListOf<FaceUserSummary>()

    fun submitList(newItems: List<FaceUserSummary>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    inner class FaceUserViewHolder(val binding: ItemFaceUserBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FaceUserViewHolder {
        val binding = ItemFaceUserBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return FaceUserViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FaceUserViewHolder, position: Int) {
        val summary = items[position]
        val context = holder.binding.root.context
        val sampleLabel = if (summary.sampleCount == 1) "1 face sample" else "${summary.sampleCount} face samples"
        val isEnrolled = summary.user.isActive && summary.sampleCount > 0

        with(holder.binding) {
            tvFaceUserName.text = summary.user.name
            tvFaceUserMeta.text = if (isEnrolled) {
                "$sampleLabel • Enrolled"
            } else {
                "$sampleLabel • Incomplete"
            }
            tvFaceUserStatus.text = if (isEnrolled) "Active" else "Paused"
            tvFaceUserStatus.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (isEnrolled) R.color.green_active else R.color.amber_warning
                )
            )

            btnEditFaceUser.setOnClickListener { onEditName(summary) }
            btnReenrollFaceUser.setOnClickListener { onReenroll(summary) }
            btnDeleteFaceUser.setOnClickListener { onDelete(summary) }
        }
    }

    override fun getItemCount(): Int = items.size
}
