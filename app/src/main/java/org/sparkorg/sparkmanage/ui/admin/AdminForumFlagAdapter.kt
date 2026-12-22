package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.ForumFlag
import org.sparkorg.sparkmanage.data.ForumTime
import org.sparkorg.sparkmanage.databinding.ItemAdminForumFlagBinding

/** One reported post; the Manage button opens the moderation actions. */
internal class AdminForumFlagAdapter(
    private val onManage: (ForumFlag) -> Unit
) : RecyclerView.Adapter<AdminForumFlagAdapter.Holder>() {

    private val items = ArrayList<ForumFlag>()

    fun submit(newItems: List<ForumFlag>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<ForumFlag>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminForumFlagBinding.inflate(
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
        private val binding: ItemAdminForumFlagBinding,
        private val onManage: (ForumFlag) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumFlag) {
            val context = binding.root.context
            binding.textAdminFlagReason.text = context.getString(
                when (item.reason) {
                    "spam" -> R.string.admin_forum_flag_reason_spam
                    "inappropriate" -> R.string.admin_forum_flag_reason_inappropriate
                    "off_topic" -> R.string.admin_forum_flag_reason_off_topic
                    "other" -> R.string.admin_forum_flag_reason_other
                    else -> R.string.admin_forum_flag_reason_unknown
                }
            )
            val author = item.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            binding.textAdminFlagMeta.text = listOf(
                author,
                item.discussionTitle,
                ForumTime.format(item.createdAt)
            ).filter { it.isNotBlank() }.joinToString(" · ")

            val badges = ArrayList<String>()
            if (item.isPrivateDiscussion) {
                badges.add(context.getString(R.string.forum_private_discussion))
            }
            if (!item.reasonDetail.isNullOrBlank()) badges.add(item.reasonDetail.orEmpty())
            binding.textAdminFlagBadges.text = badges.joinToString(" · ")
            binding.textAdminFlagBadges.visibility =
                if (badges.isEmpty()) View.GONE else View.VISIBLE

            binding.textAdminFlagExcerpt.text = item.postExcerpt.ifBlank {
                context.getString(R.string.forum_content_empty)
            }
            binding.buttonAdminFlagActions.setOnClickListener { onManage(item) }
        }
    }
}
