package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.GroupApi
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding

/**
 * One row per user group, reusing the management list row layout.
 *
 * Title is the display label, the second line the technical name, and the meta
 * line summarises member and permission counts. Tapping edits; the trash
 * button deletes after confirmation.
 */
internal class AdminGroupAdapter(
    private val onEdit: (GroupApi.Group) -> Unit,
    private val onDelete: (GroupApi.Group) -> Unit
) : RecyclerView.Adapter<AdminGroupAdapter.Holder>() {

    private val groups = ArrayList<GroupApi.Group>()
    private var canManage = false

    fun submit(newGroups: List<GroupApi.Group>, manage: Boolean = canManage) {
        groups.clear()
        groups.addAll(newGroups)
        canManage = manage
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = groups.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemAdminEntryBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        ))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(groups[position], canManage, onEdit, onDelete)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            group: GroupApi.Group,
            canManage: Boolean,
            onEdit: (GroupApi.Group) -> Unit,
            onDelete: (GroupApi.Group) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = group.displayName
            binding.textAdminEntrySlug.text = group.name

            val members = context.getString(
                R.string.admin_groups_member_count, group.memberCount
            )
            val permissions = if (group.permissions.isEmpty()) {
                context.getString(R.string.admin_groups_none)
            } else {
                context.getString(
                    R.string.admin_groups_permission_count, group.permissions.size
                )
            }
            binding.textAdminEntryMeta.text = "$members · $permissions"

            if (canManage) {
                binding.root.setOnClickListener { onEdit(group) }
                binding.buttonAdminEntryDelete.visibility = View.VISIBLE
                binding.buttonAdminEntryDelete.setOnClickListener { onDelete(group) }
            } else {
                binding.root.setOnClickListener(null)
                binding.root.isClickable = false
                binding.buttonAdminEntryDelete.visibility = View.GONE
            }
        }
    }
}
