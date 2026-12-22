package org.sparkorg.sparkmanage.ui.admin

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONArray
import org.json.JSONObject
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminApi
import org.sparkorg.sparkmanage.data.AdminRawResult
import org.sparkorg.sparkmanage.data.AdminUserApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ContentKind
import org.sparkorg.sparkmanage.databinding.ActivityAdminEditBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.ui.widget.MarkdownEditorBar
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Edits one news / contact / platform entry.
 *
 * The form is built in code because the language list is data-driven: it comes
 * from `/api/v2/site.json` and may grow or shrink at any time. Every language
 * gets its own set of i18n inputs; scalar fields are shared. Nothing here is
 * hardcoded to zh-cn/en-us.
 *
 * The edited object is the RAW payload. Existing entries load it from the
 * newest `/api/v2/history.json` op with a `payload`, which preserves fields the
 * public API does not expose (contact.userId), unknown extra keys and language
 * keys the site no longer lists. When history is unavailable the payload is
 * merged from the public per-language details and the screen shows a warning.
 *
 * Saving posts `{slug, data}` to `/api/v2/{kind}/save`; the payload is sent
 * as-is, so unknown fields survive.
 */
class AdminEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_KIND = "extra_kind"
        const val EXTRA_SLUG = "extra_slug"
        const val EXTRA_LANGUAGES = "extra_languages"
        const val EXTRA_DEFAULT_LANGUAGE = "extra_default_language"

        /** v2 slug contract; the create form validates against it. */
        private val SLUG_PATTERN = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")

        /** Accepted by the v2 date schema, matching the web editor. */
        private val ACCURACY_VALUES = listOf("year", "month", "day", "hour", "minute", "second")

        /** Contact array fields, all JSON arrays (strings or link objects). */
        private val CONTACT_LIST_KEYS = listOf(
            "tel", "email", "homepage", "telExtra", "emailExtra", "social", "homepageExtra"
        )
    }

    private lateinit var binding: ActivityAdminEditBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    private lateinit var kind: ContentKind
    private var editingSlug: String? = null
    private lateinit var languages: List<String>
    private lateinit var defaultLanguage: String
    private var currentLanguage: String = ""

    /** Raw payload being edited; unknown fields are preserved untouched. */
    private var raw = JSONObject()
    private var rawComplete = true
    private var ready = false
    private var saving = false
    private var canSave = false
    private var initialSnapshot: String? = null

    private lateinit var languageContainer: LinearLayout
    private lateinit var slugInput: EditText
    private val languageFields = LinkedHashMap<String, EditText>()

    private var priorityInput: EditText? = null
    private var activeSwitch: MaterialSwitch? = null
    private var accuracySpinner: Spinner? = null
    private var dateStartInput: EditText? = null
    private var dateEndInput: EditText? = null
    private var placeGeoInput: EditText? = null
    private var imagesInput: EditText? = null

    private var nameInput: EditText? = null
    /** Account picker for contacts: current id, label and the loaded candidates. */
    private var contactUserId: Int = 0
    private var contactUserLabel: String = ""
    private var contactUserValue: TextView? = null
    private var contactUsers: List<AdminUserApi.UserSummary>? = null
    private var telInput: EditText? = null
    private var emailInput: EditText? = null
    private var homepageInput: EditText? = null
    private var telExtraInput: EditText? = null
    private var emailExtraInput: EditText? = null
    private var socialInput: EditText? = null
    private var homepageExtraInput: EditText? = null
    private var pgpFingerprintInput: EditText? = null
    private var pgpKeyInput: EditText? = null

    private var urlInput: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        kind = ContentKind.fromApiName(intent.getStringExtra(EXTRA_KIND))
            ?: run {
                finish()
                return
            }
        editingSlug = intent.getStringExtra(EXTRA_SLUG)?.takeIf { it.isNotBlank() }

        val passedLanguages = intent.getStringArrayListExtra(EXTRA_LANGUAGES)
            ?.filter { it.isNotBlank() }
            .orEmpty()
        if (passedLanguages.isEmpty()) {
            // The caller always passes the language list from site.json; an
            // empty list means the screen cannot build a correct form.
            finish()
            return
        }
        languages = passedLanguages
        defaultLanguage = intent.getStringExtra(EXTRA_DEFAULT_LANGUAGE)
            ?.takeIf { languages.contains(it) }
            ?: languages.first()
        currentLanguage = defaultLanguage

        binding = ActivityAdminEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarAdminEdit.title = if (editingSlug == null) {
            getString(R.string.admin_edit_new, kindLabel())
        } else {
            getString(R.string.admin_edit_title, kindLabel())
        }
        binding.toolbarAdminEdit.setNavigationOnClickListener { attemptExit() }
        binding.buttonAdminSave.setOnClickListener { save() }
        loadSavePermission()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    attemptExit()
                }
            }
        )

        loadRaw()
    }

    /**
     * Creating a new slug needs `{kind}.create`, editing an existing one
     * `{kind}.update`; the save button is hidden without the matching grant.
     */
    private fun loadSavePermission() {
        val required = if (editingSlug == null) {
            kind.createPermission
        } else {
            kind.updatePermission
        }
        binding.buttonAdminSave.visibility = View.GONE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val allowed = profile?.hasPermission(required) == true
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                canSave = allowed
                binding.buttonAdminSave.visibility =
                    if (allowed) View.VISIBLE else View.GONE
            }
        }
    }

    /* ── loading ──────────────────────────────────────────────────────── */

    private fun loadRaw() {
        val slug = editingSlug
        if (slug == null) {
            raw = JSONObject()
            initializeNewPayload()
            rawComplete = true
            buildForm()
            return
        }

        setBusy(true)
        executor.execute {
            val result = AdminApi.loadRaw(
                applicationContext,
                kind,
                slug,
                languages
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AdminRawResult.Ok -> {
                        raw = result.data
                        rawComplete = result.complete
                        buildForm()
                    }
                    AdminRawResult.Unauthorized -> {
                        setBusy(false)
                        showSessionExpired()
                    }
                    is AdminRawResult.Failed -> {
                        setBusy(false)
                        showLoadError(result)
                    }
                }
            }
        }
    }

    /** Empty payload for a new entry: one empty map per configured language. */
    private fun initializeNewPayload() {
        for (key in languageKeys()) {
            ensureLanguageMap(key)
        }
        raw.put("priority", 999)
        when (kind) {
            ContentKind.NEWS -> {
                raw.put("active", true)
                raw.put("images", JSONArray())
            }
            ContentKind.CONTACT -> {
                raw.put("name", "")
                for (key in CONTACT_LIST_KEYS) raw.put(key, JSONArray())
                raw.put("pgpFingerprint", "")
                raw.put("pgpKey", "")
            }
            ContentKind.PLATFORM -> raw.put("url", "")
        }
    }

    private fun emptyLanguageMap(): JSONObject {
        val map = JSONObject()
        for (language in languages) map.put(language, "")
        return map
    }

    /**
     * Ensures the language map at [key] exists in [raw] and returns it.
     * Dotted keys address nested objects (for example `place.desc`), matching
     * the raw payload shape; they never create a literal dotted key.
     */
    private fun ensureLanguageMap(key: String): JSONObject {
        val parts = key.split('.')
        var current: JSONObject = raw
        for (i in 0 until parts.size - 1) {
            current = current.optJSONObject(parts[i])
                ?: JSONObject().also { current.put(parts[i], it) }
        }
        val existing = current.optJSONObject(parts.last())
        if (existing != null) return existing
        return emptyLanguageMap().also { current.put(parts.last(), it) }
    }

    /* ── form construction ────────────────────────────────────────────── */

    private fun buildForm() {
        binding.containerAdminEdit.removeAllViews()
        languageFields.clear()

        if (!rawComplete) addWarning()

        addSlugField()
        addLanguageSection()

        when (kind) {
            ContentKind.NEWS -> buildNewsFields()
            ContentKind.CONTACT -> buildContactFields()
            ContentKind.PLATFORM -> buildPlatformFields()
        }

        captureAll()
        initialSnapshot = raw.toString()
        ready = true
        setBusy(false)
    }

    private fun addWarning() {
        val warning = SparkUi.body(this, getString(R.string.admin_raw_fallback)).apply {
            setTextColor(SparkUi.attrColor(this@AdminEditActivity, com.google.android.material.R.attr.colorError))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = getDrawable(R.drawable.bg_spark_input)
        }
        addToForm(warning, topMarginDp = 0)
    }

    private fun addSlugField() {
        addLabel(getString(R.string.admin_field_slug))
        slugInput = createInput(editingSlug.orEmpty(), multiline = false, numeric = false)
        slugInput.hint = getString(R.string.admin_slug_hint)
        slugInput.isEnabled = editingSlug == null
        addToForm(slugInput, topMarginDp = 4)
    }

    /**
     * Language selector plus the i18n inputs of the selected language.
     *
     * Switching language first writes the visible inputs back into the raw
     * payload, then rebuilds the block for the new language. The raw object is
     * the single source of truth, so no edit is lost while switching.
     */
    private fun addLanguageSection() {
        addLabel(getString(R.string.admin_field_language))

        val spinner = SparkUi.spinner(this)
        spinner.adapter = ArrayAdapter(
            this,
            R.layout.item_language_dropdown,
            languages
        )
        spinner.setSelection(languages.indexOf(currentLanguage).coerceAtLeast(0))
        addToForm(spinner, topMarginDp = 4)

        languageContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        addToForm(languageContainer, topMarginDp = 4)

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                // The initial dispatch (during the first layout) carries the
                // language already being shown, so comparing against
                // currentLanguage handles both it and a no-op reselection.
                val selected = languages.getOrNull(position) ?: return
                if (selected == currentLanguage) return
                captureLanguageFields()
                currentLanguage = selected
                renderLanguageFields()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        renderLanguageFields()
    }

    private fun renderLanguageFields() {
        languageContainer.removeAllViews()
        languageFields.clear()
        for (spec in languageFieldSpecs()) {
            val label = SparkUi.formLabel(this, getString(spec.labelRes))
            languageContainer.addView(label, formParams(14))

            val input = createInput(readLangValue(spec.key), spec.multiline, numeric = false)
            if (spec.markdown) {
                val toolbar = MarkdownEditorBar(this)
                toolbar.attach(input)
                languageContainer.addView(toolbar, formParams(6))
                languageContainer.addView(input, formParams(8))
            } else {
                languageContainer.addView(input, formParams(4))
            }
            languageFields[spec.key] = input
        }
    }

    private fun buildNewsFields() {
        addLabel(getString(R.string.admin_field_priority))
        priorityInput = createInput(
            raw.optInt("priority", 999).toString(),
            multiline = false,
            numeric = true
        )
        addToForm(priorityInput!!, topMarginDp = 4)

        activeSwitch = MaterialSwitch(this).apply {
            text = getString(R.string.admin_field_active)
            isChecked = raw.optBoolean("active", true)
        }
        addToForm(activeSwitch!!, topMarginDp = 18)

        addLabel(getString(R.string.admin_field_date_accuracy))
        accuracySpinner = SparkUi.spinner(this).apply {
            adapter = ArrayAdapter(
                this@AdminEditActivity,
                R.layout.item_language_dropdown,
                ACCURACY_VALUES.map { accuracyLabel(it) }
            )
            val current = raw.optJSONObject("date")?.optString("accuracy").orEmpty()
            val index = ACCURACY_VALUES.indexOf(current).let { if (it >= 0) it else 2 }
            setSelection(index)
        }
        addToForm(accuracySpinner!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_date_start))
        dateStartInput = createInput(
            raw.optJSONObject("date")?.optString("start").orEmpty(),
            multiline = false,
            numeric = false
        )
        addToForm(dateStartInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_date_end))
        dateEndInput = createInput(
            raw.optJSONObject("date")?.optString("end").orEmpty(),
            multiline = false,
            numeric = false
        )
        addToForm(dateEndInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_place_geo))
        placeGeoInput = createInput(
            raw.optJSONObject("place")?.optString("geo").orEmpty(),
            multiline = false,
            numeric = false
        )
        addToForm(placeGeoInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_images))
        imagesInput = createInput(
            imagesToText(raw.optJSONArray("images")),
            multiline = true,
            numeric = false
        )
        addToForm(imagesInput!!, topMarginDp = 4)
    }

    private fun buildContactFields() {
        addContactUserRow()

        addLabel(getString(R.string.admin_contact_name))
        nameInput = createInput(raw.optString("name"), multiline = false, numeric = false)
        nameInput!!.hint = getString(R.string.admin_contact_name_hint)
        addToForm(nameInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_priority))
        priorityInput = createInput(
            raw.optInt("priority", 999).toString(),
            multiline = false,
            numeric = true
        )
        addToForm(priorityInput!!, topMarginDp = 4)

        telInput = addListField(R.string.admin_field_tel, "tel")
        emailInput = addListField(R.string.admin_field_email, "email")
        homepageInput = addLinkField(R.string.admin_field_homepage, "homepage")
        telExtraInput = addListField(R.string.admin_field_tel_extra, "telExtra")
        emailExtraInput = addListField(R.string.admin_field_email_extra, "emailExtra")
        socialInput = addLinkField(R.string.admin_field_social, "social")
        homepageExtraInput = addLinkField(R.string.admin_field_homepage_extra, "homepageExtra")

        addLabel(getString(R.string.admin_field_pgp_fingerprint))
        pgpFingerprintInput = createInput(
            raw.optString("pgpFingerprint"),
            multiline = false,
            numeric = false
        )
        addToForm(pgpFingerprintInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_pgp_key))
        pgpKeyInput = createInput(
            raw.optString("pgpKey"),
            multiline = true,
            numeric = false
        )
        addToForm(pgpKeyInput!!, topMarginDp = 4)
    }

    /**
     * "账号为主" (2026-12-03 web update): a contact may be linked to a site
     * account; the public card then shows that account's avatar and nickname
     * and a blank display name inherits the nickname.
     *
     * The numeric id is the only stable key the save endpoint accepts. The
     * site's user API does not return ids yet (see `~/Reslove/needch.md`), so
     * the picker only appears when the rows carry one; otherwise the operator
     * can type the id, and the server still validates it.
     */
    private fun addContactUserRow() {
        contactUserId = raw.optInt("userId", 0)
        contactUserLabel = ""
        addLabel(getString(R.string.admin_contact_user))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        contactUserValue = SparkUi.body(this, contactUserText())
        row.addView(
            contactUserValue!!,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(SparkUi.button(this, SparkUi.ButtonStyle.OUTLINED).apply {
            text = getString(R.string.admin_contact_user_choose)
            setOnClickListener { chooseContactUser() }
        })
        row.addView(SparkUi.button(this, SparkUi.ButtonStyle.TEXT).apply {
            text = getString(R.string.admin_contact_user_clear)
            setOnClickListener {
                contactUserId = 0
                contactUserLabel = ""
                contactUserValue?.text = contactUserText()
            }
        })
        addToForm(row, topMarginDp = 4)
        prefetchContactUsers()
    }

    private fun contactUserText(): String = when {
        contactUserId <= 0 -> getString(R.string.admin_contact_user_none)
        contactUserLabel.isNotBlank() -> "$contactUserId · $contactUserLabel"
        else -> getString(R.string.admin_contact_user_id, contactUserId)
    }

    /** Loads all site accounts once so the picker and labels can resolve ids. */
    private fun prefetchContactUsers() {
        executor.execute {
            val users = loadContactUsers()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                contactUsers = users
                val found = users?.firstOrNull { it.id == contactUserId.toLong() }
                if (found != null) {
                    contactUserLabel = found.displayName
                    contactUserValue?.text = contactUserText()
                }
            }
        }
    }

    /** Pages through `/api/v2/users.json`; null when the first call fails. */
    private fun loadContactUsers(): List<AdminUserApi.UserSummary>? {
        val out = ArrayList<AdminUserApi.UserSummary>()
        var offset = 0
        var pages = 0
        while (pages < 20) {
            when (val result = AdminUserApi.list(applicationContext, AdminUserApi.PAGE_SIZE, offset)) {
                is AdminUserApi.Result.Ok -> {
                    out.addAll(result.value.users)
                    if (!result.value.hasMore || result.value.users.isEmpty()) return out
                    offset += result.value.users.size
                }
                else -> return if (out.isEmpty()) null else out
            }
            pages++
        }
        return out
    }

    private fun chooseContactUser() {
        val users = contactUsers
        if (users != null && users.isNotEmpty() && users.none { it.id <= 0L }) {
            showContactUserList(users)
            return
        }
        if (users == null) {
            // The full list needs `users.manage`; content editors may not have
            // it. Fall back to the login-only search endpoint (0.10.2 adds id).
            showContactUserSearchDialog()
            return
        }
        showContactUserIdDialog()
    }

    private fun showContactUserList(users: List<AdminUserApi.UserSummary>) {
        val labels = ArrayList<String>(users.size + 1)
        labels.add(getString(R.string.admin_contact_user_none))
        var selected = 0
        users.forEachIndexed { index, user ->
            labels.add("${user.id} · ${user.displayName} (@${user.username})")
            if (user.id == contactUserId.toLong()) selected = index + 1
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_contact_user)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                if (index == 0) {
                    contactUserId = 0
                    contactUserLabel = ""
                } else {
                    val user = users[index - 1]
                    contactUserId = user.id.toInt()
                    contactUserLabel = user.displayName
                }
                contactUserValue?.text = contactUserText()
                dialog.dismiss()
            }
            .show()
    }

    /** Search-as-you-type picker for editors without `users.manage`. */
    private fun showContactUserSearchDialog() {
        val input = SparkUi.input(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = getString(R.string.admin_contact_user_search_hint)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.admin_contact_user)
            .setView(wrap)
            .setPositiveButton(R.string.admin_contact_user_search_action, null)
            .setNeutralButton(R.string.admin_contact_user_manual_action) { _, _ ->
                showContactUserIdDialog()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                val query = input.text?.toString()?.trim().orEmpty()
                if (query.isEmpty()) {
                    input.error = getString(R.string.admin_contact_user_search_hint)
                    return@setOnClickListener
                }
                button.isEnabled = false
                executor.execute {
                    val result = AdminUserApi.search(
                        applicationContext,
                        currentLanguage.ifBlank { defaultLanguage },
                        query
                    )
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        button.isEnabled = true
                        when (result) {
                            is AdminUserApi.Result.Ok -> {
                                if (result.value.isEmpty()) {
                                    Toast.makeText(
                                        this,
                                        R.string.admin_contact_user_search_empty,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    dialog.dismiss()
                                    showContactUserSearchResults(result.value)
                                }
                            }
                            else -> Toast.makeText(
                                this,
                                R.string.admin_contact_user_search_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showContactUserSearchResults(hits: List<AdminUserApi.UserSearchHit>) {
        val labels = ArrayList<String>(hits.size + 1)
        labels.add(getString(R.string.admin_contact_user_none))
        var selected = 0
        hits.forEachIndexed { index, hit ->
            labels.add(hit.label)
            if (hit.id == contactUserId.toLong()) selected = index + 1
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_contact_user)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                if (index == 0) {
                    contactUserId = 0
                    contactUserLabel = ""
                } else {
                    val hit = hits[index - 1]
                    contactUserId = hit.id.toInt()
                    contactUserLabel = hit.displayName
                }
                contactUserValue?.text = contactUserText()
                dialog.dismiss()
            }
            .show()
    }

    /** Fallback when ids are unavailable: type the numeric account id. */
    private fun showContactUserIdDialog() {
        val input = SparkUi.input(this, numeric = true).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.admin_contact_user_hint)
            setText(contactUserId.takeIf { it > 0 }?.toString().orEmpty())
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_contact_user)
            .setMessage(R.string.admin_contact_user_manual)
            .setView(wrap)
            .setPositiveButton(R.string.admin_save) { _, _ ->
                contactUserId = input.text?.toString()?.trim()?.toIntOrNull() ?: 0
                contactUserLabel = ""
                contactUserValue?.text = contactUserText()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildPlatformFields() {
        addLabel(getString(R.string.admin_field_url))
        urlInput = createInput(raw.optString("url"), multiline = false, numeric = false)
        addToForm(urlInput!!, topMarginDp = 4)

        addLabel(getString(R.string.admin_field_priority))
        priorityInput = createInput(
            raw.optInt("priority", 999).toString(),
            multiline = false,
            numeric = true
        )
        addToForm(priorityInput!!, topMarginDp = 4)
    }

    private fun addListField(labelRes: Int, key: String): EditText {
        addLabel(getString(labelRes))
        val input = createInput(
            arrayToLines(raw.optJSONArray(key)),
            multiline = true,
            numeric = false
        )
        addToForm(input, topMarginDp = 4)
        return input
    }

    private fun addLinkField(labelRes: Int, key: String): EditText {
        addLabel(getString(labelRes))
        val input = createInput(
            linksToText(raw.optJSONArray(key)),
            multiline = true,
            numeric = false
        )
        addToForm(input, topMarginDp = 4)
        return input
    }

    /* ── field helpers ────────────────────────────────────────────────── */

    private data class LanguageFieldSpec(
        val key: String,
        val labelRes: Int,
        val multiline: Boolean,
        val markdown: Boolean = false
    )

    private fun languageFieldSpecs(): List<LanguageFieldSpec> = when (kind) {
        ContentKind.NEWS -> listOf(
            LanguageFieldSpec("title", R.string.admin_field_title, false),
            LanguageFieldSpec("desc", R.string.admin_field_desc, true, markdown = true),
            LanguageFieldSpec("place.desc", R.string.admin_field_place_desc, true, markdown = true)
        )
        ContentKind.CONTACT -> listOf(
            LanguageFieldSpec("title", R.string.admin_field_role, false)
        )
        ContentKind.PLATFORM -> listOf(
            LanguageFieldSpec("name", R.string.admin_field_name, false),
            LanguageFieldSpec("desc", R.string.admin_field_description, true, markdown = true),
            LanguageFieldSpec("button", R.string.admin_field_button, false)
        )
    }

    /** Just the keys, used when creating an empty payload. */
    private fun languageKeys(): List<String> = languageFieldSpecs().map { it.key }

    private fun addLabel(text: String) {
        addToForm(SparkUi.formLabel(this, text), topMarginDp = 18)
    }

    private fun addToForm(view: View, topMarginDp: Int) {
        binding.containerAdminEdit.addView(view, formParams(topMarginDp))
    }

    private fun formParams(topMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(topMarginDp)
        }

    private fun createInput(
        value: String,
        multiline: Boolean,
        numeric: Boolean
    ): EditText = SparkUi.input(this, multiline = multiline, numeric = numeric).apply {
        setText(value)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /* ── raw payload <-> language maps ────────────────────────────────── */

    private fun readLangValue(key: String, language: String = currentLanguage): String =
        languageMapForRead(key)?.optString(language).orEmpty()

    private fun languageMapForRead(key: String): JSONObject? {
        val parts = key.split('.')
        var current: JSONObject = raw
        for (i in 0 until parts.size - 1) {
            current = current.optJSONObject(parts[i]) ?: return null
        }
        return current.optJSONObject(parts.last())
    }

    private fun captureLanguageFields() {
        for ((key, input) in languageFields) {
            writeLangValue(key, input.text?.toString().orEmpty())
        }
    }

    /**
     * Writes [value] for the current language at [key].
     *
     * Empty values are only stored when the key already exists: merely
     * switching to a language the entry has no key for must not mutate the raw
     * payload (that would make an untouched entry look dirty and add noise on
     * save). Nested objects are created only when a real value needs them.
     */
    private fun writeLangValue(key: String, value: String) {
        val existing = languageMapForRead(key)
        if (value.isEmpty() && (existing == null || !existing.has(currentLanguage))) return
        val map = existing ?: ensureLanguageMap(key)
        map.put(currentLanguage, value)
    }

    /* ── capture + save ───────────────────────────────────────────────── */

    private fun captureAll() {
        captureLanguageFields()
        captureSharedFields()
    }

    private fun captureSharedFields() {
        raw.put(
            "priority",
            priorityInput?.text?.toString()?.trim()?.toIntOrNull() ?: 999
        )

        when (kind) {
            ContentKind.NEWS -> {
                activeSwitch?.let { raw.put("active", it.isChecked) }
                captureDate()
                capturePlace()
                imagesInput?.let { raw.put("images", parseImages(it.text?.toString().orEmpty())) }
            }
            ContentKind.CONTACT -> {
                if (contactUserId > 0) raw.put("userId", contactUserId) else raw.remove("userId")
                nameInput?.let { raw.put("name", it.text?.toString()?.trim().orEmpty()) }
                telInput?.let { raw.put("tel", parseLines(it.text)) }
                emailInput?.let { raw.put("email", parseLines(it.text)) }
                homepageInput?.let { raw.put("homepage", parseLinks(it.text)) }
                telExtraInput?.let { raw.put("telExtra", parseLines(it.text)) }
                emailExtraInput?.let { raw.put("emailExtra", parseLines(it.text)) }
                socialInput?.let { raw.put("social", parseLinks(it.text)) }
                homepageExtraInput?.let {
                    raw.put("homepageExtra", parseLinks(it.text))
                }
                pgpFingerprintInput?.let {
                    raw.put("pgpFingerprint", it.text?.toString()?.trim().orEmpty())
                }
                pgpKeyInput?.let { raw.put("pgpKey", it.text?.toString().orEmpty()) }
            }
            ContentKind.PLATFORM -> {
                urlInput?.let { raw.put("url", it.text?.toString()?.trim().orEmpty()) }
            }
        }
    }

    private fun captureDate() {
        val start = dateStartInput?.text?.toString()?.trim().orEmpty()
        if (start.isEmpty()) {
            raw.remove("date")
            return
        }
        val date = raw.optJSONObject("date")?.let { JSONObject(it.toString()) } ?: JSONObject()
        val position = (accuracySpinner?.selectedItemPosition ?: 2)
            .coerceIn(0, ACCURACY_VALUES.lastIndex)
        date.put("accuracy", ACCURACY_VALUES[position])
        date.put("start", start)
        val end = dateEndInput?.text?.toString()?.trim().orEmpty()
        if (end.isEmpty()) date.remove("end") else date.put("end", end)
        raw.put("date", date)
    }

    private fun capturePlace() {
        val place = raw.optJSONObject("place") ?: JSONObject()
        val geo = placeGeoInput?.text?.toString()?.trim().orEmpty()
        if (geo.isEmpty()) place.remove("geo") else place.put("geo", geo)

        if (place.length() > 0) {
            raw.put("place", place)
        } else {
            raw.remove("place")
        }
        pruneEmptyPlace()
    }

    /**
     * Drops a place object that carries only empty language descriptions and
     * no coordinates. Unknown extra keys are never discarded.
     */
    private fun pruneEmptyPlace() {
        val place = raw.optJSONObject("place") ?: return
        val desc = place.optJSONObject("desc")
        val descEmpty = desc == null || desc.keys().asSequence().all { key ->
            desc.optString(key).isBlank()
        }
        val geoEmpty = place.optString("geo").isBlank()
        val hasUnknownKeys = place.keys().asSequence().any { it != "desc" && it != "geo" }
        if (descEmpty && geoEmpty && !hasUnknownKeys) raw.remove("place")
    }

    private fun parseLines(text: CharSequence?): JSONArray {
        val result = JSONArray()
        text?.toString()?.lineSequence()?.forEach { line ->
            val value = line.trim()
            if (value.isNotEmpty()) result.put(value)
        }
        return result
    }

    private fun parseLinks(text: CharSequence?): JSONArray {
        val result = JSONArray()
        text?.toString()?.lineSequence()?.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            // Format: "name | URL"; a line without a pipe is a bare URL.
            val parts = trimmed.split('|', limit = 2)
            val name = if (parts.size > 1) parts[0].trim() else ""
            val url = (if (parts.size > 1) parts[1] else parts[0]).trim()
            if (url.isEmpty()) return@forEach
            result.put(JSONObject().put("name", name).put("url", url))
        }
        return result
    }

    private fun parseImages(text: String): JSONArray {
        val result = JSONArray()
        val existing = raw.optJSONArray("images")
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val parts = trimmed.split('|', limit = 2)
            val url = parts[0].trim()
            if (url.isEmpty()) return@forEach
            val alt = parts.getOrNull(1)?.trim().orEmpty()
            // Keep unknown keys of an image that is still present.
            val original = findImage(existing, url)
            val image = original?.let { JSONObject(it.toString()) } ?: JSONObject()
            image.put("url", url)
            image.put("alt", alt)
            result.put(image)
        }
        return result
    }

    private fun findImage(array: JSONArray?, url: String): JSONObject? {
        if (array == null) return null
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optString("url") == url) return item
        }
        return null
    }

    private fun arrayToLines(array: JSONArray?): String {
        if (array == null) return ""
        val lines = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i)
            if (value.isNotBlank()) lines.add(value)
        }
        return lines.joinToString("\n")
    }

    private fun linksToText(array: JSONArray?): String {
        if (array == null) return ""
        val lines = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url")
            if (url.isBlank()) continue
            val name = item.optString("name")
            lines.add(if (name.isBlank()) url else "$name | $url")
        }
        return lines.joinToString("\n")
    }

    private fun imagesToText(array: JSONArray?): String {
        if (array == null) return ""
        val lines = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)
            val url = item?.optString("url") ?: array.optString(i)
            if (url.isBlank()) continue
            val alt = item?.optString("alt").orEmpty()
            lines.add(if (alt.isBlank()) url else "$url | $alt")
        }
        return lines.joinToString("\n")
    }

    private fun save() {
        if (saving || !canSave) return
        captureAll()

        val slug = slugInput.text?.toString()?.trim().orEmpty()
        if (!validate(slug)) return

        saving = true
        setBusy(true)
        binding.buttonAdminSave.text = getString(R.string.admin_saving)
        val payload = JSONObject(raw.toString())

        executor.execute {
            val result = AdminApi.save(applicationContext, kind, slug, payload)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                saving = false
                setBusy(false)
                binding.buttonAdminSave.text = getString(R.string.admin_save)
                when {
                    result.ok -> {
                        setResult(Activity.RESULT_OK)
                        finish()
                    }
                    result.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                        showSessionExpired()
                    result.status == HttpURLConnection.HTTP_FORBIDDEN ->
                        showMessage(getString(R.string.admin_error_forbidden))
                    else -> showMessage(
                        result.message ?: getString(R.string.admin_save_failed)
                    )
                }
            }
        }
    }

    private fun validate(slug: String): Boolean {
        if (!SLUG_PATTERN.matches(slug)) {
            slugInput.error = getString(R.string.admin_error_slug)
            slugInput.requestFocus()
            return false
        }

        // Contacts may leave the display name blank: the site then reuses the
        // linked account's nickname (web "账号为主" form, 2026-12-03).
        if (kind == ContentKind.CONTACT) return true

        // News and platform need their primary i18n field in the site's
        // default language; other languages may be left empty.
        val primaryKey = if (kind == ContentKind.NEWS) "title" else "name"
        if (readLangValue(primaryKey, defaultLanguage).isBlank()) {
            if (currentLanguage == defaultLanguage) {
                languageFields[primaryKey]?.let {
                    it.error = getString(R.string.admin_error_default_language)
                }
            } else {
                showMessage(getString(R.string.admin_error_default_language))
            }
            return false
        }
        return true
    }

    /* ── exit / errors ────────────────────────────────────────────────── */

    private fun attemptExit() {
        if (saving) return
        if (!ready) {
            finish()
            return
        }

        captureAll()
        if (initialSnapshot == null || raw.toString() == initialSnapshot) {
            finish()
            return
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_unsaved_title)
            .setMessage(R.string.admin_unsaved_message)
            .setPositiveButton(R.string.admin_discard) { _, _ -> finish() }
            .setNegativeButton(R.string.admin_keep_editing, null)
            .show()
    }

    private fun setBusy(value: Boolean) {
        binding.buttonAdminSave.isEnabled = !value
        binding.buttonAdminSave.text = if (value && saving) {
            getString(R.string.admin_saving)
        } else {
            getString(R.string.admin_save)
        }
    }

    private fun showLoadError(result: AdminRawResult.Failed) {
        val message = when {
            result.status == HttpURLConnection.HTTP_NOT_FOUND ->
                getString(R.string.admin_error_not_found)
            result.status == HttpURLConnection.HTTP_FORBIDDEN ->
                getString(R.string.admin_error_forbidden)
            result.status == 0 -> getString(R.string.admin_error_network)
            !result.message.isNullOrBlank() -> result.message
            else -> getString(R.string.admin_load_failed)
        }
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun showSessionExpired() {
        AlertDialog.Builder(this)
            .setMessage(R.string.admin_session_expired)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun showMessage(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun kindLabel(): String = getString(
        when (kind) {
            ContentKind.NEWS -> R.string.admin_kind_news
            ContentKind.CONTACT -> R.string.admin_kind_contact
            ContentKind.PLATFORM -> R.string.admin_kind_platform
        }
    )

    private fun accuracyLabel(value: String): String = getString(
        when (value) {
            "year" -> R.string.admin_accuracy_year
            "month" -> R.string.admin_accuracy_month
            "hour" -> R.string.admin_accuracy_hour
            "minute" -> R.string.admin_accuracy_minute
            "second" -> R.string.admin_accuracy_second
            else -> R.string.admin_accuracy_day
        }
    )

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }
}
