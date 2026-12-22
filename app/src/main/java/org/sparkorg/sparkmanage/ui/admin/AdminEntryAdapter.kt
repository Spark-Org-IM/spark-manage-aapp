package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminSummary
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminGroupHeaderBinding

/**
 * One row in the management list.
 *
 * News is shown in three sections (pinned / enabled / disabled); other content
 * kinds are a flat list of [Entry] rows.
 */
internal sealed class AdminListRow {
    /** A section title, for example "Pinned (2)". */
    data class Header(val title: String) : AdminListRow()

    /** One editable entry. */
    data class Entry(val item: AdminSummary) : AdminListRow()
}

/**
 * Renders one management list.
 *
 * Each entry shows the entry's current-language title, its slug and its
 * priority (plus active state for news). Tapping the row edits it; the trash
 * button asks the activity for confirmation before deleting.
 */
internal class AdminEntryAdapter(
    private val onEdit: (AdminSummary) -> Unit,
    private val onDelete: (AdminSummary) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val rows = ArrayList<AdminListRow>()
    private var canUpdate = true
    private var canDelete = true

    fun setPermissions(update: Boolean, delete: Boolean) {
        canUpdate = update
        canDelete = delete
        notifyDataSetChanged()
    }

    fun submit(newRows: List<AdminListRow>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is AdminListRow.Header -> TYPE_HEADER
        is AdminListRow.Entry -> TYPE_ENTRY
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(
                ItemAdminGroupHeaderBinding.inflate(inflater, parent, false)
            )
        } else {
            EntryHolder(
                ItemAdminEntryBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is AdminListRow.Header -> (holder as HeaderHolder).bind(row.title)
            is AdminListRow.Entry ->
                (holder as EntryHolder).bind(row.item, canUpdate, canDelete, onEdit, onDelete)
        }
    }

    class HeaderHolder(
        private val binding: ItemAdminGroupHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(title: String) {
            binding.textAdminGroupHeader.text = title
        }
    }

    class EntryHolder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            item: AdminSummary,
            canUpdate: Boolean,
            canDelete: Boolean,
            onEdit: (AdminSummary) -> Unit,
            onDelete: (AdminSummary) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = item.title.ifBlank { item.slug }
            binding.textAdminEntrySlug.text = item.slug
            binding.textAdminEntryMeta.text = buildMeta(context, item)
            binding.textAdminEntrySlug.visibility =
                if (item.slug.isBlank()) View.GONE else View.VISIBLE
            if (canUpdate) {
                binding.root.setOnClickListener { onEdit(item) }
                binding.root.isClickable = true
            } else {
                binding.root.setOnClickListener(null)
                binding.root.isClickable = false
            }
            binding.buttonAdminEntryDelete.visibility =
                if (canDelete) View.VISIBLE else View.GONE
            binding.buttonAdminEntryDelete.setOnClickListener { onDelete(item) }
        }

        private fun buildMeta(
            context: android.content.Context,
            item: AdminSummary
        ): String {
            val active = item.active
                ?: return context.getString(R.string.admin_priority, item.priority)
            val status = context.getString(
                if (active) R.string.admin_status_active else R.string.admin_status_inactive
            )
            return context.getString(R.string.admin_meta_with_status, item.priority, status)
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ENTRY = 1
    }
}
