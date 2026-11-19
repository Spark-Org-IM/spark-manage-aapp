package org.sparkorg.sparkmanage

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityStatusBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge

/**
 * Hosts the status navigation graph (node list and node detail).
 *
 * The status pages come from the feature extracted out of the consumer app;
 * the node poll interval is configurable in Settings.
 */
class StatusActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStatusBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarStatus.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
    }
}
