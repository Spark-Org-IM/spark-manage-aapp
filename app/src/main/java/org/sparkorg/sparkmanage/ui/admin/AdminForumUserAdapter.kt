package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.ForumUser
import org.sparkorg.sparkmanage.data.ImageLoader
import org.sparkorg.sparkmanage.databinding.ItemAdminForumUserBinding

/** One forum user; the Manage button opens only the permitted actions. */
internal class AdminForumUserAdapter(
    private val onManage: (ForumUser) -> Unit
) : RecyclerView.Adapter<AdminForumUserAdapter.Holder>() {

    private val items = ArrayList<ForumUser>()

    fun submit(newItems: List<ForumUser>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<ForumUser>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminForumUserBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            ),
            onManage
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    class Holder(
        private val binding: ItemAdminForumUserBinding,
        private val onManage: (ForumUser) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumUser) {
            val context = binding.root.context
            binding.textAdminUserName.text = item.label
            val status = if (item.suspended) {
                context.getString(R.string.admin_forum_users_suspended)
            } else {
                context.getString(R.string.admin_forum_users_active)
            }
            binding.textAdminUserMeta.text = listOf("@${item.username}", status)
                .filter { it.isNotBlank() }
                .joinToString(" · ")

            val groups = item.groups.map { it.name }.filter { it.isNotBlank() }
            binding.textAdminUserGroups.text = if (groups.isEmpty()) {
                context.getString(R.string.admin_forum_users_no_groups)
            } else {
                groups.joinToString(" · ")
            }

            if (item.avatarUrl.isNullOrBlank()) {
                ImageLoader.cancel(binding.imageAdminUserAvatar)
                binding.imageAdminUserAvatar.setImageResource(R.drawable.ic_account)
            } else {
                ImageLoader.load(binding.imageAdminUserAvatar, item.avatarUrl)
            }

            val canManage = item.canSuspend || item.canEdit ||
                item.canEditGroups || item.canDelete
            binding.buttonAdminUserActions.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminUserActions.setOnClickListener { onManage(item) }
        }
    }
}
