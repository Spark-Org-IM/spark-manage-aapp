package org.sparkorg.sparkmanage.ui.status

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.fragment.app.Fragment
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.KomariModels
import org.sparkorg.sparkmanage.data.KomariRepository
import org.sparkorg.sparkmanage.data.SettingsRepository
import org.sparkorg.sparkmanage.databinding.FragmentStatusDetailBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Detail screen for a single Komari node.
 *
 * The screen plots the metric window returned by `/api/recent/{uuid}` (roughly
 * the last minute) and keeps polling while it is visible, so the charts scroll
 * continuously. History is accumulated locally across polls: the endpoint only
 * ever returns a short window, so a longer chart can only be built by appending
 * what each poll brings.
 *
 * Lifecycle mirrors [StatusFragment]: a single-thread executor for I/O, all UI
 * work back on the main handler. The executor is tied to the view, not the
 * fragment: it is created in [onViewCreated] and stopped in [onDestroyView], so
 * a recreated view always gets a fresh pool instead of submitting to one that
 * was already shut down.
 */
class StatusDetailFragment : Fragment() {

    private var _binding: FragmentStatusDetailBinding? = null
    private val binding get() = _binding!!

    /**
     * Worker thread for the metric poll.
     *
     * Created per view lifetime and stopped in [onDestroyView]. Keeping it as a
     * fragment-level `val` would let a rebuilt view submit to a terminated pool,
     * which the default AbortPolicy rejects with RejectedExecutionException.
     */
    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Node id passed by the list screen. */
    private var uuid: String = ""

    /** True while a poll is in flight, so a slow request is not doubled up. */
    private var refreshing = false

    /** True until the first successful render, so only the cold start shows a spinner. */
    private var firstLoad = true

    /**
     * End of the active fast-refresh window (epoch millis), 0 when idle.
     *
     * While active the poll runs every second instead of the settings interval;
     * [fastCountdownTask] keeps the button label in sync and ends the window.
     */
    private var fastUntilMillis = 0L

    /**
     * Metrics kept across polls. The API window (~1 minute) is shorter than a
     * useful chart, so each poll appends its samples and the union is plotted.
     * Bounded by [MAX_HISTORY] to keep memory and chart cost constant.
     */
    private val history = ArrayList<KomariModels.MetricsSample>()

    /** Static node info, resolved once by the first load. */
    private var node: KomariModels.NodeInfo? = null

    /** Re-posts itself on the main thread every poll interval. */
    private val pollTask = object : Runnable {
        override fun run() {
            load(initial = false)
            mainHandler.postDelayed(this, pollIntervalMillis())
        }
    }

