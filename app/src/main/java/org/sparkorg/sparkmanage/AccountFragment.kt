package org.sparkorg.sparkmanage

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import org.sparkorg.sparkmanage.data.AccountProfile
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AccountRepository.Account
import org.sparkorg.sparkmanage.data.AccountRepository.Kind
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.ForumException
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.data.SignInResult
import org.sparkorg.sparkmanage.data.TokenLabelRepository
import org.sparkorg.sparkmanage.data.WebLoginPollResult
import org.sparkorg.sparkmanage.data.WebLoginRequest
import org.sparkorg.sparkmanage.databinding.FragmentAccountBinding
import java.util.concurrent.Executors

/**
 * Shows a single account and lets the user sign it in or out.
 *
 * One instance is created per account tab by [AccountActivity]. The account is
 * looked up by id in [AccountRepository], so the fragment survives being
 * recreated by the framework.
 *
 * Two sign-in paths share the same template:
 *  - the web button starts a Device Code login: the approval page opens in the
 *    system browser (passkeys and the browser's password manager keep working,
 *    unlike in an old embedded WebView), and the app polls until the user
 *    approves;
 *  - the username/password form authenticates in the app, including a second
 *    step for TOTP / recovery codes so non-passkey 2FA users never have to
 *    finish the login in the web UI.
 *
 * After sign-in only non-private profile fields are shown. Signing out always
 * asks for confirmation first.
 */
class AccountFragment : Fragment() {

    private var _binding: FragmentAccountBinding? = null
    private val binding get() = _binding!!

    /** Id of the account shown by this instance. Set in [newInstance]. */
    private var accountId: String? = null

    /** True while a request is in flight, so repeated taps are ignored. */
    private var busy = false

    /**
     * Short-lived session returned by the password step while waiting for a
     * TOTP / recovery code. Kept in memory only: rotating the screen simply
     * asks for the password again, which is safer than persisting it.
     */
    private var pendingTwoFactorToken: String? = null

    /**
     * Single worker for the blocking account calls.
     *
     * The repository performs network I/O, which must never run on the main
     * thread; the executor is shut down with the fragment.
     */
    private val io = Executors.newSingleThreadExecutor()

    /** Account currently bound to this fragment instance. */
    private var boundAccount: Account? = null

    /** The Device Code request currently waiting for browser approval. */
    private var webLogin: WebLoginRequest? = null

    /** Main-thread timer used to poll the device-code endpoint. */
    private val handler = Handler(Looper.getMainLooper())
    private var pollRunnable: Runnable? = null

    /** True while a poll request is in flight, so ticks cannot overlap. */
    private var pollInFlight = false

    /**
     * Incremented whenever polling is stopped or rescheduled; a result whose
     * generation no longer matches is dropped.
     */
    private var pollGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accountId = arguments?.getString(ARG_ACCOUNT_ID)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAccountBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val account = AccountRepository.getAccounts(requireContext())
            .firstOrNull { it.id == accountId }
        if (account == null) {
            // The account list changed under us: show the empty state instead
            // of a blank card.
            binding.textAccountName.setText(R.string.account_empty)
            binding.textAccountState.visibility = View.GONE
            binding.groupAccountSignedOut.visibility = View.GONE
            binding.groupAccountForm.visibility = View.GONE
            binding.groupAccountTwoFactor.visibility = View.GONE
            binding.groupAccountProfile.visibility = View.GONE
            return
        }

        binding.textAccountName.text = account.displayName
        binding.textAccountKind.text = getString(kindLabel(account.kind))
        binding.textAccountEndpoint.text = account.endpoint
        boundAccount = account

        binding.buttonAccountWebLogin.setOnClickListener { openWebLogin(account) }
        binding.buttonAccountWebLoginOpen.setOnClickListener {
            webLogin?.let { openBrowser(it.url) }
        }
        binding.buttonAccountWebLoginCancel.setOnClickListener { cancelWebLogin() }
        binding.buttonAccountAction.setOnClickListener { showForm() }
        binding.buttonAccountSubmit.setOnClickListener { submit(account) }
        binding.buttonAccountCancel.setOnClickListener { hideForm() }
        binding.buttonAccountTwoFactorSubmit.setOnClickListener { submitTwoFactor(account) }
        binding.buttonAccountTwoFactorCancel.setOnClickListener { cancelTwoFactor() }
        binding.buttonAccountSignOut.setOnClickListener { confirmSignOut(account) }

