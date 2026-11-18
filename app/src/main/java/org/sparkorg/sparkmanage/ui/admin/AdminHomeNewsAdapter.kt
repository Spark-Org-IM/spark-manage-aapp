package org.sparkorg.sparkmanage.ui.admin

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.data.NewsRepository
import org.sparkorg.sparkmanage.databinding.ItemAdminHomeNewsBinding

/**
 * Ordered list of home-page picks.
 *
 * The adapter is intentionally dumb: it renders the server order and reports
 * intent. [AdminHomeNewsActivity] submits the complete order to the API after
 * a move, so the server stays the single source of truth.
 */
internal class AdminHomeNewsAdapter(
    private val onMoveUp: (slug: String) -> Unit,
    private val onMoveDown: (slug: String) -> Unit,
    private val onRemove: (slug: String) -> Unit
) : RecyclerView.Adapter<AdminHomeNewsAdapter.ViewHolder>() {

    private val items = ArrayList<NewsRepository.HomeNewsItem>()

    fun submit(newItems: List<NewsRepository.HomeNewsItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            ItemAdminHomeNewsBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(
            item = items[position],
            position = position,
            canMoveUp = position > 0,
            canMoveDown = position < items.size - 1
        )
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(
        private val binding: ItemAdminHomeNewsBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            item: NewsRepository.HomeNewsItem,
            position: Int,
            canMoveUp: Boolean,
            canMoveDown: Boolean
        ) {
            binding.textAdminHomeNewsOrder.text = (position + 1).toString()
            binding.textAdminHomeNewsEntryTitle.text =
                item.title.ifBlank { item.slug }

            binding.buttonAdminHomeNewsUp.isEnabled = canMoveUp
            binding.buttonAdminHomeNewsUp.alpha = if (canMoveUp) 1f else 0.3f
            binding.buttonAdminHomeNewsUp.setOnClickListener {
                onMoveUp(item.slug)
            }

            binding.buttonAdminHomeNewsDown.isEnabled = canMoveDown
            binding.buttonAdminHomeNewsDown.alpha = if (canMoveDown) 1f else 0.3f
            binding.buttonAdminHomeNewsDown.setOnClickListener {
                onMoveDown(item.slug)
            }

            binding.buttonAdminHomeNewsRemove.setOnClickListener {
                onRemove(item.slug)
            }
        }
    }
}
