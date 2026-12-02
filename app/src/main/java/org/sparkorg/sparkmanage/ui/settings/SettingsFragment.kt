package org.sparkorg.sparkmanage.ui.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import org.sparkorg.sparkmanage.MainActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.push.PushManager
import org.sparkorg.sparkmanage.data.push.PushNotifications
import org.sparkorg.sparkmanage.data.push.PushStore
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.InstanceConfigRepository
import org.sparkorg.sparkmanage.data.SettingsRepository
import org.sparkorg.sparkmanage.data.ThemeColorManager
import org.sparkorg.sparkmanage.databinding.FragmentSettingsBinding

/**
 * Settings screen: instance addresses, language, theme, status poll interval
 * and debug logging.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Guards the switch while it is being set programmatically. */
    private var suppressPushCallback = false

    /** Android 13+ runtime permission, requested the first time push is on. */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enablePushNow()
        } else {
            setPushSwitch(false)
            PushStore.setEnabled(requireContext(), false)
            toast(R.string.settings_push_permission_denied)
            renderPushSummary()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rowInstanceAddress.setOnClickListener {
            findNavController().navigate(R.id.action_nav_settings_to_nav_instance_address)
        }
        renderInstanceSummary()

        setupLanguageDropdown()
        setupThemeDropdown()
        setupThemeColorDropdown()
        setupStatusPollDropdown()
        setupLoggingSwitch()
        setupPushSwitch()
    }

    override fun onResume() {
        super.onResume()
        // Returning from the instance page may have changed the addresses.
        if (_binding != null) {
            renderInstanceSummary()
            renderPushSummary()
            // A sign-in, a distributor change or a network recovery may have
            // left the hook unsynced; reconciling is cheap and idempotent.
            if (PushStore.isEnabled(requireContext())) {
                PushManager.requestSync(requireContext())
            }
        }
    }

    /** Shows the effective main, status and forum addresses on the single row. */
    private fun renderInstanceSummary() {
        val context = requireContext()
        binding.textInstanceAddressSummary.text = getString(
            R.string.settings_instance_summary,
            InstanceConfigRepository.effectiveMain(context),
            InstanceConfigRepository.effectiveStatus(context),
            InstanceConfigRepository.effectiveForum(context)
        )
    }

    /** Binds the "record logs" switch to the stored preference. */
    private fun setupLoggingSwitch() {
        binding.switchLogging.isChecked = SettingsRepository.isLoggingEnabled(requireContext())
        binding.switchLogging.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setLoggingEnabled(requireContext(), isChecked)
        }
    }

    /* ── UnifiedPush ──────────────────────────────────────────────────── */

    /** Binds the push switch to the registration state. */
    private fun setupPushSwitch() {
        setPushSwitch(PushStore.isEnabled(requireContext()))
        renderPushSummary()
        binding.switchPush.setOnCheckedChangeListener { _, isChecked ->
            if (suppressPushCallback) return@setOnCheckedChangeListener
            if (isChecked) {
                requestEnablePush()
            } else {
                PushManager.disable(requireContext())
                renderPushSummary()
            }
        }
    }

    /** Sets the switch without re-entering its listener. */
    private fun setPushSwitch(checked: Boolean) {
        if (_binding == null) return
        suppressPushCallback = true
        binding.switchPush.isChecked = checked
        suppressPushCallback = false
    }

    /** Requests the notification permission (Android 13+) before registering. */
    private fun requestEnablePush() {
        val context = requireContext()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PushNotifications.canPost(context)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        enablePushNow()
    }

    /** Starts the UnifiedPush registration and reports the outcome once. */
    private fun enablePushNow() {
        val context = requireContext()
        when (PushManager.enable(context, requireActivity())) {
            PushManager.EnableOutcome.ENABLED -> toast(R.string.settings_push_enabled)

            PushManager.EnableOutcome.PENDING_PICK -> Unit

            PushManager.EnableOutcome.NOT_SIGNED_IN ->
                toast(R.string.settings_push_not_signed_in)

            PushManager.EnableOutcome.NO_DISTRIBUTOR -> {
                PushStore.setEnabled(context, false)
                setPushSwitch(false)
                toast(R.string.settings_push_no_distributor)
            }
        }
        renderPushSummary()
    }

    /** Shows the registration state, distributor and last error. */
    private fun renderPushSummary() {
        if (_binding == null) return
        val context = requireContext()
        if (!PushStore.isEnabled(context)) {
            binding.textPushSummary.setText(R.string.settings_push_summary_off)
            return
        }
        val error = PushStore.lastError(context)
        if (!error.isNullOrBlank()) {
            binding.textPushSummary.text = getString(
                R.string.settings_push_summary_error, humanPushError(error)
            )
            return
        }
        val distributor = PushManager.distributors(context).firstOrNull()
        binding.textPushSummary.text = getString(
            R.string.settings_push_summary_on,
            distributor?.let { labelForDistributor(it) }
                ?: getString(R.string.settings_push_summary_off)
        )
    }

    /** Maps the stored machine codes to something a user can act on. */
    private fun humanPushError(code: String): String = when {
        code == "not_signed_in" -> getString(R.string.settings_push_not_signed_in)
        code == "network_error" -> getString(R.string.settings_push_summary_off)
        else -> code
    }

    /** The distributor's app label, falling back to its package name. */
    private fun labelForDistributor(packageName: String): String = try {
        val pm = requireContext().packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (e: Exception) {
        packageName
    }

    private fun toast(stringRes: Int) {
        if (_binding == null) return
        Toast.makeText(requireContext(), stringRes, Toast.LENGTH_SHORT).show()
    }

    /**
     * Populates the theme dropdown and applies the user's selection right away.
     *
     * [AppCompatDelegate.setDefaultNightMode] recreates the current activity,
     * so unlike the language selector this needs no restart prompt.
     */
    private fun setupThemeDropdown() {
        val labels = AppThemeManager.SELECTABLE_THEMES.map { theme ->
            when (theme) {
                SettingsRepository.THEME_LIGHT -> getString(R.string.settings_theme_light)
                SettingsRepository.THEME_DARK -> getString(R.string.settings_theme_dark)
                else -> getString(R.string.settings_theme_follow_system)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownTheme.adapter = adapter

        val currentIndex = AppThemeManager.indexForTheme(
            SettingsRepository.getThemeMode(requireContext())
        )
        // setSelection fires onItemSelected immediately, which would re-apply
        // and recreate the activity on every screen open. Skip that callback.
        var isInitializing = true
        binding.dropdownTheme.setSelection(currentIndex)
        binding.dropdownTheme.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    val theme = AppThemeManager.themeForIndex(position)
                    if (SettingsRepository.getThemeMode(requireContext()) == theme) return
                    SettingsRepository.setThemeMode(requireContext(), theme)
                    // Takes effect immediately; the activity is recreated with
                    // the new night mode and this fragment is restored after.
                    AppThemeManager.applyTheme(theme)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /**
     * Populates the theme-color dropdown.
     *
     * The spinner is only usable on Android 12+, where the platform can hand
     * the app a palette derived from the wallpaper. On older releases the
     * row stays visible with an explanation instead of hiding the feature, so
     * users know why the option is missing and minSdk stays at 23.
     */
    private fun setupThemeColorDropdown() {
        if (!ThemeColorManager.isWallpaperColorSupported()) {
            // Keep the explanation visible but remove the unusable control.
            binding.dropdownThemeColor.visibility = View.GONE
            binding.textThemeColorHint.setText(R.string.settings_theme_color_unsupported)
            return
        }
        binding.dropdownThemeColor.visibility = View.VISIBLE
        binding.textThemeColorHint.setText(R.string.settings_theme_color_hint)

        val labels = ThemeColorManager.SELECTABLE_THEME_COLORS.map { value ->
            when (value) {
                SettingsRepository.THEME_COLOR_WALLPAPER ->
                    getString(R.string.settings_theme_color_wallpaper)
                else -> getString(R.string.settings_theme_color_default)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownThemeColor.adapter = adapter

        val currentIndex = ThemeColorManager.indexForThemeColor(
            SettingsRepository.getThemeColor(requireContext())
        )
        // setSelection fires onItemSelected immediately. Skip that first
        // callback so opening the screen does not recreate the activity.
        var isInitializing = true
        binding.dropdownThemeColor.setSelection(currentIndex)
        binding.dropdownThemeColor.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    val value = ThemeColorManager.themeColorForIndex(position)
                    if (SettingsRepository.getThemeColor(requireContext()) == value) return
                    SettingsRepository.setThemeColor(requireContext(), value)
                    // SparkApplication registers the dynamic-color callback
                    // with a precondition, so a recreate is enough to apply
                    // or drop the wallpaper palette right away.
                    requireActivity().recreate()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /** Populates the language dropdown and persists the user's selection. */
    private fun setupLanguageDropdown() {
        val labels = AppLanguageManager.SELECTABLE_LANGUAGES.map { language ->
            when (language) {
                SettingsRepository.LANGUAGE_EN -> getString(R.string.settings_language_en)
                SettingsRepository.LANGUAGE_ZH -> getString(R.string.settings_language_zh)
                else -> getString(R.string.settings_language_follow_system)
            }
        }

        // A plain Spinner has no filtering, so the dropdown always opens with
        // every option listed.
        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownLanguage.adapter = adapter

        val currentIndex = AppLanguageManager.indexForLanguage(
            SettingsRepository.getAppLanguage(requireContext())
        )
        // setSelection fires onItemSelected immediately, which would overwrite
        // the stored preference on every screen open. Skip that first callback.
        var isInitializing = true
        binding.dropdownLanguage.setSelection(currentIndex)
        binding.dropdownLanguage.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    val language = AppLanguageManager.languageForIndex(position)
                    // Persist the choice only. Applying the locale in the old
                    // process is unreliable, so the relaunch below lets the new
                    // process pick it up through applyStoredLanguage().
                    SettingsRepository.setAppLanguage(requireContext(), language)
                    confirmRestartForLanguage()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /**
     * Populates the status refresh interval dropdown and persists the choice.
     * Both the node list and the detail screen read this value on every poll,
     * so the change applies as soon as those screens are reopened.
     */
    private fun setupStatusPollDropdown() {
        val labels = STATUS_POLL_OPTIONS.map { seconds ->
            when (seconds) {
                SettingsRepository.STATUS_POLL_15S -> getString(R.string.settings_status_poll_15s)
                SettingsRepository.STATUS_POLL_60S -> getString(R.string.settings_status_poll_60s)
                else -> getString(R.string.settings_status_poll_30s)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownStatusPoll.adapter = adapter

        val currentSeconds = SettingsRepository.getStatusPollIntervalSeconds(requireContext())
        val currentIndex = STATUS_POLL_OPTIONS.indexOf(currentSeconds).coerceAtLeast(0)
        // setSelection fires onItemSelected immediately, which would overwrite
        // the stored preference on every screen open. Skip that first callback.
        var isInitializing = true
        binding.dropdownStatusPoll.setSelection(currentIndex)
        binding.dropdownStatusPoll.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    SettingsRepository.setStatusPollIntervalSeconds(
                        requireContext(), STATUS_POLL_OPTIONS[position]
                    )
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /**
     * Asks the user whether to restart now. The choice is already persisted,
     * so cancelling simply keeps the current screen with the old language
     * until the app is restarted manually.
     */
    private fun confirmRestartForLanguage() {
        if (_binding == null) return
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.settings_language_restart_message)
            .setPositiveButton(R.string.settings_language_restart_confirm) { _, _ ->
                restartApp()
            }
            .setNegativeButton(R.string.settings_language_restart_cancel, null)
            .show()
    }

    /** Relaunches the app so the selected language is applied globally. */
    private fun restartApp() {
        val context = requireContext()
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(intent)
        requireActivity().finishAffinity()
        Runtime.getRuntime().exit(0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        /**
         * Selectable status refresh intervals, in seconds. Order defines the
         * dropdown order and must stay in sync with [SettingsRepository].
         */
        private val STATUS_POLL_OPTIONS = intArrayOf(
            SettingsRepository.STATUS_POLL_15S,
            SettingsRepository.STATUS_POLL_30S,
            SettingsRepository.STATUS_POLL_60S
        )
    }
}