package org.sparkorg.sparkmanage.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import org.sparkorg.sparkmanage.AccountActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.ContentCache
import org.sparkorg.sparkmanage.data.ForumSessionStore
import org.sparkorg.sparkmanage.data.InstanceConfigRepository
import org.sparkorg.sparkmanage.data.InstanceSyncService
import org.sparkorg.sparkmanage.data.KomariRepository
import org.sparkorg.sparkmanage.databinding.FragmentInstanceAddressBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Edits the four instance addresses.
 *
 * Main, status and forum may be left blank, which means "automatic": the app
 * uses the last value synced from the sync server (or the built-in default).
 * Automatic sync never writes into these fields; it only updates the internal
 * fallback cache and the "effective" line below each field.
 *
 * Manual saves never sign a main/status account out. If a changed effective
 * main/status address has a signed-in account, that field is blocked and the
 * user is sent to the Account page. The forum token is separate, so changing
 * the forum address simply clears it. The separate "sync now" action follows
 * the automatic-sync rule: it may test the old main/status credential and sign
 * out if the new server rejects it.
 */
class InstanceAddressFragment : Fragment() {

    private var _binding: FragmentInstanceAddressBinding? = null
    private val binding get() = _binding!!

    private var networkExecutor: ExecutorService? = null
    private var busy = false

