package com.example.radioapplication.Adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.radioapplication.databinding.ItemRecordingBinding
import java.io.File

class RecordingsAdapter(
    private val items: List<File>,
    private val onClick: (File) -> Unit
) : RecyclerView.Adapter<RecordingsAdapter.VH>() {

     class VH(val v: ItemRecordingBinding) : RecyclerView.ViewHolder(v.root) {
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemRecordingBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val f = items[position]
        holder.v.tvName.text = f.name
        holder.v.tvSub.text = "Tap to play"
        holder.itemView.setOnClickListener { onClick(f) }
    }

    override fun getItemCount() = items.size
}
