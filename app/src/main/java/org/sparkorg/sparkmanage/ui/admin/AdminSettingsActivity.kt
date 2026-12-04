package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminSettingsApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminSettingsBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Operational settings (`settings.manage`): one editable card per key.
 *
 * The response carries values but not field metadata, so the form layout lives
 * here, mirroring `App\Settings::fields()`. `oauth` and multi-entry `ntfy`
 * shapes are read-only notes: the panel's entry editors rebuild whole lists and
 * the flat API cannot express that safely.
 */
class AdminSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminSettingsBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private enum class FieldType { TEXT, INT, SECRET, BOOL, ENUM }

    private enum class TestKind { SMTP, NTFY }

    private data class FieldSpec(
        val name: String,
        val labelRes: Int,
        val type: FieldType,
        val options: List<String> = emptyList(),
        val defaultBool: Boolean = false
    )

    private data class SectionSpec(
        val key: String,
        val titleRes: Int,
        val fields: List<FieldSpec>,
        val test: TestKind? = null
    )

    /** Mirrors `Settings::fields()` for the keys this screen can edit. */
    private val sections = listOf(
        SectionSpec(
            "site", R.string.settings_page_section_site,
            listOf(FieldSpec("url", R.string.settings_page_f_site_url, FieldType.TEXT))
        ),
        SectionSpec(
            "smtp", R.string.settings_page_section_smtp,
            listOf(
                FieldSpec("host", R.string.settings_page_f_smtp_host, FieldType.TEXT),
                FieldSpec("port", R.string.settings_page_f_smtp_port, FieldType.INT),
                FieldSpec(
                    "encryption", R.string.settings_page_f_smtp_encryption,
                    FieldType.ENUM, listOf("none", "tls", "ssl")
                ),
                FieldSpec("username", R.string.settings_page_f_smtp_username, FieldType.TEXT),
                FieldSpec("password", R.string.settings_page_f_smtp_password, FieldType.SECRET),
                FieldSpec("from", R.string.settings_page_f_smtp_from, FieldType.TEXT),
                FieldSpec(
                    "verify_peer", R.string.settings_page_f_smtp_verify_peer,
                    FieldType.BOOL, defaultBool = true
                ),
                FieldSpec("helo", R.string.settings_page_f_smtp_helo, FieldType.TEXT)
            ),
            TestKind.SMTP
        ),
        SectionSpec(
            "ntfy", R.string.settings_page_section_ntfy,
            listOf(
                FieldSpec("server", R.string.settings_page_f_ntfy_server, FieldType.TEXT),
                FieldSpec("topic", R.string.settings_page_f_ntfy_topic, FieldType.TEXT),
                FieldSpec("token", R.string.settings_page_f_ntfy_token, FieldType.SECRET),
                FieldSpec("click", R.string.settings_page_f_ntfy_click, FieldType.TEXT),
                FieldSpec("timeout", R.string.settings_page_f_ntfy_timeout, FieldType.TEXT)
            ),
            TestKind.NTFY
        ),
        SectionSpec(
            "registration", R.string.settings_page_section_registration,
            listOf(
                FieldSpec(
                    "enabled", R.string.settings_page_f_registration_enabled,
                    FieldType.BOOL, defaultBool = true
                ),
                FieldSpec(
                    "require_email_verification",
                    R.string.settings_page_f_registration_require_email_verification,
                    FieldType.BOOL, defaultBool = true
                )
            )
        ),
        SectionSpec(
            "experimental", R.string.settings_page_section_experimental,
            listOf(
                FieldSpec(
                    "force_http", R.string.settings_page_f_experimental_force_http,
                    FieldType.BOOL
                )
            )
        ),
        SectionSpec(
            "legacy", R.string.settings_page_section_legacy,
            listOf(
                FieldSpec(
                    "instance_url", R.string.settings_page_f_legacy_instance_url,
                    FieldType.TEXT
                )
            )
        ),
        SectionSpec(
            "errors", R.string.settings_page_section_errors,
            listOf(
                FieldSpec("sql", R.string.settings_page_f_errors_sql, FieldType.TEXT),
                FieldSpec("404", R.string.settings_page_f_errors_404, FieldType.TEXT),
                FieldSpec("403", R.string.settings_page_f_errors_403, FieldType.TEXT),
                FieldSpec("405", R.string.settings_page_f_errors_405, FieldType.TEXT),
                FieldSpec("419", R.string.settings_page_f_errors_419, FieldType.TEXT),
                FieldSpec("500", R.string.settings_page_f_errors_500, FieldType.TEXT)
            )
        )
    )

    private val textFields = HashMap<String, EditText>()
    private val boolFields = HashMap<String, SwitchCompat>()
    private val enumFields = HashMap<String, Spinner>()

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
        val retry = Button(this).apply {
            setText(R.string.settings_page_retry)
            setOnClickListener { load() }
        }
        binding.containerSettings.addView(retry)
    }

    private fun render(snapshot: AdminSettingsApi.Snapshot) {
        binding.containerSettings.removeAllViews()
        textFields.clear()
        boolFields.clear()
        enumFields.clear()

        if (snapshot.degraded) {
            binding.containerSettings.addView(messageView(getString(R.string.settings_page_degraded)))
        }

        for (spec in sections) {
            val entry = snapshot.settings[spec.key]
                ?: AdminSettingsApi.Entry(null, false, "")
            addSection(spec, entry)
        }

        binding.containerSettings.addView(messageView(getString(R.string.settings_page_oauth_note)))
    }

    private fun addSection(spec: SectionSpec, entry: AdminSettingsApi.Entry) {
        val card = MaterialCardView(this).apply {
            setRadius(dp(12).toFloat())
            setCardElevation(dp(1).toFloat())
            setUseCompatPadding(true)
            setContentPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(inner)

        inner.addView(
            TextView(this).apply {
                setText(spec.titleRes)
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
        )

        val entryList = entry.value?.optJSONArray("entries")
        val hasEntries = spec.key == "ntfy" && entryList != null && entryList.length() > 0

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
            TextView(this).apply {
                text = status.joinToString(" · ")
                textSize = 12f
                setTextColor(context.getColor(android.R.color.darker_gray))
                setPadding(0, dp(2), 0, dp(6))
            }
        )

        if (hasEntries) {
            inner.addView(messageView(getString(R.string.settings_page_entries_note)))
            binding.containerSettings.addView(card)
            return
        }

        for (field in spec.fields) {
            addField(inner, spec, field, entry)
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        actions.addView(
            MaterialButton(this).apply {
                setText(R.string.settings_page_save)
                setOnClickListener { saveSection(spec) }
            }
        )
        actions.addView(
            Button(this).apply {
                setText(R.string.settings_page_reset)
                setOnClickListener { confirmReset(spec) }
            }
        )
        spec.test?.let { test ->
            actions.addView(
                Button(this).apply {
                    setText(R.string.settings_page_test)
                    setOnClickListener { runTest(test) }
                }
            )
        }
        inner.addView(actions)

        binding.containerSettings.addView(card)
    }

    private fun addField(
        parent: LinearLayout,
        spec: SectionSpec,
        field: FieldSpec,
        entry: AdminSettingsApi.Entry
    ) {
        val id = keyOf(spec.key, field.name)
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }

        if (field.type == FieldType.BOOL) {
            val toggle = SwitchCompat(this).apply {
                setText(field.labelRes)
                isChecked = readBool(entry, field.name, field.defaultBool)
            }
            boolFields[id] = toggle
            block.addView(toggle)
        } else {
            block.addView(
                TextView(this).apply {
                    setText(field.labelRes)
                    textSize = 13f
                }
            )
        }

        when (field.type) {
            FieldType.ENUM -> {
                val spinner = Spinner(this)
                val adapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_dropdown_item,
                    field.options
                )
                spinner.adapter = adapter
                val current = readText(entry, field.name)
                val index = field.options.indexOf(current)
                if (index >= 0) spinner.setSelection(index)
                enumFields[id] = spinner
                block.addView(spinner)
            }

            FieldType.TEXT, FieldType.INT, FieldType.SECRET -> {
                val edit = EditText(this).apply {
                    setSingleLine(true)
                    setText(readText(entry, field.name))
                    inputType = when (field.type) {
                        FieldType.INT -> InputType.TYPE_CLASS_NUMBER
                        FieldType.SECRET -> InputType.TYPE_CLASS_TEXT or
                            InputType.TYPE_TEXT_VARIATION_PASSWORD
                        else -> InputType.TYPE_CLASS_TEXT
                    }
                    if (field.type == FieldType.SECRET) {
                        hint = getString(R.string.settings_page_secret_keep)
                    }
                }
                textFields[id] = edit
                block.addView(edit)
            }

            FieldType.BOOL -> Unit
        }

        parent.addView(block)
    }

    private fun saveSection(spec: SectionSpec) {
        val fields = LinkedHashMap<String, Any>()
        for (field in spec.fields) {
            val id = keyOf(spec.key, field.name)
            fields["f_${field.name}"] = when (field.type) {
                FieldType.BOOL -> boolFields[id]?.isChecked ?: false
                FieldType.ENUM -> {
                    val position = enumFields[id]?.selectedItemPosition ?: 0
                    field.options.getOrElse(position) { "" }
                }

                else -> textFields[id]?.text?.toString()?.trim().orEmpty()
            }
        }

        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = AdminSettingsApi.save(applicationContext, spec.key, fields)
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

    private fun confirmReset(spec: SectionSpec) {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_page_reset_title)
            .setMessage(R.string.settings_page_reset_message)
            .setPositiveButton(R.string.admin_delete) { _, _ -> reset(spec) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun reset(spec: SectionSpec) {
        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = AdminSettingsApi.forget(applicationContext, spec.key)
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

    private fun runTest(kind: TestKind) {
        binding.progressSettings.visibility = View.VISIBLE
        executor.execute {
            val result = when (kind) {
                TestKind.SMTP -> AdminSettingsApi.smtpTest(applicationContext, "")
                TestKind.NTFY -> AdminSettingsApi.ntfyTest(applicationContext)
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

    private fun toastFailed(template: Int, failure: AdminSettingsApi.Result.Failed) {
        val message = failure.message?.takeIf { it.isNotBlank() }
            ?: if (failure.status == HttpURLConnection.HTTP_FORBIDDEN) {
                getString(R.string.admin_no_permission)
            } else {
                getString(R.string.admin_group_network_error)
            }
        Toast.makeText(this, getString(template, message), Toast.LENGTH_LONG).show()
    }

    private fun messageView(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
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
        return value.optBoolean(name, fallback)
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
