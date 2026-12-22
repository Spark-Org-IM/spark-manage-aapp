package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.ForumPost
import org.sparkorg.sparkmanage.data.ForumTime
import org.sparkorg.sparkmanage.data.forumPlainText
import org.sparkorg.sparkmanage.databinding.ItemAdminForumPostBinding

/** One post in the discussion context, with hide/delete when permitted. */
internal class AdminForumPostAdapter(
    private val onManage: (ForumPost) -> Unit
) : RecyclerView.Adapter<AdminForumPostAdapter.Holder>() {

    private val items = ArrayList<ForumPost>()

    fun submit(newItems: List<ForumPost>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminForumPostBinding.inflate(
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
        private val binding: ItemAdminForumPostBinding,
        private val onManage: (ForumPost) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumPost) {
            val context = binding.root.context
            val author = item.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            val meta = ArrayList<String>()
            meta.add(author)
            if (item.number > 0) meta.add(context.getString(R.string.forum_post_floor, item.number))
            meta.add(ForumTime.format(item.createdAt))
            if (item.isHidden) meta.add(context.getString(R.string.admin_forum_hidden))
            binding.textAdminPostMeta.text = meta.filter { it.isNotBlank() }
                .joinToString(" · ")

            binding.textAdminPostBody.text = if (!item.isComment) {
                item.eventTitle ?: context.getString(R.string.forum_event_unknown)
            } else {
                forumPlainText(item.contentHtml).ifBlank {
                    context.getString(R.string.forum_content_empty)
                }
            }

            val canManage = item.canHide || item.canDelete
            binding.buttonAdminPostActions.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminPostActions.setOnClickListener { onManage(item) }
        }
    }
}
