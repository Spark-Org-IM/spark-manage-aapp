package org.sparkorg.sparkmanage.ui.status

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.KomariRepository
import org.sparkorg.sparkmanage.data.SettingsRepository
import org.sparkorg.sparkmanage.databinding.FragmentStatusBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Status screen. Lists every node reported by the Komari monitoring service and
 * keeps the list fresh with a repeating poll.
 *
 * The refresh cadence is user-selectable (15 / 30 / 60 seconds, see
 * [SettingsRepository]); hitting the network less often mainly protects the
 * battery, since the endpoint itself is cheap.
 *
 * On a warm cache the list is rendered immediately and the poll happens
 * silently behind it, mirroring the news list pattern in the consumer app.
 */
class StatusFragment : Fragment() {

    private var _binding: FragmentStatusBinding? = null
    private val binding get() = _binding!!

    /**
     * Worker thread for the node poll.
     *
     * Created per view lifetime and shut down in [onDestroyView]: a fragment
     * instance outlives its view (back stack, configuration change), so a
     * fragment-scoped executor would be reused after it was already shut down
     * and every new task would be rejected with RejectedExecutionException.
     */
    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * List adapter, built in [onViewCreated].
     *
     * It cannot be a plain field initializer: [NodeAdapter] takes the current
     * poll interval, which is read from preferences through `requireContext()`.
     * Field initializers run during fragment construction, i.e. before
     * [onAttach], so calling `requireContext()` there throws
     * `IllegalStateException: Fragment not attached to a context`.
     */
    private var adapter: NodeAdapter? = null

    /** True while a poll is in flight, so a slow request is not doubled up. */
    private var refreshing = false

    /**
     * Re-posts itself on the main thread every poll interval. Using a Runnable
     * instead of a timer keeps cancellation trivial in [onDestroyView].
     */
    private val pollTask = object : Runnable {
        override fun run() {
            refresh(initial = false)
            mainHandler.postDelayed(this, pollIntervalMillis())
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStatusBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.listStatus.layoutManager = LinearLayoutManager(requireContext())
        // Built here, not in a field initializer: the adapter needs the poll
        // interval, which reads preferences through requireContext().
        val listAdapter = NodeAdapter(pollIntervalMillis()) { uuid -> openDetail(uuid) }
        adapter = listAdapter
        binding.listStatus.adapter = listAdapter

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        refresh(initial = true)
    }

    /**
     * Loads the node list once and renders it.
     *
     * @param initial when true the spinner may be shown, because there is
     *        nothing on screen yet; later polls always run invisibly.
     */
    private fun refresh(initial: Boolean) {
        if (refreshing) return
        val executor = networkExecutor ?: return
        refreshing = true
        val context = requireContext().applicationContext
        if (initial) showLoading()
        binding.progressStatus.postDelayed({
            if (_binding != null && (adapter?.itemCount ?: 0) == 0) showLoading()
        }, SPINNER_DELAY_MS)

        executor.execute {
            val nodes = KomariRepository.loadNodes(context)
            mainHandler.post {
                if (_binding == null) return@post
                refreshing = false
                binding.progressStatus.visibility = View.GONE
                binding.textStatusEmpty.visibility =
                    if (nodes.isEmpty()) View.VISIBLE else View.GONE
                adapter?.submit(nodes)
                if (initial) schedulePoll()
            }
        }
    }

    /** Shows the spinner; only ever used while the list is still empty. */
    private fun showLoading() {
        if ((adapter?.itemCount ?: 0) > 0) return
        binding.progressStatus.visibility = View.VISIBLE
        binding.textStatusEmpty.visibility = View.GONE
    }

    /** Starts the repeating poll using the current preference. */
    private fun schedulePoll() {
        mainHandler.removeCallbacks(pollTask)
        // The first run is deferred: the initial load already fetched the list.
        mainHandler.postDelayed(pollTask, pollIntervalMillis())
    }

    /** Reads the poll interval preference, falling back to the default. */
    private fun pollIntervalMillis(): Long =
        SettingsRepository.getStatusPollIntervalSeconds(requireContext()) * 1000L

    /** Navigates to the detail screen for the tapped node. */
    private fun openDetail(uuid: String) {
        val args = Bundle().apply { putString(StatusDetailFragment.ARG_UUID, uuid) }
        // Use the action id so the detail entry is pushed onto the back stack.
        findNavController().navigate(R.id.action_nav_status_to_nav_status_detail, args)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // The poll, any pending "show spinner" callback and the executor must
        // all die with the view; a later view recreation rebuilds the pool.
        mainHandler.removeCallbacks(pollTask)
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        refreshing = false
        binding.listStatus.adapter = null
        adapter = null
        _binding = null
    }

    /**
     * Refetches as soon as the screen becomes visible again.
     *
     * Signing in or out happens on a different screen, so the identity used by
     * the poll can change while this fragment is stopped. Waiting for the next
     * tick would leave the list showing rows that belong to the previous
     * session (a hidden node missing right after sign-in, or still present
     * right after sign-out).
     */
    override fun onStart() {
        super.onStart()
        if ((adapter?.itemCount ?: 0) > 0) refresh(initial = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Defensive: only needed if the fragment is torn down without a matching
        // onDestroyView (shutdownNow is idempotent).
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }

    private companion object {
        /** Grace period before the spinner appears, to avoid a flash on fast loads. */
        const val SPINNER_DELAY_MS = 250L
    }
}