    private data class Form(
        val sync: String,
        val main: String?,
        val status: String?,
        val forum: String?,
        val syncChanged: Boolean,
        val mainChanged: Boolean,
        val statusChanged: Boolean,
        val forumChanged: Boolean
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentInstanceAddressBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        busy = false
        populateFields()
        binding.buttonInstanceSave.setOnClickListener { save(thenExit = false) }
        binding.buttonInstanceSync.setOnClickListener { syncNow() }

        // Both the system back button and the toolbar up arrow must ask before
        // discarding unsaved edits.
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    attemptExit()
                }
            }
        )

        networkExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onResume() {
        super.onResume()
        // Returning from the Account page may have changed login state; the
        // effective lines are unchanged but cheap to refresh.
        if (_binding != null) renderEffective()
    }

    private fun populateFields() {
        val context = requireContext().applicationContext
        binding.inputInstanceSync.setText(InstanceConfigRepository.syncUrl(context))
        binding.inputInstanceMain.setText(InstanceConfigRepository.mainOverride(context).orEmpty())
        binding.inputInstanceStatus.setText(InstanceConfigRepository.statusOverride(context).orEmpty())
        binding.inputInstanceForum.setText(InstanceConfigRepository.forumOverride(context).orEmpty())
        renderEffective()
        showMessage(null)
    }

    /** Shows the effective values below the fields. */
    private fun renderEffective() {
        if (_binding == null) return
        val context = requireContext().applicationContext
        binding.textInstanceSyncEffective.text =
            getString(R.string.instance_sync_source, InstanceConfigRepository.syncUrl(context))
        binding.textInstanceMainEffective.text =
            getString(R.string.instance_effective, InstanceConfigRepository.effectiveMain(context))
        binding.textInstanceStatusEffective.text =
            getString(R.string.instance_effective, InstanceConfigRepository.effectiveStatus(context))
        binding.textInstanceForumEffective.text =
            getString(R.string.instance_effective, InstanceConfigRepository.effectiveForum(context))
    }

    private fun showMessage(message: String?) {
        if (_binding == null) return
        binding.textInstanceMessage.text = message.orEmpty()
        binding.textInstanceMessage.visibility =
            if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun setBusy(value: Boolean) {
        if (_binding == null) return
        busy = value
        binding.inputInstanceSync.isEnabled = !value
        binding.inputInstanceMain.isEnabled = !value
        binding.inputInstanceStatus.isEnabled = !value
        binding.inputInstanceForum.isEnabled = !value
        binding.buttonInstanceSave.isEnabled = !value
        binding.buttonInstanceSync.isEnabled = !value
    }

    /** Parses and validates the form; null means an inline error was set. */
    private fun readForm(): Form? {
        if (_binding == null) return null
        val context = requireContext().applicationContext
        binding.inputInstanceSync.error = null
        binding.inputInstanceMain.error = null
        binding.inputInstanceStatus.error = null
        binding.inputInstanceForum.error = null

        val syncRaw = binding.inputInstanceSync.text?.toString().orEmpty().trim()
        val sync = InstanceConfigRepository.normalizeUrl(syncRaw)
        if (sync == null) {
            binding.inputInstanceSync.error = getString(R.string.instance_error_sync_required)
            return null
        }

        val mainRaw = binding.inputInstanceMain.text?.toString().orEmpty().trim()
        val main = if (mainRaw.isBlank()) null else InstanceConfigRepository.normalizeUrl(mainRaw)
        if (mainRaw.isNotBlank() && main == null) {
            binding.inputInstanceMain.error = getString(R.string.instance_error_invalid_url)
            return null
        }

        val statusRaw = binding.inputInstanceStatus.text?.toString().orEmpty().trim()
        val status = if (statusRaw.isBlank()) null else InstanceConfigRepository.normalizeUrl(statusRaw)
        if (statusRaw.isNotBlank() && status == null) {
            binding.inputInstanceStatus.error = getString(R.string.instance_error_invalid_url)
            return null
        }

        val forumRaw = binding.inputInstanceForum.text?.toString().orEmpty().trim()
        val forum = if (forumRaw.isBlank()) {
            null
        } else {
            InstanceConfigRepository.normalizeForumUrl(forumRaw)
        }
        if (forumRaw.isNotBlank() && forum == null) {
            binding.inputInstanceForum.error = getString(R.string.instance_error_invalid_url)
            return null
        }

        return Form(
            sync = sync,
            main = main,
            status = status,
            forum = forum,
            syncChanged = sync != InstanceConfigRepository.syncUrl(context),
            mainChanged = main != InstanceConfigRepository.mainOverride(context),
            statusChanged = status != InstanceConfigRepository.statusOverride(context),
            forumChanged = forum != InstanceConfigRepository.forumOverride(context)
        )
    }

    private fun isDirty(): Boolean {
        if (_binding == null) return false
        val context = requireContext().applicationContext
        val syncRaw = binding.inputInstanceSync.text?.toString().orEmpty().trim()
        val mainRaw = binding.inputInstanceMain.text?.toString().orEmpty().trim()
        val statusRaw = binding.inputInstanceStatus.text?.toString().orEmpty().trim()
        val forumRaw = binding.inputInstanceForum.text?.toString().orEmpty().trim()

        val sync = InstanceConfigRepository.normalizeUrl(syncRaw)
        val main = if (mainRaw.isBlank()) null else InstanceConfigRepository.normalizeUrl(mainRaw)
        val status = if (statusRaw.isBlank()) null else InstanceConfigRepository.normalizeUrl(statusRaw)
        val forum = if (forumRaw.isBlank()) {
            null
        } else {
            InstanceConfigRepository.normalizeForumUrl(forumRaw)
        }

        return sync != InstanceConfigRepository.syncUrl(context) ||
            main != InstanceConfigRepository.mainOverride(context) ||
            (mainRaw.isNotBlank() && main == null) ||
            status != InstanceConfigRepository.statusOverride(context) ||
            (statusRaw.isNotBlank() && status == null) ||
            forum != InstanceConfigRepository.forumOverride(context) ||
            (forumRaw.isNotBlank() && forum == null)
    }

    private fun attemptExit() {
        if (!isDirty()) {
            popBack()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.instance_unsaved_title)
            .setMessage(R.string.instance_unsaved_message)
            .setPositiveButton(R.string.instance_save_changes) { _, _ -> save(thenExit = true) }
            .setNeutralButton(R.string.instance_discard) { _, _ -> popBack() }
            .setNegativeButton(R.string.instance_cancel, null)
            .show()
    }

    private fun popBack() {
        if (isAdded) findNavController().popBackStack()
    }

    private fun save(thenExit: Boolean) {
        if (busy || _binding == null) return
        val context = requireContext().applicationContext
        val form = readForm() ?: return
        if (!form.syncChanged && !form.mainChanged && !form.statusChanged &&
            !form.forumChanged
        ) {
            showMessage(getString(R.string.instance_no_changes))
            if (thenExit) popBack()
            return
        }

        val oldSync = InstanceConfigRepository.syncUrl(context)
        val oldMain = InstanceConfigRepository.effectiveMain(context)
        val oldStatus = InstanceConfigRepository.effectiveStatus(context)
        val oldForum = InstanceConfigRepository.effectiveForum(context)
        val newMain = form.main
            ?: InstanceConfigRepository.autoMain(context)
            ?: InstanceConfigRepository.DEFAULT_MAIN_URL
        val newStatus = form.status
            ?: InstanceConfigRepository.autoStatus(context)
            ?: InstanceConfigRepository.DEFAULT_STATUS_URL
        val newForum = form.forum
            ?: InstanceConfigRepository.autoForum(context)
            ?: InstanceConfigRepository.DEFAULT_FORUM_URL

        val mainConflict =
            newMain != oldMain && AccountRepository.isSignedIn(context, "home")
        val statusConflict =
            newStatus != oldStatus && AccountRepository.isSignedIn(context, "status")
        val canSaveSync = form.syncChanged
        val canSaveMain = form.mainChanged && !mainConflict
        val canSaveStatus = form.statusChanged && !statusConflict
        val canSaveForum = form.forumChanged
        val hasConflict = mainConflict || statusConflict
        val hasNonConflicting = canSaveSync || canSaveMain || canSaveStatus || canSaveForum

        val diff = ArrayList<String>()
        if (form.syncChanged) {
            diff.add(getString(R.string.instance_diff_sync, oldSync, form.sync))
        }
        if (form.mainChanged) {
            diff.add(getString(R.string.instance_diff_main, oldMain, newMain))
        }
        if (form.statusChanged) {
            diff.add(getString(R.string.instance_diff_status, oldStatus, newStatus))
        }
        if (form.forumChanged) {
            diff.add(getString(R.string.instance_diff_forum, oldForum, newForum))
            if (ForumSessionStore.token(context) != null) {
                diff.add(getString(R.string.instance_forum_login_cleared))
            }
        }
        if (mainConflict) diff.add(getString(R.string.instance_conflict_home))
        if (statusConflict) diff.add(getString(R.string.instance_conflict_status))

        val builder = AlertDialog.Builder(requireContext())
            .setTitle(
                if (hasConflict) R.string.instance_conflict_title
                else R.string.instance_changes_title
            )
            .setMessage(diff.joinToString("\n"))
            .setNegativeButton(R.string.instance_cancel, null)

        if (hasNonConflicting) {
            builder.setPositiveButton(
                if (hasConflict) R.string.instance_save_non_conflicting
                else R.string.instance_save
            ) { _, _ ->
                val applied = applyChanges(
                    context,
                    form,
                    canSaveSync,
                    canSaveMain,
                    canSaveStatus,
                    canSaveForum,
                    oldMain,
                    oldStatus,
                    oldForum
                )
                if (!applied) {
                    showMessage(getString(R.string.instance_save_failed))
                    return@setPositiveButton
                }
                if (hasConflict) {
                    // Non-conflicting fields are stored; the blocked inputs
                    // stay in the form so they can be saved after sign-out.
                    showMessage(getString(R.string.instance_saved_partial))
                } else if (thenExit) {
                    popBack()
                } else {
                    showMessage(getString(R.string.instance_saved))
                }
            }
        }
        if (hasConflict) {
            builder.setNeutralButton(R.string.instance_go_account) { _, _ ->
                openAccount(if (mainConflict) "home" else "status")
            }
        }
        builder.show()
    }

    /** Applies the selected fields and invalidates caches when needed. */
    private fun applyChanges(
        context: Context,
        form: Form,
        saveSync: Boolean,
        saveMain: Boolean,
        saveStatus: Boolean,
        saveForum: Boolean,
        oldMain: String,
        oldStatus: String,
        oldForum: String
    ): Boolean {
        if (saveSync && !InstanceConfigRepository.setSyncUrl(context, form.sync)) return false
        if (saveMain && !InstanceConfigRepository.setMainOverride(context, form.main)) return false
        if (saveStatus && !InstanceConfigRepository.setStatusOverride(context, form.status)) return false
        if (saveForum && !InstanceConfigRepository.setForumOverride(context, form.forum)) return false

        val newMain = InstanceConfigRepository.effectiveMain(context)
        val newStatus = InstanceConfigRepository.effectiveStatus(context)
        val newForum = InstanceConfigRepository.effectiveForum(context)
        if (newMain != oldMain) ContentCache.clearAll(context)
        if (newStatus != oldStatus) KomariRepository.invalidateCache()
        if (newForum != oldForum) ForumSessionStore.clear(context)
        renderEffective()
        return true
    }

    /**
     * Runs the automatic sync immediately.
     *
     * Unlike a manual save, this may test the old credential and sign out if
     * the new server rejects it. The sync source field is persisted first so
     * the action uses exactly the URL shown.
     */
    private fun syncNow() {
        if (busy || _binding == null) return
        val context = requireContext().applicationContext
        val syncRaw = binding.inputInstanceSync.text?.toString().orEmpty().trim()
        val sync = InstanceConfigRepository.normalizeUrl(syncRaw)
        if (sync == null) {
            binding.inputInstanceSync.error = getString(R.string.instance_error_sync_required)
            return
        }
        binding.inputInstanceSync.error = null
        if (!InstanceConfigRepository.setSyncUrl(context, sync)) {
            binding.inputInstanceSync.error = getString(R.string.instance_error_invalid_url)
            return
        }

        setBusy(true)
        showMessage(getString(R.string.instance_syncing))
        networkExecutor?.execute {
            val outcome = try {
                InstanceSyncService.sync(context)
            } catch (e: Exception) {
                null
            }
            postToView {
                setBusy(false)
                renderEffective()
                if (outcome == null) {
                    showMessage(getString(R.string.instance_sync_failed))
                } else {
                    showSyncOutcome(outcome)
                }
            }
        }
    }

    private fun showSyncOutcome(outcome: InstanceSyncService.Outcome) {
        val lines = ArrayList<String>()
        if (!outcome.success) lines.add(getString(R.string.instance_sync_failed))
        if (outcome.mainChanged) {
            lines.add(getString(R.string.instance_sync_main_changed, outcome.mainUrl))
        }
        if (outcome.statusChanged) {
            lines.add(getString(R.string.instance_sync_status_changed, outcome.statusUrl))
        }
        if (outcome.forumChanged) {
            lines.add(getString(R.string.instance_sync_forum_changed, outcome.forumUrl))
        }
        if (outcome.mainHeld) lines.add(getString(R.string.instance_sync_main_held))
        if (outcome.statusHeld) lines.add(getString(R.string.instance_sync_status_held))
        if (outcome.signedOutAccounts.isNotEmpty()) {
            val names = outcome.signedOutAccounts.joinToString(", ") { id ->
                if (id == "home") {
                    getString(R.string.account_kind_home)
                } else {
                    getString(R.string.account_kind_status)
                }
            }
            lines.add(getString(R.string.instance_sync_signed_out, names))
        }
        if (lines.isEmpty()) lines.add(getString(R.string.instance_sync_done))
        showMessage(lines.joinToString("\n"))
    }

    private fun openAccount(accountId: String) {
        startActivity(
            Intent(requireContext(), AccountActivity::class.java)
                .putExtra(AccountActivity.EXTRA_ACCOUNT_ID, accountId)
        )
    }

    private fun postToView(block: () -> Unit) {
        val root = _binding?.root ?: return
        root.post { if (_binding != null) block() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }
}