    /**
     * Ticks once per second while fast refresh is active: repaints the button
     * countdown and ends the window when its deadline passes.
     */
    private val fastCountdownTask = object : Runnable {
        override fun run() {
            val remainingMillis = fastUntilMillis - System.currentTimeMillis()
            if (remainingMillis <= 0L) {
                stopFastRefresh()
                return
            }
            renderFastButton()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uuid = arguments?.getString(ARG_UUID).orEmpty()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentStatusDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.buttonStatusDetailRetry.setOnClickListener { load(initial = true) }
        binding.buttonStatusDetailFast.setOnClickListener {
            if (isFastRefreshActive()) stopFastRefresh() else startFastRefresh()
        }

        if (uuid.isBlank()) {
            // Defensive: navigation always supplies an argument, but a blank id
            // can never be resolved, so fail fast into the error state.
            showError()
            return
        }

        // A view recreated mid-window must resume the countdown; the deadline
        // itself survives because it is stored as an absolute timestamp.
        if (isFastRefreshActive()) {
            renderFastButton()
            mainHandler.post(fastCountdownTask)
        }

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        load(initial = true)
    }

    /**
     * Loads recent metrics (and, once, the node info) and re-renders the screen.
     *
     * @param initial when true the spinner may be shown and the node info is
     *        fetched; later polls only refresh the metric window.
     */
    private fun load(initial: Boolean) {
        if (refreshing) return
        val executor = networkExecutor ?: return
        refreshing = true
        if (initial && firstLoad) showLoading()

        val context = requireContext().applicationContext
        val id = uuid
        executor.execute {
            val samples = KomariRepository.loadRecentMetrics(context, id)
            val resolved = if (initial && node == null) resolveNode(context, id) else node
            mainHandler.post {
                if (_binding == null) return@post
                refreshing = false
                onLoaded(resolved, samples, initial)
            }
        }
    }

    /** Looks up the node info in the cached list; null when it is not present. */
    private fun resolveNode(
        context: android.content.Context,
        id: String
    ): KomariModels.NodeInfo? =
        KomariRepository.loadNodes(context).firstOrNull { it.uuid == id }

    /** Applies a successful (or empty) load to the UI. */
    private fun onLoaded(
        node: KomariModels.NodeInfo?,
        samples: List<KomariModels.MetricsSample>,
        initial: Boolean
    ) {
        if (node == null && samples.isEmpty()) {
            // Nothing to show at all: either the id is unknown or the network
            // is down. Only the very first load may surface the error screen.
            if (initial && firstLoad) showError()
            return
        }

        firstLoad = false
        binding.progressStatusDetail.visibility = View.GONE
        binding.groupStatusDetailError.visibility = View.GONE
        binding.scrollStatusDetail.visibility = View.VISIBLE

        if (node != null) {
            this.node = node
            renderSpecs(node)
        }
        appendHistory(samples)
        renderHeader()
        renderMetrics()
        if (initial) schedulePoll()
    }

    /** Appends new samples (deduplicated by timestamp) and trims the history. */
    private fun appendHistory(samples: List<KomariModels.MetricsSample>) {
        val lastKnown = history.lastOrNull()?.timestampMillis ?: 0L
        for (sample in samples) {
            if (sample.timestampMillis > lastKnown) history += sample
        }
        // The first window may itself be larger than the cap.
        if (history.size > MAX_HISTORY) {
            history.subList(0, history.size - MAX_HISTORY).clear()
        }
    }

    /** Renders the online dot, name and "last updated" line. */
    private fun renderHeader() {
        val now = System.currentTimeMillis()
        val info = node
        val online = info?.isOnline(
            now,
            // The timeout tracks the normal interval on purpose: a Komari node
            // heartbeats every 3-4s, so tying it to the 1s fast-refresh poll
            // would flip a healthy node to "offline" between heartbeats.
            KomariRepository.onlineTimeoutMillis(settingsPollIntervalMillis())
        ) ?: false
        val onlineColor = if (online) ONLINE_COLOR else OFFLINE_COLOR

        binding.dotDetailOnline.background?.setTint(onlineColor)
        binding.textDetailName.text = info?.name?.takeUnless { it.isBlank() }
            ?: getString(R.string.status_detail_unknown_node)

        val latest = history.lastOrNull()
        binding.textDetailUpdated.text = if (latest == null) {
            getString(R.string.status_detail_no_data)
        } else {
            val clock = android.text.format.DateFormat.format("HH:mm:ss", latest.timestampMillis)
            getString(R.string.status_detail_updated_at, clock)
        }
        binding.textDetailOverview.text = buildOverviewText(info)
    }

    /** Builds the one-line summary shown under the node name. */
    private fun buildOverviewText(info: KomariModels.NodeInfo?): String {
        if (info == null) return ""
        val parts = ArrayList<String>(4)
        if (info.os.isNotBlank()) parts += info.os
        if (info.arch.isNotBlank()) parts += info.arch
        if (info.cpuCores > 0) parts += getString(R.string.status_detail_cores, info.cpuCores)
        if (info.region.isNotBlank()) parts += info.region
        if (info.publicRemark.isNotBlank()) parts += info.publicRemark
        return parts.joinToString(" · ")
    }

    /** Renders every metric block from the newest sample. */
    private fun renderMetrics() {
        val latest = history.lastOrNull() ?: return
        val info = node

        // CPU: percentage line chart, fixed 0..100 so shape changes are visible.
        binding.textDetailCpuValue.text = StatusFormat.percent100(latest.cpuUsage)
        binding.chartDetailCpu.setData(
            listOf(SparkLineView.Series(history.map { it.cpuUsage.toFloat() }, CHART_COLOR_1)),
            fixedMax = 100f
        )

        // Memory: progress bar plus a used-bytes line chart.
        val ramFraction = StatusFormat.ratio(latest.ramUsed, latest.ramTotal)
        binding.textDetailRamValue.text = getString(
            R.string.status_detail_value_pair,
            StatusFormat.bytes(latest.ramUsed),
            StatusFormat.bytes(latest.ramTotal)
        )
        binding.barDetailRam.setRatio(ramFraction.toFloat())
        binding.chartDetailRam.setData(
            listOf(SparkLineView.Series(history.map { it.ramUsed.toFloat() }, CHART_COLOR_1, filled = true))
        )

        // Swap: hidden when the node has none configured.
        val hasSwap = (info?.swapTotal ?: latest.swapTotal) > 0L
        binding.textDetailSwapTitle.visibility = if (hasSwap) View.VISIBLE else View.GONE
        binding.textDetailSwapValue.visibility = if (hasSwap) View.VISIBLE else View.GONE
        binding.barDetailSwap.visibility = if (hasSwap) View.VISIBLE else View.GONE
        if (hasSwap) {
            binding.textDetailSwapValue.text = getString(
                R.string.status_detail_value_pair,
                StatusFormat.bytes(latest.swapUsed),
                StatusFormat.bytes(latest.swapTotal)
            )
            binding.barDetailSwap.setRatio(
                StatusFormat.ratio(latest.swapUsed, latest.swapTotal).toFloat()
            )
        }

        // Load average: the three windows share one chart.
        binding.textDetailLoadValue.text = getString(
            R.string.status_detail_load_value,
            latest.load1,
            latest.load5,
            latest.load15
        )
        binding.chartDetailLoad.setData(
            listOf(
                SparkLineView.Series(history.map { it.load1.toFloat() }, CHART_COLOR_1),
                SparkLineView.Series(history.map { it.load5.toFloat() }, CHART_COLOR_2),
                SparkLineView.Series(history.map { it.load15.toFloat() }, CHART_COLOR_3)
            )
        )

        // Network: up/down rates, plus cumulative totals as text.
        binding.textDetailNetworkValue.text = getString(
            R.string.status_detail_network_value,
            StatusFormat.rate(latest.networkUpRate),
            StatusFormat.rate(latest.networkDownRate)
        )
        binding.chartDetailNetwork.setData(
            listOf(
                SparkLineView.Series(history.map { it.networkUpRate.toFloat() }, CHART_COLOR_1),
                SparkLineView.Series(history.map { it.networkDownRate.toFloat() }, CHART_COLOR_2)
            )
        )

        // Connections: TCP / UDP counts.
        binding.textDetailConnectionsValue.text = getString(
            R.string.status_detail_connections_value,
            latest.tcpConnections,
            latest.udpConnections
        )
        binding.chartDetailConnections.setData(
            listOf(
                SparkLineView.Series(history.map { it.tcpConnections.toFloat() }, CHART_COLOR_1),
                SparkLineView.Series(history.map { it.udpConnections.toFloat() }, CHART_COLOR_2)
            )
        )

        // Disk: used / total, no chart (it barely moves).
        binding.textDetailDiskValue.text = getString(
            R.string.status_detail_value_pair,
            StatusFormat.bytes(latest.diskUsed),
            StatusFormat.bytes(latest.diskTotal)
        )
    }

    /** Fills the specs table with the static hardware/software facts. */
    private fun renderSpecs(info: KomariModels.NodeInfo) {
        val table = binding.tableDetailSpecs
        table.removeAllViews()
        addSpecRow(table, getString(R.string.status_detail_spec_cpu), info.cpuName)
        addSpecRow(table, getString(R.string.status_detail_spec_cores), coreText(info))
        addSpecRow(table, getString(R.string.status_detail_spec_arch), info.arch)
        addSpecRow(table, getString(R.string.status_detail_spec_os), info.os)
        addSpecRow(table, getString(R.string.status_detail_spec_kernel), info.kernelVersion)
        addSpecRow(table, getString(R.string.status_detail_spec_gpu), info.gpuName)
        addSpecRow(table, getString(R.string.status_detail_spec_virtualization), info.virtualization)
        addSpecRow(table, getString(R.string.status_detail_spec_region), info.region)
        addSpecRow(table, getString(R.string.status_detail_spec_mem), StatusFormat.bytes(info.memTotal))
        addSpecRow(table, getString(R.string.status_detail_spec_disk), StatusFormat.bytes(info.diskTotal))
    }

    /** Renders physical / logical core counts, e.g. "8 (4 physical)". */
    private fun coreText(info: KomariModels.NodeInfo): String {
        if (info.cpuCores <= 0) return "-"
        return if (info.cpuPhysicalCores > 0) {
            getString(R.string.status_detail_cores_physical, info.cpuCores, info.cpuPhysicalCores)
        } else {
            info.cpuCores.toString()
        }
    }

    /** Adds one label/value row to the specs table, skipping empty values. */
    private fun addSpecRow(table: TableLayout, label: String, value: String) {
        if (value.isBlank()) return
        val context = requireContext()
        // Text colors are resolved from the theme so the table follows light /
        // dark mode. The layout uses "?android:attr/textColorSecondary" for the
        // same reason; the programmatic path cannot use attributes directly.
        val labelColor = resolveTextColor(context, android.R.attr.textColorSecondary)
        val valueColor = resolveTextColor(context, android.R.attr.textColorPrimary)
        val row = TableRow(context)
        val labelView = TextView(context).apply {
            text = label
            setTextColor(labelColor)
            textSize = SPEC_TEXT_SIZE_SP
        }
        val valueView = TextView(context).apply {
            text = value
            setTextColor(valueColor)
            textSize = SPEC_TEXT_SIZE_SP
            typeface = Typeface.DEFAULT
            gravity = Gravity.END
        }
        // Label column stays as narrow as its content; the value takes the rest.
        row.addView(labelView, TableRow.LayoutParams().apply { weight = 0f })
        row.addView(valueView, TableRow.LayoutParams(0, TableRow.LayoutParams.WRAP_CONTENT, 1f))
        table.addView(
            row,
            TableRow.LayoutParams(
                TableRow.LayoutParams.MATCH_PARENT,
                TableRow.LayoutParams.WRAP_CONTENT
            )
        )
    }

    /** Resolves a theme color attribute to an ARGB int. */
    private fun resolveTextColor(context: android.content.Context, attr: Int): Int {
        val value = android.util.TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) {
                androidx.core.content.ContextCompat.getColor(context, value.resourceId)
            } else {
                value.data
            }
        } else {
            android.graphics.Color.DKGRAY
        }
    }

    /** Starts the repeating poll using the current preference. */
    private fun schedulePoll() {
        mainHandler.removeCallbacks(pollTask)
        mainHandler.postDelayed(pollTask, pollIntervalMillis())
    }

    /** Reads the poll interval preference, falling back to the default. */
    private fun settingsPollIntervalMillis(): Long =
        SettingsRepository.getStatusPollIntervalSeconds(requireContext()) * 1000L

    /**
     * Effective delay until the next poll: 1s while the fast-refresh window is
     * open, otherwise the user-configured interval. Once the window expires
     * every later schedule naturally falls back to the setting.
     */
    private fun pollIntervalMillis(): Long =
        if (isFastRefreshActive()) FAST_POLL_INTERVAL_MILLIS else settingsPollIntervalMillis()

    /** True while the 30s fast-refresh window has not yet reached its deadline. */
    private fun isFastRefreshActive(): Boolean = fastUntilMillis > System.currentTimeMillis()

    /**
     * Opens the 30s fast-refresh window: the poll is re-armed immediately (so
     * the first fast refresh lands right away) and the countdown starts.
     */
    private fun startFastRefresh() {
        fastUntilMillis = System.currentTimeMillis() + FAST_REFRESH_WINDOW_MILLIS
        renderFastButton()
        mainHandler.removeCallbacks(fastCountdownTask)
        mainHandler.post(fastCountdownTask)
        // Re-arm the poll now instead of waiting out the previous delay.
        mainHandler.removeCallbacks(pollTask)
        mainHandler.post(pollTask)
    }

    /** Closes the fast-refresh window and returns to the configured interval. */
    private fun stopFastRefresh() {
        fastUntilMillis = 0L
        mainHandler.removeCallbacks(fastCountdownTask)
        renderFastButton()
        schedulePoll()
    }

    /** Repaints the button: countdown label while active, idle label otherwise. */
    private fun renderFastButton() {
        if (_binding == null) return
        binding.buttonStatusDetailFast.text = if (isFastRefreshActive()) {
            // Round up so the label starts at 30s and never shows 0s.
            val remainingSeconds =
                ((fastUntilMillis - System.currentTimeMillis() + 999L) / 1000L).toInt()
            getString(R.string.status_detail_fast_stop, remainingSeconds)
        } else {
            getString(R.string.status_detail_fast_refresh)
        }
    }

    /** Shows the spinner; used for the cold start only. */
    private fun showLoading() {
        binding.progressStatusDetail.visibility = View.VISIBLE
        binding.groupStatusDetailError.visibility = View.GONE
        binding.scrollStatusDetail.visibility = View.GONE
    }

    /** Shows the error state with a retry button. */
    private fun showError() {
        binding.progressStatusDetail.visibility = View.GONE
        binding.scrollStatusDetail.visibility = View.GONE
        binding.groupStatusDetailError.visibility = View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // The poll and any pending "show spinner" callback must die with the
        // view, and so must the executor: a later view recreation rebuilds it.
        mainHandler.removeCallbacks(pollTask)
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        refreshing = false
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // Defensive: only needed if the fragment is torn down without a matching
        // onDestroyView (shutdownNow is idempotent).
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }

    companion object {
        /** Navigation argument: the uuid of the node to display. */
        const val ARG_UUID = "uuid"

        /** Upper bound on the retained metric samples (roughly 10 minutes at 15s). */
        private const val MAX_HISTORY = 60

        /** Fast refresh: 30s window polling once per second, see startFastRefresh. */
        private const val FAST_REFRESH_WINDOW_MILLIS = 30_000L
        private const val FAST_POLL_INTERVAL_MILLIS = 1_000L

        /** Font size of the specs table rows, in scaled pixels. */
        private const val SPEC_TEXT_SIZE_SP = 13f

        /** Online / offline indicator colors, shared with the list adapter. */
        private val ONLINE_COLOR = 0xFF43A047.toInt()
        private val OFFLINE_COLOR = 0xFF9E9E9E.toInt()

        /** Series palette for the sparkline charts, one hue per plotted line. */
        private val CHART_COLOR_1 = 0xFF1E88E5.toInt()
        private val CHART_COLOR_2 = 0xFFF4511E.toInt()
        private val CHART_COLOR_3 = 0xFF43A047.toInt()
    }
}
