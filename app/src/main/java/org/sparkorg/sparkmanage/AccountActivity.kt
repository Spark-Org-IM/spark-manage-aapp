package org.sparkorg.sparkmanage

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.commit
import com.google.android.material.tabs.TabLayout
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAccountBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge

/**
 * Standalone screen that hosts one tab per account.
 *
 * The tabs are tap-only: there is no swipe gesture and no ViewPager2
 * dependency. Each tab shows an [AccountFragment] bound to a single account.
 *
 * Browser sign-in uses Device Code (RFC 8628): the browser approval page is
 * opened by the fragment, and the fragment polls the server. No intent filter
 * or exported activity is needed, so this screen stays internal to the app.
 */
class AccountActivity : AppCompatActivity() {

    companion object {
        const val TAG = "AccountActivity"

        /** Key of the fragment currently shown in [container_account]. */
        const val STATE_SELECTED_INDEX = "selected_index"

        /** Tag prefix used to find an already-created fragment. */
        const val FRAGMENT_TAG_PREFIX = "account_tab_"

        /**
         * Optional account id to open directly (used by the instance address
         * page's "go to Account" action for a conflicting login).
         */
        const val EXTRA_ACCOUNT_ID = "extra_account_id"
    }

    private lateinit var binding: ActivityAccountBinding

    private val accounts by lazy { AccountRepository.getAccounts(applicationContext) }

    /** Index of the tab currently displayed. Restored across recreation. */
    private var selectedIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep language and theme consistent with the rest of the app.
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)

        // The logging gate reads a preference, so bind it before any log call.
        AppLog.init(applicationContext)

        binding = ActivityAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        selectedIndex = savedInstanceState?.getInt(STATE_SELECTED_INDEX) ?: 0
        if (savedInstanceState == null) {
            val requestedId = intent?.getStringExtra(EXTRA_ACCOUNT_ID)
            val requestedIndex = accounts.indexOfFirst { it.id == requestedId }
            if (requestedIndex >= 0) selectedIndex = requestedIndex
        }

        binding.toolbarAccount.setNavigationOnClickListener { finish() }

        buildTabs()
        showTab(selectedIndex)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SELECTED_INDEX, selectedIndex)
    }

    /** Creates one tab per configured account and wires the selection change. */
    private fun buildTabs() {
        val tabLayout = binding.tabAccount
        tabLayout.removeAllTabs()

        accounts.forEachIndexed { index, account ->
            val title = if (account.displayName.isBlank()) {
                getString(R.string.account_tab_default, index + 1)
            } else {
                account.displayName
            }
            tabLayout.addTab(tabLayout.newTab().setText(title))
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showTab(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    /**
     * Swaps the visible fragment for [index].
     *
     * Fragments are added lazily and kept alive afterwards (attach/detach), so
     * switching tabs does not rebuild the card each time.
     */
    private fun showTab(index: Int) {
        val account = accounts.getOrNull(index)
        if (account == null) {
            AppLog.w(TAG, "showTab: no account at index=$index")
            return
        }
        selectedIndex = index

        val tag = FRAGMENT_TAG_PREFIX + account.id
        supportFragmentManager.commit {
            setReorderingAllowed(true)

            accounts.forEachIndexed { i, other ->
                val existing = supportFragmentManager.findFragmentByTag(
                    FRAGMENT_TAG_PREFIX + other.id
                )
                if (existing != null) {
                    if (i == index) attach(existing) else detach(existing)
                }
            }

            // The target fragment does not exist yet: create it now.
            if (supportFragmentManager.findFragmentByTag(tag) == null) {
                add(
                    R.id.container_account,
                    AccountFragment.newInstance(account.id),
                    tag
                )
            }
        }
    }
}
