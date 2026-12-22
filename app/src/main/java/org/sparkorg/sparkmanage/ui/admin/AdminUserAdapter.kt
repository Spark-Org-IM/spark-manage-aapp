package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminUserApi
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding

/**
 * One row per site account, reusing the management list row layout.
 *
 * Title is the display name, the second line `@username`, and the meta line
 * shows the role plus the number of direct grants. Deleting is done on the
 * detail screen (same as the web panel), so the row's trash button is hidden.
 */
internal class AdminUserAdapter(
    private val onOpen: (AdminUserApi.UserSummary) -> Unit
) : RecyclerView.Adapter<AdminUserAdapter.Holder>() {

    private val users = ArrayList<AdminUserApi.UserSummary>()

    fun submit(newUsers: List<AdminUserApi.UserSummary>) {
        users.clear()
        users.addAll(newUsers)
        notifyDataSetChanged()
    }

    fun append(newUsers: List<AdminUserApi.UserSummary>) {
        if (newUsers.isEmpty()) return
        val start = users.size
        users.addAll(newUsers)
        notifyItemRangeInserted(start, newUsers.size)
    }

    fun hasItems(): Boolean = users.isNotEmpty()

    override fun getItemCount(): Int = users.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminEntryBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(users[position], onOpen)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(user: AdminUserApi.UserSummary, onOpen: (AdminUserApi.UserSummary) -> Unit) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = user.displayName
            binding.textAdminEntrySlug.text =
                context.getString(R.string.admin_user_handle, user.username)

            val role = when (user.role) {
                "admin" -> context.getString(R.string.admin_user_role_admin_short)
                "guest" -> context.getString(R.string.admin_user_role_guest_short)
                else -> context.getString(
                    R.string.admin_user_role_user_short,
                    countGranted(user.permissionStates)
                )
            }
            val parts = ArrayList<String>()
            parts.add(role)
            val presence = user.lastSeenAt?.take(16)
                ?: user.lastLoginAt?.take(16)
            if (!presence.isNullOrBlank()) parts.add(presence)
            if (user.groupNames.isNotEmpty()) {
                parts.add(user.groupNames.joinToString(", "))
            }
            binding.textAdminEntryMeta.text = parts.joinToString(" · ")

            binding.buttonAdminEntryDelete.visibility = View.GONE
            binding.root.setOnClickListener { onOpen(user) }
        }

        /** Permissions whose state allows (1) or needs review (2). */
        private fun countGranted(states: Map<String, Int>): Int =
            states.values.count { it == 1 || it == 2 }
    }
}
