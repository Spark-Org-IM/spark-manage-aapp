package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminInboxStore
import org.sparkorg.sparkmanage.databinding.ItemAdminInboxBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One local inbox row; tapping routes by [AdminInboxStore.Item.target]. */
internal class AdminInboxAdapter(
    private val onClick: (AdminInboxStore.Item) -> Unit
) : RecyclerView.Adapter<AdminInboxAdapter.Holder>() {

    private val items = ArrayList<AdminInboxStore.Item>()

    fun submit(newItems: List<AdminInboxStore.Item>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminInboxBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            ),
            onClick
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    class Holder(
        private val binding: ItemAdminInboxBinding,
        private val onClick: (AdminInboxStore.Item) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AdminInboxStore.Item) {
            val context = binding.root.context
            binding.viewAdminInboxUnread.visibility =
                if (item.read) View.INVISIBLE else View.VISIBLE
            binding.textAdminInboxTitle.text = item.title.ifBlank {
                context.getString(R.string.admin_inbox_untitled)
            }
            binding.textAdminInboxMeta.text = listOf(
                eventLabel(item.event),
                formatTime(item.receivedAt)
            ).filter { it.isNotBlank() }.joinToString(" · ")
            binding.textAdminInboxBody.text = item.body
            binding.textAdminInboxBody.visibility =
                if (item.body.isBlank()) View.GONE else View.VISIBLE
            binding.root.setOnClickListener { onClick(item) }
        }

        private fun eventLabel(event: String): String {
            val context = binding.root.context
            return context.getString(
                when (event) {
                    "forum.flag" -> R.string.admin_inbox_event_flag
                    "forum.approval" -> R.string.admin_inbox_event_approval
                    "notice.publish" -> R.string.admin_inbox_event_notice
                    "push.test" -> R.string.admin_inbox_event_test
                    else -> R.string.admin_inbox_event_other
                }
            )
        }

        private fun formatTime(timestamp: Long): String {
            if (timestamp <= 0L) return ""
            return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(timestamp))
        }
    }
}
