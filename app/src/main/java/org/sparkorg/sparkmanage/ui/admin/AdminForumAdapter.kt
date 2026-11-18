package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.ForumDiscussion
import org.sparkorg.sparkmanage.data.ForumTime
import org.sparkorg.sparkmanage.databinding.ItemAdminForumDiscussionBinding

/**
 * One discussion row in the forum management list.
 *
 * The Manage button is hidden when the signed-in forum account has no
 * moderation flag on this discussion; the list then stays read-only.
 */
internal class AdminForumAdapter(
    private val onManage: (ForumDiscussion) -> Unit
) : RecyclerView.Adapter<AdminForumAdapter.Holder>() {

    private val items = ArrayList<ForumDiscussion>()

    fun submit(newItems: List<ForumDiscussion>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<ForumDiscussion>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminForumDiscussionBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            ),
            onManage
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        private val binding: ItemAdminForumDiscussionBinding,
        private val onManage: (ForumDiscussion) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumDiscussion) {
            val context = binding.root.context
            val author = item.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            binding.textAdminForumTitle.text = item.title
            binding.textAdminForumMeta.text = context.getString(
                R.string.forum_discussion_meta,
                author,
                ForumTime.format(item.lastPostedAt),
                context.getString(R.string.forum_replies, item.replyCount)
            )

            val badges = ArrayList<String>()
            if (item.isSticky) badges.add(context.getString(R.string.forum_sticky))
            if (item.isLocked) badges.add(context.getString(R.string.forum_locked))
            if (item.isHidden) badges.add(context.getString(R.string.admin_forum_hidden))
            binding.textAdminForumBadges.text = badges.joinToString(" · ")
            binding.textAdminForumBadges.visibility =
                if (badges.isEmpty()) View.GONE else View.VISIBLE

            val canManage = item.canSticky || item.canLock || item.canHide || item.canDelete
            binding.buttonAdminForumActions.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminForumActions.setOnClickListener { onManage(item) }
        }
    }
}
