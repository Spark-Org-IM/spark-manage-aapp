package org.sparkorg.sparkmanage.ui.status

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.KomariModels
import org.sparkorg.sparkmanage.data.KomariRepository
import org.sparkorg.sparkmanage.databinding.ItemNodeBinding

/**
 * Renders the Komari server node list.
 *
 * Each row shows the node name, its hardware summary, the OS string, the region
 * flag and an online indicator. Online state is derived per bind from the
 * node's heartbeat timestamp, so a row flips to "offline" without needing a
 * server round trip as long as the list is re-bound.
 *
 * @param pollIntervalMillis current status refresh interval, used to derive the
 *        offline threshold via [KomariRepository.onlineTimeoutMillis].
 * @param onItemClick called with the node UUID when a row is tapped.
 */
class NodeAdapter(
    private val pollIntervalMillis: Long,
    private val onItemClick: ((uuid: String) -> Unit)? = null
) : RecyclerView.Adapter<NodeAdapter.NodeViewHolder>() {

    private val nodes = ArrayList<KomariModels.NodeInfo>()

    /** Replaces the current node list. */
    fun submit(newNodes: List<KomariModels.NodeInfo>) {
        nodes.clear()
        nodes.addAll(newNodes)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NodeViewHolder {
        val binding = ItemNodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return NodeViewHolder(binding, pollIntervalMillis, onItemClick)
    }

    override fun onBindViewHolder(holder: NodeViewHolder, position: Int) {
        holder.bind(nodes[position])
    }

    override fun getItemCount(): Int = nodes.size

    /** Single node row. */
    class NodeViewHolder(
        private val binding: ItemNodeBinding,
        private val pollIntervalMillis: Long,
        private val onItemClick: ((uuid: String) -> Unit)?
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(node: KomariModels.NodeInfo) {
            val context = binding.root.context
            binding.textNodeName.text = node.name
            binding.textNodeSpecs.text = context.getString(
                R.string.status_node_specs,
                node.arch,
                node.cpuCores
            )
            binding.textNodeOs.text = node.os.ifBlank { node.cpuName }
            binding.textNodeRegion.text = node.region

            val online = node.isOnline(
                System.currentTimeMillis(),
                KomariRepository.onlineTimeoutMillis(pollIntervalMillis)
            )
            binding.textNodeStatus.setText(
                if (online) R.string.status_node_online else R.string.status_node_offline
            )
            binding.textNodeStatus.setTextColor(
                if (online) ONLINE_COLOR else OFFLINE_COLOR
            )
            // The dot uses the same alpha trick as the text color so the row
            // does not need two separate drawables for the two states.
            binding.dotNodeOnline.alpha = 1f
            binding.dotNodeOnline.setBackgroundResource(R.drawable.shape_status_dot)
            binding.dotNodeOnline.background?.setTint(if (online) ONLINE_COLOR else OFFLINE_COLOR)

            binding.root.setOnClickListener {
                if (node.uuid.isBlank()) {
                    // Without a UUID the detail screen has nothing to fetch.
                    AppLog.w(TAG, "Node ${node.name} has no uuid; ignoring tap")
                    return@setOnClickListener
                }
                onItemClick?.invoke(node.uuid)
            }
        }

        private companion object {
            const val TAG = "NodeAdapter"
            val ONLINE_COLOR = 0xFF43A047.toInt()
            val OFFLINE_COLOR = 0xFF9E9E9E.toInt()
        }
    }
}