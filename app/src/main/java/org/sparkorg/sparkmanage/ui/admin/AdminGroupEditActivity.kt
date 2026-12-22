package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.GroupApi
import org.sparkorg.sparkmanage.databinding.ActivityGroupEditBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Create or edit one user group (permission bundle).
 *
 * Each permission gets the site's four-state selector (allow / review / not
 * granted / deny), built from the vocabulary the server returns, so a grant
 * added on the server shows up without an app update. Member rows are
 * added/removed one at a time; both endpoints answer the whole group back, so
 * the list refreshes from the response instead of a second GET.
 */
class AdminGroupEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGroupEditBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    /** grant id → the four radio buttons that select its state. */
    private val stateGroups = LinkedHashMap<String, RadioGroup>()

    /** The server's grant vocabulary; stable for the lifetime of the screen. */
    private var catalog: Map<String, String> = emptyMap()
    private var groupId: Long = 0L
    private var saving = false
    private var canEdit = false
    private var currentGroup: GroupApi.Group? = null
    private var candidates: List<GroupApi.Candidate> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityGroupEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarGroupEdit.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        groupId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)
        binding.buttonGroupSave.setOnClickListener { save() }
        binding.buttonGroupDelete.setOnClickListener { confirmDelete() }
        binding.buttonMemberAdd.setOnClickListener { addMember() }

        if (groupId <= 0L) {
            configureCreateMode()
        } else {
            configureEditMode()
            load()
        }
    }

    /* ── modes ────────────────────────────────────────────────────────── */

    private fun configureCreateMode() {
        binding.toolbarGroupEdit.setTitle(R.string.admin_group_create_title)
        binding.textGroupName.visibility = View.GONE
        binding.editGroupName.visibility = View.VISIBLE
        binding.buttonGroupDelete.visibility = View.GONE
        binding.textGroupMembers.visibility = View.GONE
        binding.containerMembers.visibility = View.GONE
        binding.editMemberUsername.visibility = View.GONE
        binding.buttonMemberAdd.visibility = View.GONE
        binding.buttonGroupSave.visibility = View.GONE
        loadPermissionsCatalog()
    }

    private fun configureEditMode() {
        binding.toolbarGroupEdit.setTitle(R.string.admin_group_edit_title)
        binding.textGroupName.visibility = View.VISIBLE
        binding.editGroupName.visibility = View.GONE
    }

    /* ── loading ──────────────────────────────────────────────────────── */

    /** Create mode has no group yet, but still needs the grant vocabulary. */
    private fun loadPermissionsCatalog() {
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = GroupApi.list(this)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                canEdit = profile?.hasPermission("groups.manage") == true
                when (result) {
                    is GroupApi.Result.Ok -> {
                        renderPermissions(result.value.permissions, emptyMap())
                        applyEditability()
                    }

                    is GroupApi.Result.Unauthorized ->
                        toast(R.string.admin_group_sign_in)

                    is GroupApi.Result.Forbidden ->
                        toast(R.string.admin_group_admin_only)

                    is GroupApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun load() {
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = GroupApi.get(this, groupId)
            val cands = GroupApi.candidates(this, groupId)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                val candidatesOk = cands as? GroupApi.Result.Ok
                canEdit = candidatesOk?.value?.canManage
                    ?: (profile?.hasPermission("groups.manage") == true)
                candidates = candidatesOk?.value?.candidates.orEmpty()
                when (result) {
                    is GroupApi.Result.Ok -> {
                        val group = result.value.group
                        currentGroup = group
                        binding.textGroupName.text = group.displayName
                        binding.editGroupLabel.setText(group.label)
                        binding.editGroupDescription.setText(group.description)
                        renderPermissions(result.value.permissions, group.permissionStates)
                        renderMembers(group)
                        applyEditability()
                    }

                    is GroupApi.Result.Unauthorized -> {
                        toast(R.string.admin_group_sign_in)
                        finish()
                    }

                    is GroupApi.Result.Forbidden -> {
                        toast(R.string.admin_group_admin_only)
                        finish()
                    }

                    is GroupApi.Result.Failed -> {
                        toastFailed(result)
                        finish()
                    }
                }
            }
        }
    }

    /** Enables/disables the whole form from the server-reported `canManage`. */
    private fun applyEditability() {
        binding.editGroupLabel.isEnabled = canEdit
        binding.editGroupDescription.isEnabled = canEdit
        if (groupId <= 0L) binding.editGroupName.isEnabled = canEdit
        binding.editMemberUsername.isEnabled = canEdit
        binding.buttonGroupSave.visibility = if (canEdit) View.VISIBLE else View.GONE
        binding.buttonGroupDelete.visibility =
            if (canEdit && groupId > 0L) View.VISIBLE else View.GONE
        binding.buttonMemberAdd.visibility =
            if (canEdit && groupId > 0L) View.VISIBLE else View.GONE
        for (group in stateGroups.values) {
            for (i in 0 until group.childCount) {
                group.getChildAt(i).isEnabled = canEdit
            }
        }
        currentGroup?.let { renderMembers(it) }
    }

    /* ── rendering ────────────────────────────────────────────────────── */

    /**
     * Renders one four-state selector per permission.
     *
     * The site returns every grant id, but a missing one defaults to
     * "not granted" (3) so an older payload still renders sensibly.
     */
    private fun renderPermissions(
        vocabulary: Map<String, String>,
        states: Map<String, Int>
    ) {
        catalog = vocabulary
        binding.containerPermissions.removeAllViews()
        stateGroups.clear()
        for ((grant, label) in vocabulary) {
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, SparkUi.dp(context, 8), 0, SparkUi.dp(context, 8))
            }
            block.addView(SparkUi.formLabel(this, label))
            val group = RadioGroup(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val current = states[grant] ?: 3
            val ids = ArrayList<Int>(4)
            for (state in 1..4) {
                val button = RadioButton(this).apply {
                    id = View.generateViewId()
                    tag = state
                    text = getString(stateLabel(state))
                    setTextAppearance(R.style.TextAppearance_Spark_Meta)
                }
                ids.add(button.id)
                group.addView(button)
            }
            // Check after all buttons exist so RadioGroup owns the state.
            group.check(ids[current - 1])
            for (button in ids) {
                group.findViewById<RadioButton>(button)?.isEnabled = canEdit
            }
            block.addView(group)
            stateGroups[grant] = group
            binding.containerPermissions.addView(block)
        }
    }

    private fun stateLabel(state: Int): Int = when (state) {
        1 -> R.string.admin_perm_allow
        2 -> R.string.admin_perm_review
        4 -> R.string.admin_perm_deny
        else -> R.string.admin_perm_none
    }

    /** Selected state per grant; a row with no selection means "not granted". */
    private fun currentStates(): Map<String, Int> {
        val states = LinkedHashMap<String, Int>()
        for ((grant, group) in stateGroups) {
            val checked = group.findViewById<RadioButton>(group.checkedRadioButtonId)
            states[grant] = (checked?.tag as? Int) ?: 3
        }
        return states
    }

    private fun renderMembers(group: GroupApi.Group) {
        binding.textGroupMembers.text = getString(
            R.string.admin_group_members, group.memberCount
        )
        binding.containerMembers.removeAllViews()
        val members = group.members.orEmpty()
        for (member in members) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, SparkUi.dp(context, 4), 0, SparkUi.dp(context, 4))
            }
            val text = SparkUi.body(
                this,
                getString(R.string.admin_group_member_row, member.displayName, member.username)
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            val removeSize = resources.getDimensionPixelSize(R.dimen.touch_target)
            val remove = ImageButton(this).apply {
                setImageResource(R.drawable.ic_delete)
                background = null
                contentDescription = getString(R.string.admin_group_member_remove)
                setColorFilter(SparkUi.attrColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
                layoutParams = LinearLayout.LayoutParams(removeSize, removeSize)
                setOnClickListener { confirmRemove(member) }
            }
            row.addView(text)
            if (canEdit) row.addView(remove)
            binding.containerMembers.addView(row)
        }
    }

    /* ── actions ──────────────────────────────────────────────────────── */

    private fun save() {
        if (saving || !canEdit) return
        val label = binding.editGroupLabel.text.toString().trim()
        val description = binding.editGroupDescription.text.toString().trim()
        val states = currentStates()

        if (groupId <= 0L) {
            val name = binding.editGroupName.text.toString().trim()
            if (name.isBlank()) {
                binding.editGroupName.error = getString(R.string.admin_group_name)
                return
            }
            busy(true)
            executor.execute {
                val result = GroupApi.create(this, name, label, description, states)
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    busy(false)
                    if (result is GroupApi.Result.Ok) {
                        toast(R.string.admin_group_created)
                        finish()
                    } else {
                        report(result)
                    }
                }
            }
            return
        }

        busy(true)
        executor.execute {
            val result = GroupApi.save(this, groupId, label, description, states)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                if (result is GroupApi.Result.Ok) {
                    toast(R.string.admin_group_saved)
                    currentGroup = result.value
                    renderPermissions(catalog, result.value.permissionStates)
                    renderMembers(result.value)
                } else {
                    report(result)
                }
            }
        }
    }

    private fun addMember() {
        if (!canEdit) return
        val username = binding.editMemberUsername.text.toString().trim()
        if (username.isBlank()) {
            showCandidatePicker()
            return
        }
        addMemberUsername(username)
    }

    private fun showCandidatePicker() {
        val existing = currentGroup?.members?.map { it.username }?.toSet().orEmpty()
        val available = candidates.filter { !existing.contains(it.username) }
        if (available.isEmpty()) {
            toast(R.string.admin_group_candidates_empty)
            return
        }
        val labels = available.map {
            "${it.displayName} (@${it.username})" + if (it.role.isNotBlank()) " · ${it.role}" else ""
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_group_member_add)
            .setItems(labels) { _, which -> addMemberUsername(available[which].username) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun addMemberUsername(username: String) {
        if (!canEdit) return
        busy(true)
        executor.execute {
            val result = GroupApi.addMember(this, groupId, username)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is GroupApi.Result.Ok -> {
                        binding.editMemberUsername.setText("")
                        currentGroup = result.value
                        toast(R.string.admin_group_member_added)
                        renderMembers(result.value)
                    }

                    else -> report(result)
                }
            }
        }
    }

    private fun confirmRemove(member: GroupApi.Member) {
        if (!canEdit) return
        AlertDialog.Builder(this)
            .setMessage(
                getString(R.string.admin_group_member_remove) + " " + member.username + "?"
            )
            .setPositiveButton(R.string.admin_delete) { _, _ -> removeMember(member) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun removeMember(member: GroupApi.Member) {
        busy(true)
        executor.execute {
            val result = GroupApi.removeMember(this, groupId, member.username)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is GroupApi.Result.Ok -> {
                        toast(R.string.admin_group_member_removed)
                        currentGroup = result.value
                        renderMembers(result.value)
                    }

                    else -> report(result)
                }
            }
        }
    }

    private fun confirmDelete() {
        if (!canEdit) return
        val name = binding.textGroupName.text.toString()
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.admin_group_delete_confirm, name))
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete() }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete() {
        busy(true)
        executor.execute {
            val result = GroupApi.delete(this, groupId)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                if (result is GroupApi.Result.Ok) {
                    toast(R.string.admin_group_deleted)
                    finish()
                } else {
                    report(result)
                }
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun busy(value: Boolean) {
        saving = value
        binding.buttonGroupSave.isEnabled = !value
        binding.buttonGroupDelete.isEnabled = !value
        binding.buttonMemberAdd.isEnabled = !value
        binding.progressGroupEdit.visibility = if (value) View.VISIBLE else View.GONE
    }

    private fun report(result: GroupApi.Result<*>) {
        when (result) {
            is GroupApi.Result.Unauthorized -> toast(R.string.admin_group_sign_in)
            is GroupApi.Result.Forbidden -> toast(R.string.admin_group_admin_only)
            is GroupApi.Result.Failed -> toastFailed(result)
            is GroupApi.Result.Ok -> Unit
        }
    }

    private fun toastFailed(result: GroupApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        Toast.makeText(
            this, getString(R.string.admin_group_failed, message), Toast.LENGTH_LONG
        ).show()
    }

    private fun toast(stringRes: Int) {
        Toast.makeText(this, stringRes, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    companion object {
        const val EXTRA_GROUP_ID = "group_id"

        fun intent(context: android.content.Context, groupId: Long): Intent =
            Intent(context, AdminGroupEditActivity::class.java)
                .putExtra(EXTRA_GROUP_ID, groupId)
    }
}
