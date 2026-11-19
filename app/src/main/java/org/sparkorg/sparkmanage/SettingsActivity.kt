package org.sparkorg.sparkmanage

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivitySettingsBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge

/**
 * Hosts the settings navigation graph.
 *
 * [org.sparkorg.sparkmanage.ui.settings.SettingsFragment] and the instance
 * address editor are fragments that talk to a [androidx.navigation.NavController],
 * so this activity only provides the toolbar and the nav host.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarSettings.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
    }
}
