package app.pelletofen.ui.navigation

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.pelletofen.R
import app.pelletofen.data.repo.Session
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.notify.Notifier
import app.pelletofen.ui.appsettings.AppSettingsScreen
import app.pelletofen.ui.components.CrashReportDialog
import app.pelletofen.ui.dashboard.DashboardScreen
import app.pelletofen.ui.history.HistoryScreen
import app.pelletofen.ui.login.LoginScreen
import app.pelletofen.ui.schedule.EntryEditorScreen
import app.pelletofen.ui.schedule.SchedulesScreen
import app.pelletofen.ui.stove.RegisterBrowserScreen
import app.pelletofen.ui.stove.StoveSettingsScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object DashboardRoute

@Serializable data object SchedulesRoute

@Serializable data object StoveRoute

@Serializable data object HistoryRoute

@Serializable data object SettingsRoute

@Serializable data class RegisterBrowserRoute(val group: String? = null)

@Serializable data class EntryEditorRoute(val profileId: Long, val entryId: Long = 0)

private enum class TopLevel(val route: Any, @StringRes val label: Int, val icon: ImageVector) {
    DASHBOARD(DashboardRoute, R.string.nav_dashboard, Icons.Outlined.Home),
    SCHEDULES(SchedulesRoute, R.string.nav_schedules, Icons.Outlined.CalendarMonth),
    STOVE(StoveRoute, R.string.nav_stove, Icons.Outlined.Tune),
    HISTORY(HistoryRoute, R.string.nav_history, Icons.Outlined.ShowChart),
    SETTINGS(SettingsRoute, R.string.nav_settings_short, Icons.Outlined.Settings),
}

@HiltViewModel
class RootViewModel @Inject constructor(
    repository: StoveRepository,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
) : ViewModel() {
    /** null while the session is being restored. */
    val session = repository.uiState.map { it.session }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Ask once to allow notifications: the permission on Android 13+, the system settings below. */
    val askNotifications = settings.settings.map { !it.notificationPromptShown && !notifier.canPost() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun notificationPromptDone() {
        viewModelScope.launch { settings.update { it.copy(notificationPromptShown = true) } }
    }
}

/** Actions requested from outside (widget, tile, notification). */
enum class ExternalAction { CONFIRM_POWER_TOGGLE, OPEN_SCHEDULES }

@Composable
fun AppRoot(externalAction: ExternalAction?, onExternalActionHandled: () -> Unit, viewModel: RootViewModel = hiltViewModel()) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    CrashReportDialog()
    when (session) {
        null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        Session.LoggedOut -> LoginScreen()
        else -> MainScaffold(externalAction, onExternalActionHandled)
    }
}

@Composable
private fun MainScaffold(externalAction: ExternalAction?, onExternalActionHandled: () -> Unit) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    LaunchedEffect(externalAction) {
        when (externalAction) {
            ExternalAction.OPEN_SCHEDULES -> {
                nav.navigateTopLevel(SchedulesRoute)
                onExternalActionHandled()
            }
            ExternalAction.CONFIRM_POWER_TOGGLE -> nav.navigateTopLevel(DashboardRoute)
            null -> Unit
        }
    }
    NotificationPrompt()
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            TopLevel.entries.forEach { item ->
                val selected = destination?.hierarchy?.any { it.hasRoute(item.route::class) } == true
                item(
                    selected = selected,
                    onClick = { nav.navigateTopLevel(item.route) },
                    icon = { Icon(item.icon, contentDescription = null) },
                    label = { Text(stringResource(item.label)) },
                )
            }
        },
    ) {
        NavHost(navController = nav, startDestination = DashboardRoute) {
            composable<DashboardRoute> {
                DashboardScreen(
                    confirmToggleRequested = externalAction == ExternalAction.CONFIRM_POWER_TOGGLE,
                    onToggleRequestHandled = onExternalActionHandled,
                    onOpenSchedules = { nav.navigateTopLevel(SchedulesRoute) },
                )
            }
            composable<SchedulesRoute> {
                SchedulesScreen(onEditEntry = { profileId, entryId -> nav.navigate(EntryEditorRoute(profileId, entryId)) })
            }
            composable<EntryEditorRoute> { entry ->
                val route = entry.toRoute<EntryEditorRoute>()
                EntryEditorScreen(profileId = route.profileId, entryId = route.entryId, onDone = { nav.popBackStack() })
            }
            composable<StoveRoute> {
                StoveSettingsScreen(onOpenRegisters = { group -> nav.navigate(RegisterBrowserRoute(group)) })
            }
            composable<RegisterBrowserRoute> { entry ->
                RegisterBrowserScreen(group = entry.toRoute<RegisterBrowserRoute>().group, onBack = { nav.popBackStack() })
            }
            composable<HistoryRoute> { HistoryScreen() }
            composable<SettingsRoute> { AppSettingsScreen() }
        }
    }
}

private fun NavHostController.navigateTopLevel(route: Any) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
internal fun NotificationPrompt(viewModel: RootViewModel = hiltViewModel()) {
    val ask by viewModel.askNotifications.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.notificationPromptDone() }
    val context = LocalContext.current
    if (!ask) return
    AlertDialog(
        onDismissRequest = viewModel::notificationPromptDone,
        icon = { Icon(Icons.Outlined.Notifications, contentDescription = null) },
        title = { Text(stringResource(R.string.notification_prompt_title)) },
        text = { Text(stringResource(R.string.notification_prompt_text)) },
        confirmButton = {
            TextButton(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    Notifier.openSystemSettings(context)
                    viewModel.notificationPromptDone()
                }
            }) { Text(stringResource(R.string.perm_allow)) }
        },
        dismissButton = { TextButton(onClick = viewModel::notificationPromptDone) { Text(stringResource(R.string.notification_prompt_later)) } },
    )
}
