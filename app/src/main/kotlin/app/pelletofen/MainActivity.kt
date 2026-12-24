package app.pelletofen

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.ui.navigation.AppRoot
import app.pelletofen.ui.navigation.ExternalAction
import app.pelletofen.ui.theme.PelletTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settingsRepository: SettingsRepository

    private var externalAction by mutableStateOf<ExternalAction?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Recreation and relaunch from recents deliver the old intent again; it was already handled.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) handleIntent(intent)
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
            PelletTheme(themeMode = settings.themeMode, dynamicColor = settings.dynamicColor) {
                AppRoot(externalAction = externalAction, onExternalActionHandled = { externalAction = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        externalAction = when (intent?.action) {
            ACTION_CONFIRM_TOGGLE -> ExternalAction.CONFIRM_POWER_TOGGLE
            ACTION_OPEN_SCHEDULES -> ExternalAction.OPEN_SCHEDULES
            else -> externalAction
        }
    }

    companion object {
        const val ACTION_CONFIRM_TOGGLE = "app.pelletofen.action.CONFIRM_TOGGLE"
        const val ACTION_OPEN_SCHEDULES = "app.pelletofen.action.OPEN_SCHEDULES"
    }
}
