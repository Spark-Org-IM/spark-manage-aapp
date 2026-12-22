package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.NoticeAdminApi
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding

/**
 * One notice row: title, level/target and status/time. Tapping opens the
 * editor, the trash button asks for confirmation.
 */
internal class AdminNoticeAdapter(
    private val onEdit: (NoticeAdminApi.Notice) -> Unit,
    private val onDelete: (NoticeAdminApi.Notice) -> Unit
) : RecyclerView.Adapter<AdminNoticeAdapter.Holder>() {

    private val items = ArrayList<NoticeAdminApi.Notice>()
    private var canManage = false

    fun submit(newItems: List<NoticeAdminApi.Notice>, manage: Boolean = canManage) {
        items.clear()
        items.addAll(newItems)
        canManage = manage
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminEntryBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], canManage, onEdit, onDelete)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            notice: NoticeAdminApi.Notice,
            canManage: Boolean,
            onEdit: (NoticeAdminApi.Notice) -> Unit,
            onDelete: (NoticeAdminApi.Notice) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = notice.title.ifBlank {
                context.getString(R.string.admin_notice_untitled)
            }

            val target = when {
                notice.targetUsers.size > 1 ->
                    context.getString(
                        R.string.admin_notice_target_users,
                        notice.targetUsers.joinToString(", ")
                    )
                notice.targetUsername.isNotBlank() ->
                    context.getString(
                        R.string.admin_notice_target_user,
                        notice.targetUsername
                    )
                else -> context.getString(R.string.admin_notice_target_all_short)
            }
            binding.textAdminEntrySlug.text = context.getString(
                R.string.admin_notice_row_meta,
                levelLabel(notice.level),
                target
            )

            val status = context.getString(
                if (notice.enabled) R.string.admin_status_active
                else R.string.admin_status_inactive
            )
            binding.textAdminEntryMeta.text = listOf(status, notice.createdAt)
                .filter { it.isNotBlank() }
                .joinToString(" · ")

            if (canManage) {
                binding.root.setOnClickListener { onEdit(notice) }
            } else {
                binding.root.setOnClickListener(null)
                binding.root.isClickable = false
            }
            binding.buttonAdminEntryDelete.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminEntryDelete.setOnClickListener { onDelete(notice) }
        }

        private fun levelLabel(level: String): String {
            val context = binding.root.context
            return context.getString(
                when (level) {
                    "success" -> R.string.admin_notice_level_success
                    "warn" -> R.string.admin_notice_level_warn
                    "danger" -> R.string.admin_notice_level_danger
                    else -> R.string.admin_notice_level_info
                }
            )
        }
    }
}