        setupTokenName(account)
        setupForumUi(account)
        renderState(account)
        restoreWebLogin(account)
    }

    /**
     * The forum uses its own username/password endpoint and has no Device Code
     * flow, so the browser sign-in block would only lead to an error.
     */
    private fun setupForumUi(account: Account) {
        if (account.kind != Kind.FORUM) return
        binding.buttonAccountWebLogin.visibility = View.GONE
        binding.textAccountWebLoginHint.visibility = View.GONE
        binding.textAccountWebLoginStatus.visibility = View.GONE
    }

    /**
     * Binds the token-name controls (site account only).
     *
     * The label is only used when a personal token is created at sign-in; the
     * app does not display it afterwards. Changing it therefore affects the
     * next login, not the current token.
     */
    private fun setupTokenName(account: Account) {
        if (account.kind != Kind.HOME) {
            binding.checkAccountTokenNameCustom.visibility = View.GONE
            binding.groupAccountTokenName.visibility = View.GONE
            binding.textAccountTokenNamePreview.visibility = View.GONE
            return
        }

        val context = requireContext().applicationContext
        val custom = TokenLabelRepository.isCustom(context, account.id)
        binding.checkAccountTokenNameCustom.isChecked = custom
        binding.inputAccountTokenName.setText(
            TokenLabelRepository.getSuffix(context, account.id).ifBlank {
                TokenLabelRepository.defaultSuffix()
            }
        )
        updateTokenNameUi(account)

        binding.checkAccountTokenNameCustom.setOnCheckedChangeListener { _, checked ->
            TokenLabelRepository.setCustom(context, account.id, checked)
            if (checked && binding.inputAccountTokenName.text.isNullOrBlank()) {
                binding.inputAccountTokenName.setText(TokenLabelRepository.defaultSuffix())
            }
            updateTokenNameUi(account)
        }
        binding.inputAccountTokenName.doAfterTextChanged { editable ->
            TokenLabelRepository.setSuffix(
                context,
                account.id,
                editable?.toString().orEmpty()
            )
            updateTokenNamePreview(account)
        }
    }

    /** Shows the custom suffix field only while the checkbox is on. */
    private fun updateTokenNameUi(account: Account) {
        if (_binding == null) return
        val custom = binding.checkAccountTokenNameCustom.isChecked
        binding.groupAccountTokenName.visibility =
            if (custom) View.VISIBLE else View.GONE
        updateTokenNamePreview(account)
    }

    /** Updates the "will appear as" line with the effective label. */
    private fun updateTokenNamePreview(account: Account) {
        if (_binding == null) return
        val context = requireContext().applicationContext
        val label = TokenLabelRepository.effectiveLabel(context, account.id)
        binding.textAccountTokenNamePreview.text =
            getString(R.string.account_token_name_preview, label)
    }

    /**
     * Starts the Device Code sign-in flow.
     *
     * The site returns an approval URL and a short user code. The app opens
     * the URL in the system browser and polls until the user approves.
     * Backends without this flow (Komari) fall back to opening their web UI,
     * which does not sign the app in.
     */
    private fun openWebLogin(account: Account) {
        // Already waiting for approval: just bring the browser back.
        webLogin?.let {
            if (System.currentTimeMillis() < it.expiresAtMs) {
                openBrowser(it.url)
                return
            }
            stopWebLogin(clearPending = true)
        }
        if (busy) return
        setBusy(true)
        showError(null)
        val context = requireContext().applicationContext
        io.execute {
            val request = AccountRepository.beginWebLogin(context, account.id)
            val fallbackUrl = if (request == null && account.kind == Kind.STATUS) {
                AccountRepository.webLoginUrl(context, account.id)
            } else {
                null
            }
            postToView {
                setBusy(false)
                if (request == null) {
                    if (fallbackUrl != null) {
                        openBrowser(fallbackUrl)
                    } else {
                        showError(R.string.account_error_web_login_unavailable)
                    }
                    return@postToView
                }
                webLogin = request
                showWebLoginWaiting(request)
                openBrowser(request.url)
                schedulePoll(request.intervalMs)
            }
        }
    }

    /** Opens the approval page in the system browser (never a WebView). */
    private fun openBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "No browser for web sign-in", e)
            stopWebLogin(clearPending = true)
            showError(R.string.account_error_no_browser)
        }
    }

    /**
     * Resumes a Device Code flow saved before the app was recreated.
     *
     * The device code is encrypted in SessionStore, so a process death while
     * the browser is in the foreground does not lose the pending approval.
     */
    private fun restoreWebLogin(account: Account) {
        val context = requireContext().applicationContext
        io.execute {
            val pending = AccountRepository.pendingWebLogin(context, account.id)
                ?: return@execute
            if (AccountRepository.isSignedIn(context, account.id)) {
                // A password sign-in or a completed flow made this stale.
                AccountRepository.cancelWebLogin(context, account.id)
                return@execute
            }
            postToView {
                webLogin = pending
                showWebLoginWaiting(pending)
                schedulePoll(pending.intervalMs)
            }
        }
    }

    /** Shows the user code and the waiting actions. */
    private fun showWebLoginWaiting(request: WebLoginRequest) {
        if (_binding == null) return
        binding.textAccountWebLoginStatus.visibility = View.VISIBLE
        binding.textAccountDeviceCodeLabel.visibility = View.VISIBLE
        binding.textAccountDeviceCode.text = request.userCode
        binding.textAccountDeviceCode.visibility = View.VISIBLE
        binding.buttonAccountWebLoginOpen.visibility = View.VISIBLE
        binding.buttonAccountWebLoginCancel.visibility = View.VISIBLE
        binding.buttonAccountWebLogin.isEnabled = false
    }

    /** Hides the user code and the waiting actions. */
    private fun hideWebLoginWaiting() {
        if (_binding == null) return
        binding.textAccountWebLoginStatus.visibility = View.GONE
        binding.textAccountDeviceCodeLabel.visibility = View.GONE
        binding.textAccountDeviceCode.visibility = View.GONE
        binding.buttonAccountWebLoginOpen.visibility = View.GONE
        binding.buttonAccountWebLoginCancel.visibility = View.GONE
        binding.buttonAccountWebLogin.isEnabled = !busy
    }

    /** Schedules one poll after [delayMs]; only one timer is ever armed. */
    private fun schedulePoll(delayMs: Long) {
        if (webLogin == null) return
        pollGeneration++
        val generation = pollGeneration
        pollRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            if (_binding == null || generation != pollGeneration) return@Runnable
            pollOnce(generation)
        }
        pollRunnable = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    /** Polls the device-code endpoint once on the worker thread. */
    private fun pollOnce(generation: Int) {
        if (pollInFlight) return
        val account = boundAccount ?: return
        pollInFlight = true
        val context = requireContext().applicationContext
        io.execute {
            val result = AccountRepository.pollWebLogin(context, account.id)
            postToView {
                pollInFlight = false
                if (generation != pollGeneration) return@postToView
                handlePollResult(account, result)
            }
        }
    }

    /** Reacts to one poll result. */
    private fun handlePollResult(account: Account, result: WebLoginPollResult) {
        AppLog.d(TAG, "Web sign-in poll completed")
        when (result) {
            is WebLoginPollResult.Pending -> schedulePoll(result.intervalMs)
            is WebLoginPollResult.SlowDown -> schedulePoll(result.intervalMs)
            is WebLoginPollResult.Approved -> {
                stopWebLogin(clearPending = false)
                renderState(account)
            }
            WebLoginPollResult.Denied -> {
                stopWebLogin(clearPending = false)
                showError(R.string.account_error_web_login_denied)
            }
            WebLoginPollResult.Expired -> {
                stopWebLogin(clearPending = false)
                showError(R.string.account_error_web_login_expired)
            }
            is WebLoginPollResult.Failed -> {
                if (result.retryable) {
                    schedulePoll(webLogin?.intervalMs ?: DEFAULT_POLL_MS)
                } else {
                    stopWebLogin(clearPending = true)
                    showError(R.string.account_error_web_login_failed)
                }
            }
            WebLoginPollResult.NoPending -> stopWebLogin(clearPending = false)
        }
    }

    /** Stops polling and hides the waiting UI; optionally clears stored state. */
    private fun stopWebLogin(clearPending: Boolean) {
        stopPolling()
        webLogin = null
        hideWebLoginWaiting()
        if (clearPending) {
            val id = accountId ?: return
            val context = requireContext().applicationContext
            io.execute { AccountRepository.cancelWebLogin(context, id) }
        }
    }

    /** Cancels the flow from the UI. */
    private fun cancelWebLogin() {
        if (busy) return
        showError(null)
        stopWebLogin(clearPending = true)
    }

    /** Cancels the timer and invalidates any in-flight poll result. */
    private fun stopPolling() {
        pollGeneration++
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
        pollInFlight = false
    }

    /** Reveals the credential form so the user can type and submit. */
    private fun showForm() {
        if (busy) return
        pendingTwoFactorToken = null
        showError(null)
        showTwoFactorError(null)
        binding.groupAccountTwoFactor.visibility = View.GONE
        binding.groupAccountForm.visibility = View.VISIBLE
        binding.inputAccountUsername.requestFocus()
    }

    /** Collapses the form again, discarding anything typed into it. */
    private fun hideForm() {
        if (busy) return
        clearCredentials()
        showError(null)
        binding.groupAccountForm.visibility = View.GONE
    }

    /**
     * Validates the typed credentials and hands them to the repository.
     *
     * The repository call blocks on network I/O, so it runs on the worker
     * thread; its result decides whether the form closes, the 2FA step opens,
     * or an error message is shown.
     */
    private fun submit(account: Account) {
        if (busy) return

        val username = binding.inputAccountUsername.text?.toString().orEmpty().trim()
        val password = binding.inputAccountPassword.text?.toString().orEmpty()
        if (username.isEmpty() || password.isEmpty()) {
            showError(R.string.account_error_empty_credentials)
            return
        }

        setBusy(true)
        showError(null)
        val context = requireContext().applicationContext
        io.execute {
            val result = if (account.kind == Kind.FORUM) {
                signInForum(context, username, password)
            } else {
                AccountRepository.signIn(context, account.id, username, password)
            }
            AppLog.d(TAG, "Sign-in for account=${account.id} completed")
            postToView {
                setBusy(false)
                // The password is consumed either way: never keep it in memory.
                clearPassword()
                when (result) {
                    is SignInResult.Success -> {
                        binding.groupAccountForm.visibility = View.GONE
                        renderState(account)
                    }
                    is SignInResult.TwoFactorRequired -> handleTwoFactorRequired(result)
                    is SignInResult.Failure -> showError(errorMessage(result))
                }
            }
        }
    }

    /**
     * Forum sign-in with the Flarum token endpoint.
     *
     * The token is persisted by [ForumRepository] in the forum-only encrypted
     * store; it is never written into the main-site session.
     */
    private fun signInForum(
        context: Context,
        username: String,
        password: String
    ): SignInResult {
        return try {
            val user = ForumRepository.login(context, username, password)
            SignInResult.Success(sessionToken = "", username = user.label)
        } catch (e: ForumException) {
            val kind = when {
                e.status == ForumException.LOCAL_FAILURE ->
                    SignInResult.FailureKind.STORAGE_UNAVAILABLE
                e.status == 429 -> SignInResult.FailureKind.TOO_MANY_ATTEMPTS
                e.status in 400..499 -> SignInResult.FailureKind.INVALID_CREDENTIALS
                else -> SignInResult.FailureKind.UNREACHABLE
            }
            SignInResult.Failure(kind)
        } catch (e: Exception) {
            SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }
    }

    /**
     * Shows the TOTP / recovery-code step.
     *
     * A passkey-only account cannot finish here; that is exactly the case the
     * web login button exists for, so the form says so instead of asking for a
     * code the user does not have.
     */
    private fun handleTwoFactorRequired(result: SignInResult.TwoFactorRequired) {
        val canUseCode = result.methods.isEmpty() ||
            result.methods.contains("totp") ||
            result.methods.contains("recovery_code")
        if (!canUseCode) {
            showError(R.string.account_error_two_factor_unavailable)
            return
        }

        pendingTwoFactorToken = result.pendingToken
        binding.groupAccountForm.visibility = View.GONE
        binding.groupAccountTwoFactor.visibility = View.VISIBLE
        binding.inputAccountTwoFactorCode.text = null
        binding.inputAccountTwoFactorCode.requestFocus()
        showTwoFactorError(null)
    }

    /** Verifies the TOTP / recovery code and finishes the sign-in. */
    private fun submitTwoFactor(account: Account) {
        if (busy) return
        val pending = pendingTwoFactorToken ?: run {
            showForm()
            return
        }
        val code = binding.inputAccountTwoFactorCode.text?.toString().orEmpty().trim()
        if (code.isEmpty()) {
            showTwoFactorError(R.string.account_error_empty_two_factor)
            return
        }

        setBusy(true)
        showTwoFactorError(null)
        val context = requireContext().applicationContext
        io.execute {
            val result = AccountRepository.signInTwoFactor(context, account.id, pending, code)
            AppLog.d(TAG, "2FA for account=${account.id} completed")
            postToView {
                setBusy(false)
                clearTwoFactorCode()
                when (result) {
                    is SignInResult.Success -> {
                        pendingTwoFactorToken = null
                        binding.groupAccountTwoFactor.visibility = View.GONE
                        renderState(account)
                    }
                    is SignInResult.Failure -> {
                        val kind = result.kind
                        if (kind == SignInResult.FailureKind.TWO_FACTOR_EXPIRED ||
                            kind == SignInResult.FailureKind.TOO_MANY_ATTEMPTS
                        ) {
                            // The server dropped the pending session: return to
                            // the password step instead of leaving a dead form.
                            pendingTwoFactorToken = null
                            binding.groupAccountTwoFactor.visibility = View.GONE
                            binding.groupAccountForm.visibility = View.VISIBLE
                            showError(errorMessage(result))
                        } else {
                            showTwoFactorError(errorMessage(result))
                        }
                    }
                    is SignInResult.TwoFactorRequired -> handleTwoFactorRequired(result)
                }
            }
        }
    }

    /** Abandons the second step and returns to the password form. */
    private fun cancelTwoFactor() {
        if (busy) return
        pendingTwoFactorToken = null
        clearTwoFactorCode()
        showTwoFactorError(null)
        binding.groupAccountTwoFactor.visibility = View.GONE
        showForm()
    }

    /** Asks before signing out, so a stray tap cannot drop the session. */
    private fun confirmSignOut(account: Account) {
        if (busy) return
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.account_sign_out_confirm_title)
            .setMessage(R.string.account_sign_out_confirm_message)
            .setPositiveButton(R.string.account_sign_out_confirm_yes) { _, _ ->
                signOut(account)
            }
            .setNegativeButton(R.string.account_cancel, null)
            .show()
    }

    /** Signs the account out, invalidating the session on the server first. */
    private fun signOut(account: Account) {
        if (busy) return
        setBusy(true)
        val context = requireContext().applicationContext
        io.execute {
            if (account.kind == Kind.FORUM) {
                ForumRepository.logout(context)
            } else {
                AccountRepository.signOut(context, account.id)
            }
            postToView {
                setBusy(false)
                binding.textAccountProfile.text = ""
                renderState(account)
            }
        }
    }

    /**
     * Runs [block] on the main thread only while the view is still alive.
     *
     * A rotation or a tab switch can destroy the view while the worker is still
     * running; the result is then simply dropped.
     */
    private fun postToView(block: () -> Unit) {
        val root = _binding?.root ?: return
        root.post {
            if (_binding != null) block()
        }
    }

    /** Blocks input while a request is in flight. */
    private fun setBusy(value: Boolean) {
        if (_binding == null) return
        busy = value
        binding.buttonAccountWebLogin.isEnabled = !value && webLogin == null
        binding.buttonAccountWebLoginOpen.isEnabled = !value
        binding.buttonAccountWebLoginCancel.isEnabled = !value
        binding.checkAccountTokenNameCustom.isEnabled = !value
        binding.inputAccountTokenName.isEnabled = !value
        binding.buttonAccountAction.isEnabled = !value
        binding.buttonAccountSubmit.isEnabled = !value
        binding.buttonAccountCancel.isEnabled = !value
        binding.inputAccountUsername.isEnabled = !value
        binding.inputAccountPassword.isEnabled = !value
        binding.buttonAccountTwoFactorSubmit.isEnabled = !value
        binding.buttonAccountTwoFactorCancel.isEnabled = !value
        binding.inputAccountTwoFactorCode.isEnabled = !value
        binding.buttonAccountSignOut.isEnabled = !value
    }

    /** Shows an inline error under the password form, or hides it when null. */
    private fun showError(messageRes: Int?) {
        if (_binding == null) return
        binding.textAccountError.visibility = if (messageRes == null) View.GONE else View.VISIBLE
        if (messageRes != null) binding.textAccountError.setText(messageRes)
    }

    /** Shows an inline error under the two-factor form, or hides it when null. */
    private fun showTwoFactorError(messageRes: Int?) {
        if (_binding == null) return
        binding.textAccountTwoFactorError.visibility =
            if (messageRes == null) View.GONE else View.VISIBLE
        if (messageRes != null) binding.textAccountTwoFactorError.setText(messageRes)
    }

    /** Clears the password as soon as it has been consumed. */
    private fun clearPassword() {
        if (_binding == null) return
        binding.inputAccountPassword.text = null
    }

    /** Clears the 2FA code as soon as it has been consumed. */
    private fun clearTwoFactorCode() {
        if (_binding == null) return
        binding.inputAccountTwoFactorCode.text = null
    }

    /** Clears both credential fields (used when the form is dismissed). */
    private fun clearCredentials() {
        if (_binding == null) return
        binding.inputAccountPassword.text = null
        binding.inputAccountTwoFactorCode.text = null
    }

    /** Maps a failed sign-in to its localized message. */
    private fun errorMessage(result: SignInResult): Int = when (result) {
        is SignInResult.Failure -> when (result.kind) {
            SignInResult.FailureKind.INVALID_CREDENTIALS -> R.string.account_error_invalid_credentials
            SignInResult.FailureKind.PASSWORD_LOGIN_DISABLED -> R.string.account_error_password_login_disabled
            SignInResult.FailureKind.TWO_FACTOR_UNAVAILABLE -> R.string.account_error_two_factor_unavailable
            SignInResult.FailureKind.INVALID_CODE -> R.string.account_error_invalid_code
            SignInResult.FailureKind.TWO_FACTOR_EXPIRED -> R.string.account_error_two_factor_expired
            SignInResult.FailureKind.TOO_MANY_ATTEMPTS -> R.string.account_error_too_many_attempts
            SignInResult.FailureKind.LOGIN_LOCKED -> R.string.account_error_login_locked
            SignInResult.FailureKind.UNREACHABLE -> R.string.account_error_unreachable
            SignInResult.FailureKind.STORAGE_UNAVAILABLE ->
                R.string.forum_login_storage_failed
        }
        // Success / pending never reach the error row; keep the mapping total.
        is SignInResult.Success -> R.string.account_error_unreachable
        is SignInResult.TwoFactorRequired -> R.string.account_error_unreachable
    }

    /**
     * Refreshes the signed-in state, shows either the sign-in actions or the
     * non-private profile, and reloads the profile when needed.
     */
    private fun renderState(account: Account) {
        if (_binding == null) return
        val context = requireContext().applicationContext
        val signedIn = if (account.kind == Kind.FORUM) {
            ForumRepository.isSignedIn(context)
        } else {
            AccountRepository.isSignedIn(context, account.id)
        }
        binding.textAccountState.text = if (signedIn) {
            getString(R.string.account_profile_title)
        } else {
            getString(R.string.account_name_unknown)
        }

        binding.groupAccountSignedOut.visibility = if (signedIn) View.GONE else View.VISIBLE
        binding.groupAccountProfile.visibility = if (signedIn) View.VISIBLE else View.GONE

        if (!signedIn) {
            pendingTwoFactorToken = null
            binding.groupAccountForm.visibility = View.GONE
            binding.groupAccountTwoFactor.visibility = View.GONE
            binding.textAccountProfile.text = ""
            return
        }

        // Signed in: a pending browser approval is no longer relevant.
        stopPolling()
        webLogin = null
        hideWebLoginWaiting()
        showError(null)
        binding.groupAccountForm.visibility = View.GONE
        binding.groupAccountTwoFactor.visibility = View.GONE
        binding.buttonAccountAction.setText(R.string.account_use_password)

        if (account.kind == Kind.FORUM) {
            // The forum profile is just the public display name; the Flarum
            // token itself is never shown.
            val name = ForumRepository.displayName(context)
                .ifBlank { getString(R.string.forum_account_unnamed) }
            binding.textAccountProfile.text =
                getString(R.string.account_profile_username, name)
            return
        }

        accountId?.let { id ->
            io.execute { AccountRepository.cancelWebLogin(context, id) }
        }
        loadProfile(account)
    }

    /** Loads the profile fields shown on the signed-in card. */
    private fun loadProfile(account: Account) {
        binding.textAccountProfile.setText(R.string.account_profile_loading)
        val context = requireContext().applicationContext
        io.execute {
            val profile = AccountRepository.loadProfile(context, account.id)
            postToView {
                if (profile == null) {
                    binding.textAccountProfile.setText(R.string.account_profile_unavailable)
                } else {
                    bindProfile(profile)
                }
            }
        }
    }

    /** Renders only non-private fields: no e-mail, tokens or preferences. */
    private fun bindProfile(profile: AccountProfile) {
        binding.textAccountState.text =
            profile.displayName.ifBlank { profile.username }
        val lines = ArrayList<String>()
        lines.add(getString(R.string.account_profile_username, profile.username))
        if (profile.displayName.isNotBlank() && profile.displayName != profile.username) {
            lines.add(getString(R.string.account_profile_display_name, profile.displayName))
        }
        if (profile.role.isNotBlank()) {
            lines.add(
                getString(R.string.account_profile_role, roleLabel(profile.role))
            )
        }
        profile.createdAt?.let {
            lines.add(getString(R.string.account_profile_created, it))
        }
        profile.lastLoginAt?.let {
            lines.add(getString(R.string.account_profile_last_login, it))
        }
        profile.pgpFingerprint?.let {
            lines.add(getString(R.string.account_profile_pgp_fingerprint, it))
        }
        binding.textAccountProfile.text = lines.joinToString("\n")
    }

    /** Maps the API's role values to localized labels. */
    private fun roleLabel(role: String): String = when (role.lowercase()) {
        "admin" -> getString(R.string.account_role_admin)
        "user" -> getString(R.string.account_role_user)
        "guest" -> getString(R.string.account_role_guest)
        else -> role
    }

    /** Maps an account kind to its localized label. */
    private fun kindLabel(kind: Kind): Int = when (kind) {
        Kind.HOME -> R.string.account_kind_home
        Kind.STATUS -> R.string.account_kind_status
        Kind.FORUM -> R.string.account_kind_forum
    }

    override fun onResume() {
        super.onResume()
        // Returning from the browser: poll immediately instead of waiting for
        // the next interval.
        val pending = webLogin ?: return
        if (System.currentTimeMillis() >= pending.expiresAtMs) {
            stopWebLogin(clearPending = true)
            showError(R.string.account_error_web_login_expired)
            return
        }
        showWebLoginWaiting(pending)
        schedulePoll(0L)
    }

    override fun onStop() {
        super.onStop()
        // Do not poll while the browser (or another screen) is in front; the
        // flow resumes in onResume when the user comes back.
        stopPolling()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopPolling()
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPolling()
        io.shutdownNow()
    }

    companion object {
        private const val TAG = "AccountFragment"

        private const val ARG_ACCOUNT_ID = "account_id"

        /** Fallback poll interval when the server did not provide one. */
        private const val DEFAULT_POLL_MS = 5_000L

        /** Creates a fragment bound to the account with the given [id]. */
        fun newInstance(id: String): AccountFragment = AccountFragment().apply {
            arguments = Bundle().apply { putString(ARG_ACCOUNT_ID, id) }
        }
    }
}
