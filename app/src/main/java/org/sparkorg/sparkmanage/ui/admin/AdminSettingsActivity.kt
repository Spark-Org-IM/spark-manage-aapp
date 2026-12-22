package org.sparkorg.sparkmanage.ui.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import org.json.JSONArray
import org.json.JSONObject
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminSettingsApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminSettingsBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Operational settings driven by the server's `meta`/`keys` payload.
 *
 * Every visible key renders from `Settings::fields(key)` (label, type, enum
 * options, help, severity, `role=need`, min/max); `canManage=false` sections
 * are read-only. `ntfy` and `oauth` are row editors posting `f_p{i}_*`
 * fields, matching the web panel's rebuild-on-save semantics.
 */
class AdminSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminSettingsBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val textFields = LinkedHashMap<String, EditText>()
    private val boolFields = LinkedHashMap<String, SwitchCompat>()
    private val enumFields = LinkedHashMap<String, Spinner>()
    private val entryRows = LinkedHashMap<String, MutableList<DynamicRow>>()

    private var metas: Map<String, AdminSettingsApi.Meta> = emptyMap()
    private var oauthRedirect = ""
    private var siteUrl = ""

    private class DynamicRow(val kind: String, var id: String) {
        val texts = LinkedHashMap<String, EditText>()
        var enabled: SwitchCompat? = null
        val levels = LinkedHashMap<String, CheckBox>()
        lateinit var container: LinearLayout
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarSettingsAdmin.setNavigationOnClickListener { finish() }
        load()
    }

    private fun load() {
        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = AdminSettingsApi.load(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressSettings.visibility = View.GONE
                when (result) {
                    is AdminSettingsApi.Result.Ok -> render(result.value)

                    is AdminSettingsApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminSettingsApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminSettingsApi.Result.Failed -> showLoadError(result)
                }
            }
        }
    }

    private fun showLoadError(failure: AdminSettingsApi.Result.Failed) {
        binding.containerSettings.removeAllViews()
        val message = failure.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        binding.containerSettings.addView(
            messageView(getString(R.string.settings_page_load_failed, message))
        )
        val retry = SparkUi.button(this, SparkUi.ButtonStyle.OUTLINED).apply {
            setText(R.string.settings_page_retry)
            setOnClickListener { load() }
        }
        binding.containerSettings.addView(retry, SparkUi.formParams(this, 12))
    }

    /* ── rendering ────────────────────────────────────────────────────── */

    private fun render(snapshot: AdminSettingsApi.Snapshot) {
        binding.containerSettings.removeAllViews()
        textFields.clear()
        boolFields.clear()
        enumFields.clear()
        entryRows.clear()
        metas = snapshot.meta
        siteUrl = snapshot.settings["site"]?.value?.optString("url").orEmpty().trimEnd('/')

        if (snapshot.degraded) {
            binding.containerSettings.addView(messageView(getString(R.string.settings_page_degraded)))
        }

        for (key in snapshot.keys) {
            val meta = snapshot.meta[key] ?: continue
            val entry = snapshot.settings[key]
                ?: AdminSettingsApi.Entry(null, false, "")
            when (key) {
                "ntfy", "oauth" -> renderEntriesSection(key, meta, entry)
                else -> renderRegularSection(key, meta, entry)
            }
        }
    }

    private fun newCard(key: String, meta: AdminSettingsApi.Meta): Pair<LinearLayout, LinearLayout> {
        val card = SparkUi.card(this).apply {
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(inner)
        inner.addView(SparkUi.cardTitle(this, sectionTitle(key, meta.label)))
        binding.containerSettings.addView(card)
        return Pair(card, inner)
    }

    private fun addStatus(inner: LinearLayout, meta: AdminSettingsApi.Meta, entry: AdminSettingsApi.Entry) {
        val status = ArrayList<String>()
        status.add(
            getString(
                if (entry.configured) R.string.settings_page_configured
                else R.string.settings_page_not_configured
            )
        )
        if (entry.source.isNotBlank()) {
            status.add(getString(R.string.settings_page_source, entry.source))
        }
        inner.addView(
            SparkUi.meta(this, status.joinToString(" · ")).apply {
                setPadding(0, dp(2), 0, dp(8))
            }
        )
        if (!meta.canManage) {
            inner.addView(messageView(getString(R.string.settings_page_readonly)))
        }
    }

    private fun renderRegularSection(
        key: String,
        meta: AdminSettingsApi.Meta,
        entry: AdminSettingsApi.Entry
    ) {
        val (_, inner) = newCard(key, meta)
        addStatus(inner, meta, entry)

        val fields = meta.fields.filter { it.name != "redirect_uri" || key != "oauth" }
        if (fields.isEmpty()) {
            inner.addView(messageView(getString(R.string.settings_page_no_fields)))
            return
        }
        val must = fields.filter { it.role == "need" }
        val normal = fields.filter { it.role != "need" }
        for (field in normal) addRegularField(inner, key, field, entry, meta.canManage)
        if (must.isNotEmpty()) {
            inner.addView(
                SparkUi.formLabel(this, getString(R.string.settings_page_need_title)).apply {
                    setPadding(0, dp(10), 0, dp(2))
                }
            )
            for (field in must) addRegularField(inner, key, field, entry, meta.canManage)
        }
        addActions(inner, key, meta, entry, testKind = if (key == "smtp") "smtp" else null)
    }

    private fun addRegularField(
        parent: LinearLayout,
        key: String,
        field: AdminSettingsApi.FieldMeta,
        entry: AdminSettingsApi.Entry,
        canManage: Boolean
    ) {
        val id = keyOf(key, field.name)
        val label = fieldLabel(key, field.name, field.label)
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }

        if (field.severity.isNotBlank()) {
            val severity = getString(
                when (field.severity.lowercase()) {
                    "danger" -> R.string.settings_page_severity_danger
                    "warning" -> R.string.settings_page_severity_warning
                    else -> R.string.settings_page_severity_warning
                }
            )
            val help = SparkUi.meta(this, "[$severity] ${field.help}")
            help.setTextColor(
                getColor(
                    if (field.severity.equals("danger", true)) R.color.notice_danger
                    else R.color.notice_warn
                )
            )
            block.addView(help)
        } else if (field.help.isNotBlank()) {
            block.addView(SparkUi.meta(this, field.help).apply {
                setPadding(0, 0, 0, dp(2))
            })
        }

        val type = field.type.lowercase()
        if (type == "bool") {
            val toggle = SwitchCompat(this).apply {
                text = label
                isChecked = readBool(entry, field.name, field.defaultBool)
                isEnabled = canManage
            }
            boolFields[id] = toggle
            block.addView(toggle)
        } else {
            block.addView(SparkUi.fieldLabel(this, label))
            when (type) {
                "enum" -> {
                    val spinner = SparkUi.spinner(this)
                    spinner.adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_dropdown_item,
                        field.options
                    )
                    val current = readText(entry, field.name)
                        .ifBlank { field.defaultValue }
                    val index = field.options.indexOf(current)
                    if (index >= 0) spinner.setSelection(index)
                    spinner.isEnabled = canManage
                    enumFields[id] = spinner
                    block.addView(spinner)
                }

                "array" -> {
                    // Generic arrays are not used outside ntfy/oauth; keep the
                    // raw value read-only rather than sending an invalid shape.
                    block.addView(messageView(readText(entry, field.name)))
                }

                else -> {
                    val initial = readText(entry, field.name).ifBlank {
                        if (type == "int" || type == "float") field.defaultValue else ""
                    }
                    val edit = SparkUi.input(this).apply {
                        setText(initial)
                        isEnabled = canManage
                        inputType = when (type) {
                            "int" -> InputType.TYPE_CLASS_NUMBER or
                                InputType.TYPE_NUMBER_FLAG_SIGNED
                            "float" -> InputType.TYPE_CLASS_NUMBER or
                                InputType.TYPE_NUMBER_FLAG_DECIMAL or
                                InputType.TYPE_NUMBER_FLAG_SIGNED
                            "secret" -> InputType.TYPE_CLASS_TEXT or
                                InputType.TYPE_TEXT_VARIATION_PASSWORD
                            "textarea" -> InputType.TYPE_CLASS_TEXT or
                                InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            else -> InputType.TYPE_CLASS_TEXT
                        }
                        if (type == "textarea") {
                            setSingleLine(false)
                            minLines = 3
                            maxLines = 12
                            gravity = android.view.Gravity.TOP or android.view.Gravity.START
                        }
                        if (type == "secret" || field.secret) {
                            hint = getString(R.string.settings_page_secret_keep)
                        }
                    }
                    textFields[id] = edit
                    block.addView(edit)
                }
            }
        }
        parent.addView(block)
    }

    private fun addActions(
        inner: LinearLayout,
        key: String,
        meta: AdminSettingsApi.Meta,
        entry: AdminSettingsApi.Entry,
        testKind: String?
    ) {
        if (!meta.canManage) return
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        actions.addView(
            SparkUi.button(this).apply {
                setText(R.string.settings_page_save)
                setOnClickListener { saveSection(key) }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        )
        actions.addView(
            SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                setText(R.string.settings_page_reset)
                setOnClickListener { confirmReset(key) }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(4) }
        )
        if (testKind == "smtp") {
            actions.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                    setText(R.string.settings_page_test)
                    setOnClickListener { runTest("smtp", "") }
                }
            )
        }
        inner.addView(actions)
    }

    /* ── ntfy / oauth row editors ─────────────────────────────────────── */

    private fun renderEntriesSection(
        key: String,
        meta: AdminSettingsApi.Meta,
        entry: AdminSettingsApi.Entry
    ) {
        val (_, inner) = newCard(key, meta)
        addStatus(inner, meta, entry)
        if (key == "oauth") oauthRedirect = entry.value?.optString("redirect_uri").orEmpty()
        inner.addView(
            messageView(
                getString(
                    if (key == "ntfy") R.string.settings_page_ntfy_entries_intro
                    else R.string.settings_page_oauth_entries_intro
                )
            )
        )
        val rowsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        inner.addView(rowsContainer)
        val rows = ArrayList<DynamicRow>()
        entryRows[key] = rows

        val entries = entry.value?.optJSONArray("entries")
        if (entries != null && entries.length() > 0) {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                val row = if (key == "ntfy") {
                    buildNtfyRow(item, meta.canManage, entry, i)
                } else {
                    buildOauthRow(item, meta.canManage, entry, i)
                }
                rows.add(row)
                rowsContainer.addView(row.container)
            }
        } else {
            val row = if (key == "ntfy") {
                buildNtfyRow(null, meta.canManage, entry, 0)
            } else {
                buildOauthRow(null, meta.canManage, entry, 0)
            }
            rows.add(row)
            rowsContainer.addView(row.container)
        }

        if (meta.canManage) {
            val add = SparkUi.button(this, SparkUi.ButtonStyle.OUTLINED).apply {
                setText(
                    if (key == "ntfy") R.string.settings_page_ntfy_add
                    else R.string.settings_page_oauth_add
                )
                setOnClickListener {
                    val item = rows.size
                    val row = if (key == "ntfy") {
                        buildNtfyRow(null, meta.canManage, entry, item)
                    } else {
                        buildOauthRow(null, meta.canManage, entry, item)
                    }
                    rows.add(row)
                    rowsContainer.addView(row.container)
                }
            }
            inner.addView(add, SparkUi.formParams(this, 4))
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        if (meta.canManage) {
            actions.addView(
                SparkUi.button(this).apply {
                    setText(R.string.settings_page_save)
                    setOnClickListener { saveSection(key) }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            )
            actions.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                    setText(R.string.settings_page_reset)
                    setOnClickListener { confirmReset(key) }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
            )
            if (key == "ntfy") {
                actions.addView(
                    SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                        setText(R.string.settings_page_test)
                        setOnClickListener { runTest("ntfy", "") }
                    }
                )
            }
        }
        if (actions.childCount > 0) inner.addView(actions)
    }

    private fun rowLabel(text: String, id: String): String =
        if (id.isBlank()) getString(R.string.settings_page_entry_id_new)
        else getString(R.string.settings_page_entry_id, id)

    private fun buildNtfyRow(
        item: JSONObject?,
        canManage: Boolean,
        entry: AdminSettingsApi.Entry,
        position: Int
    ): DynamicRow {
        val row = DynamicRow("ntfy", item?.optString("id").orEmpty())
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            background = getDrawable(R.drawable.bg_spark_input)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        row.container = container
        container.addView(SparkUi.meta(this, rowLabel("", row.id)))

        row.addField(this, "label", R.string.settings_page_entry_name,
            item?.optString("label").orEmpty(), canManage)
        row.enabled = SwitchCompat(this).apply {
            text = getString(R.string.settings_page_entry_enabled)
            isChecked = item?.optBoolean("enabled", true) ?: true
            isEnabled = canManage
        }
        container.addView(row.enabled)
        row.addField(this, "server", R.string.settings_page_entry_server,
            item?.optString("server").orEmpty(), canManage)
        row.addField(this, "topic", R.string.settings_page_entry_topic,
            item?.optString("topic").orEmpty(), canManage)
        val hasToken = entry.secrets["p${position}_token"] == true
        row.addField(this, "token", R.string.settings_page_entry_token, "", canManage, secret = true,
            secretConfigured = hasToken)
        row.addField(this, "click", R.string.settings_page_entry_click,
            item?.optString("click").orEmpty(), canManage)
        row.addField(this, "timeout", R.string.settings_page_entry_timeout,
            item?.optString("timeout")?.takeIf { it.isNotBlank() } ?: "3.0", canManage, numeric = true)

        container.addView(SparkUi.fieldLabel(this, getString(R.string.settings_page_entry_levels)))
        val selected = ArrayList<String>()
        item?.optJSONArray("levels")?.let { array ->
            for (i in 0 until array.length()) {
                val value = array.optString(i)
                if (value.isNotBlank()) selected.add(value)
            }
        }
        val defaultsAll = item == null || selected.isEmpty()
        val levelBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((level, labelRes) in listOf(
            "error" to R.string.settings_page_level_error,
            "warn" to R.string.settings_page_level_warn,
            "info" to R.string.settings_page_level_info
        )) {
            val check = CheckBox(this).apply {
                text = getString(labelRes)
                isChecked = if (defaultsAll) true else selected.contains(level)
                isEnabled = canManage
            }
            row.levels[level] = check
            levelBox.addView(check)
        }
        container.addView(levelBox)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        if (canManage) {
            if (row.id.isNotBlank()) {
                buttons.addView(
                    SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                        setText(R.string.settings_page_entry_test)
                        setOnClickListener { runTest("ntfy", row.id) }
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(4) }
                )
            }
            buttons.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                    setText(R.string.settings_page_entry_delete)
                    setOnClickListener { removeRow("ntfy", row) }
                }
            )
        }
        if (buttons.childCount > 0) container.addView(buttons)
        return row
    }

    private fun buildOauthRow(
        item: JSONObject?,
        canManage: Boolean,
        entry: AdminSettingsApi.Entry,
        position: Int
    ): DynamicRow {
        val row = DynamicRow("oauth", item?.optString("id").orEmpty())
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            background = getDrawable(R.drawable.bg_spark_input)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        row.container = container
        container.addView(
            SparkUi.meta(
                this,
                if (row.id.isBlank()) rowLabel("", "") else rowLabel("", row.id)
            )
        )

        row.addField(this, "label", R.string.settings_page_entry_label,
            item?.optString("label").orEmpty(), canManage)
        row.addField(this, "client_id", R.string.settings_page_entry_client_id,
            item?.optString("client_id").orEmpty(), canManage)
        val hasSecret = entry.secrets["p${position}_client_secret"] == true
        row.addField(this, "client_secret", R.string.settings_page_entry_client_secret, "",
            canManage, secret = true, secretConfigured = hasSecret)
        row.addField(this, "scope", R.string.settings_page_entry_scope,
            item?.optString("scope").orEmpty(), canManage)
        row.addField(this, "authorize", R.string.settings_page_entry_authorize,
            item?.optString("authorize").orEmpty(), canManage)
        row.addField(this, "token", R.string.settings_page_entry_token_endpoint,
            item?.optString("token").orEmpty(), canManage)
        row.addField(this, "userinfo", R.string.settings_page_entry_userinfo,
            item?.optString("userinfo").orEmpty(), canManage)
        row.addField(this, "sudo_points", R.string.settings_page_entry_sudo_points,
            item?.optString("sudo_points").orEmpty(), canManage, numeric = true)

        val callback = if (row.id.isNotBlank() && siteUrl.isNotBlank()) {
            "$siteUrl/oauth/callback/${row.id}"
        } else {
            ""
        }
        val callbackLabel = if (callback.isNotBlank()) {
            getString(R.string.settings_page_entry_callback, callback)
        } else {
            getString(R.string.settings_page_entry_callback_pending)
        }
        val callbackText = SparkUi.meta(this, callbackLabel).apply {
            setTextIsSelectable(true)
            setPadding(0, dp(4), 0, 0)
        }
        container.addView(callbackText)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        if (callback.isNotBlank()) {
            buttons.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                    setText(R.string.settings_page_copy)
                    setOnClickListener { copyToClipboard(callback) }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
            )
        }
        if (canManage) {
            buttons.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
                    setText(R.string.settings_page_entry_delete)
                    setOnClickListener { removeRow("oauth", row) }
                }
            )
        }
        if (buttons.childCount > 0) container.addView(buttons)
        return row
    }

    private fun DynamicRow.addField(
        activity: AdminSettingsActivity,
        name: String,
        labelRes: Int,
        value: String,
        canManage: Boolean,
        secret: Boolean = false,
        secretConfigured: Boolean = false,
        numeric: Boolean = false
    ) {
        container.addView(
            SparkUi.fieldLabel(activity, activity.getString(labelRes)).apply {
                setPadding(0, SparkUi.dp(activity, 4), 0, 0)
            }
        )
        val edit = SparkUi.input(activity).apply {
            setText(value)
            isEnabled = canManage
            inputType = when {
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                numeric -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (secret) {
                hint = if (secretConfigured) {
                    activity.getString(R.string.settings_page_secret_keep) + " · ✓"
                } else {
                    activity.getString(R.string.settings_page_secret_keep)
                }
            }
        }
        texts[name] = edit
        container.addView(edit)
    }

    private fun removeRow(kind: String, row: DynamicRow) {
        val rows = entryRows[kind] ?: return
        rows.remove(row)
        row.container.parent?.let {
            (row.container.parent as? ViewGroup)?.removeView(row.container)
        }
    }

    /* ── saving ───────────────────────────────────────────────────────── */

    private fun saveSection(key: String) {
        val meta = metas[key] ?: return
        val fields = LinkedHashMap<String, Any>()
        when (key) {
            "ntfy" -> {
                fields["f_ntfy_entries"] = 1
                val rows = entryRows[key].orEmpty()
                rows.forEachIndexed { i, row ->
                    fields["f_p${i}_id"] = row.id
                    fields["f_p${i}_label"] = row.texts["label"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_enabled"] = row.enabled?.isChecked ?: true
                    fields["f_p${i}_server"] = row.texts["server"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_topic"] = row.texts["topic"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_token"] = row.texts["token"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_click"] = row.texts["click"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_timeout"] = row.texts["timeout"]?.text?.toString()?.trim().orEmpty()
                    fields["f_p${i}_levels"] = JSONArray(
                        row.levels.filterValues { it.isChecked }.keys.toList()
                    )
                }
            }

            "oauth" -> {
                fields["f_oauth_entries"] = 1
                fields["f_redirect_uri"] = oauthRedirect
                val rows = entryRows[key].orEmpty()
                val names = listOf(
                    "label", "client_id", "client_secret", "scope",
                    "authorize", "token", "userinfo", "sudo_points"
                )
                rows.forEachIndexed { i, row ->
                    fields["f_p${i}_id"] = row.id
                    for (name in names) {
                        fields["f_p${i}_$name"] =
                            row.texts[name]?.text?.toString()?.trim().orEmpty()
                    }
                }
            }

            else -> {
                for (field in meta.fields) {
                    val id = keyOf(key, field.name)
                    val type = field.type.lowercase()
                    when (type) {
                        "bool" -> {
                            fields["f_${field.name}"] = boolFields[id]?.isChecked ?: false
                        }

                        "enum" -> {
                            val position = enumFields[id]?.selectedItemPosition ?: 0
                            fields["f_${field.name}"] =
                                field.options.getOrElse(position) { "" }
                        }

                        "array" -> Unit

                        "int", "float" -> {
                            val value = textFields[id]?.text?.toString()?.trim().orEmpty()
                            if (!validateNumber(field, value, textFields[id])) return
                            fields["f_${field.name}"] = value
                        }

                        else -> {
                            val value = textFields[id]?.text?.toString()?.trim().orEmpty()
                            fields["f_${field.name}"] = value
                        }
                    }
                }
            }
        }

        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = AdminSettingsApi.save(applicationContext, key, fields)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressSettings.visibility = View.GONE
                when (result) {
                    is AdminSettingsApi.Result.Ok -> {
                        toast(R.string.settings_page_saved)
                        load()
                    }

                    is AdminSettingsApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminSettingsApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminSettingsApi.Result.Failed -> toastFailed(
                        R.string.settings_page_save_failed,
                        result
                    )
                }
            }
        }
    }

    private fun validateNumber(
        field: AdminSettingsApi.FieldMeta,
        value: String,
        edit: EditText?
    ): Boolean {
        if (value.isBlank()) return true
        val number = value.toDoubleOrNull()
        if (number == null) {
            edit?.error = getString(R.string.settings_page_field_invalid, field.label)
            return false
        }
        if (field.type.equals("int", true) && number != number.toLong().toDouble()) {
            edit?.error = getString(R.string.settings_page_field_invalid, field.label)
            return false
        }
        field.min?.let {
            if (number < it) {
                edit?.error = getString(R.string.settings_page_field_invalid, field.label)
                return false
            }
        }
        field.max?.let {
            if (number > it) {
                edit?.error = getString(R.string.settings_page_field_invalid, field.label)
                return false
            }
        }
        return true
    }

    private fun confirmReset(key: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_page_reset_title)
            .setMessage(R.string.settings_page_reset_message)
            .setPositiveButton(R.string.admin_delete) { _, _ -> reset(key) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun reset(key: String) {
        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = AdminSettingsApi.forget(applicationContext, key)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressSettings.visibility = View.GONE
                when (result) {
                    is AdminSettingsApi.Result.Ok -> {
                        toast(R.string.settings_page_reset_done)
                        load()
                    }

                    is AdminSettingsApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminSettingsApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminSettingsApi.Result.Failed -> toastFailed(
                        R.string.settings_page_save_failed,
                        result
                    )
                }
            }
        }
    }

    private fun runTest(kind: String, entry: String) {
        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = when (kind) {
                "smtp" -> AdminSettingsApi.smtpTest(applicationContext, "")
                else -> AdminSettingsApi.ntfyTest(applicationContext, entry)
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressSettings.visibility = View.GONE
                when (result) {
                    is AdminSettingsApi.Result.Ok -> Toast.makeText(
                        this,
                        getString(
                            R.string.settings_page_test_sent,
                            result.value.ifBlank { getString(R.string.settings_page_saved) }
                        ),
                        Toast.LENGTH_LONG
                    ).show()

                    is AdminSettingsApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminSettingsApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminSettingsApi.Result.Failed -> toastFailed(
                        R.string.settings_page_test_failed,
                        result
                    )
                }
            }
        }
    }

    /* ── labels / reading ─────────────────────────────────────────────── */

    private fun sectionTitle(key: String, fallback: String): String {
        val res = when (key) {
            "site" -> R.string.settings_page_section_site
            "sudo" -> R.string.settings_page_section_sudo
            "links" -> R.string.settings_page_section_links
            "errors" -> R.string.settings_page_section_errors
            "smtp" -> R.string.settings_page_section_smtp
            "ntfy" -> R.string.settings_page_section_ntfy
            "oauth" -> R.string.settings_page_section_oauth
            "registration" -> R.string.settings_page_section_registration
            "webhooks" -> R.string.settings_page_section_webhooks
            "experimental" -> R.string.settings_page_section_experimental
            "legacy" -> R.string.settings_page_section_legacy
            else -> 0
        }
        return if (res == 0) fallback else getString(res)
    }

    private fun fieldLabel(key: String, name: String, fallback: String): String {
        val res = when (key) {
            "site" -> when (name) {
                "url" -> R.string.settings_page_f_site_url
                else -> 0
            }
            "sudo" -> when (name) {
                "password" -> R.string.settings_page_f_sudo_password
                "totp" -> R.string.settings_page_f_sudo_totp
                "email" -> R.string.settings_page_f_sudo_email
                "passkey" -> R.string.settings_page_f_sudo_passkey
                "app" -> R.string.settings_page_f_sudo_app
                "gpg" -> R.string.settings_page_f_sudo_gpg
                "oauth" -> R.string.settings_page_f_sudo_oauth
                "need_no2fa" -> R.string.settings_page_f_sudo_need_no2fa
                "need_2fa" -> R.string.settings_page_f_sudo_need_2fa
                "need_policy" -> R.string.settings_page_f_sudo_need_policy
                else -> 0
            }
            "links" -> when (name) {
                "status_url" -> R.string.settings_page_f_links_status_url
                "extra" -> R.string.settings_page_f_links_extra
                else -> 0
            }
            "smtp" -> when (name) {
                "host" -> R.string.settings_page_f_smtp_host
                "port" -> R.string.settings_page_f_smtp_port
                "encryption" -> R.string.settings_page_f_smtp_encryption
                "username" -> R.string.settings_page_f_smtp_username
                "password" -> R.string.settings_page_f_smtp_password
                "from" -> R.string.settings_page_f_smtp_from
                "verify_peer" -> R.string.settings_page_f_smtp_verify_peer
                "helo" -> R.string.settings_page_f_smtp_helo
                else -> 0
            }
            "registration" -> when (name) {
                "enabled" -> R.string.settings_page_f_registration_enabled
                "require_email_verification" ->
                    R.string.settings_page_f_registration_require_email_verification
                else -> 0
            }
            "webhooks" -> when (name) {
                "admin_allow_private" -> R.string.settings_page_f_webhooks_admin_allow_private
                "user_allow_hosts" -> R.string.settings_page_f_webhooks_user_allow_hosts
                else -> 0
            }
            "experimental" -> when (name) {
                "force_http" -> R.string.settings_page_f_experimental_force_http
                else -> 0
            }
            "legacy" -> when (name) {
                "instance_url" -> R.string.settings_page_f_legacy_instance_url
                else -> 0
            }
            "errors" -> when (name) {
                "sql" -> R.string.settings_page_f_errors_sql
                "404" -> R.string.settings_page_f_errors_404
                "403" -> R.string.settings_page_f_errors_403
                "405" -> R.string.settings_page_f_errors_405
                "419" -> R.string.settings_page_f_errors_419
                "500" -> R.string.settings_page_f_errors_500
                else -> 0
            }
            "ntfy" -> when (name) {
                "server" -> R.string.settings_page_f_ntfy_server
                "topic" -> R.string.settings_page_f_ntfy_topic
                "token" -> R.string.settings_page_f_ntfy_token
                "click" -> R.string.settings_page_f_ntfy_click
                "timeout" -> R.string.settings_page_f_ntfy_timeout
                else -> 0
            }
            "oauth" -> when (name) {
                "redirect_uri" -> R.string.settings_page_f_oauth_redirect_uri
                else -> 0
            }
            else -> 0
        }
        return if (res != 0) getString(res) else fallback
    }

    private fun toastFailed(template: Int, failure: AdminSettingsApi.Result.Failed) {
        val message = failure.message?.takeIf { it.isNotBlank() }
            ?: if (failure.status == HttpURLConnection.HTTP_FORBIDDEN) {
                getString(R.string.admin_no_permission)
            } else {
                getString(R.string.admin_group_network_error)
            }
        Toast.makeText(this, getString(template, message), Toast.LENGTH_LONG).show()
    }

    private fun messageView(text: String): TextView = SparkUi.body(this, text).apply {
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun readText(entry: AdminSettingsApi.Entry, name: String): String {
        val value = entry.value ?: return ""
        if (!value.has(name) || value.isNull(name)) return ""
        return when (val raw = value.opt(name)) {
            is String -> raw
            is Number, is Boolean -> raw.toString()
            else -> ""
        }
    }

    private fun readBool(
        entry: AdminSettingsApi.Entry,
        name: String,
        fallback: Boolean
    ): Boolean {
        val value = entry.value ?: return fallback
        if (!value.has(name) || value.isNull(name)) return fallback
        return when (val raw = value.opt(name)) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> when (raw.trim().lowercase()) {
                "1", "true", "yes", "on" -> true
                "0", "false", "no", "off" -> false
                else -> fallback
            }
            else -> fallback
        }
    }

    private fun copyToClipboard(value: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.settings_page_entry_callback, ""), value)
        )
        toast(R.string.settings_page_copied)
    }

    private fun keyOf(key: String, field: String): String = "$key/$field"

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(res: Int) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
