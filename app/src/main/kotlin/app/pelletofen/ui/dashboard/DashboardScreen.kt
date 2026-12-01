package app.pelletofen.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pelletofen.R
import app.pelletofen.ui.components.Units
import app.pelletofen.ui.components.errorText
import app.pelletofen.ui.components.stateColors
import app.pelletofen.ui.components.stateLabel

@Suppress("UnusedParameter") // used from milestone 3
@Composable
fun DashboardScreen(
    confirmToggleRequested: Boolean,
    onToggleRequestHandled: () -> Unit,
    onOpenSchedules: () -> Unit,
    viewModel: DashboardViewModel = hiltViewModel(),
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    LaunchedEffect(ui.selectedKey) { if (ui.selectedKey != null) viewModel.refresh() }
    PullToRefreshBox(isRefreshing = ui.refreshing, onRefresh = viewModel::refresh, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(ui.selected?.name ?: stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            val view = ui.view
            if (view != null) {
                val (container, content) = stateColors(view.state)
                Card(
                    colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stateLabel(view.state), style = MaterialTheme.typography.titleMedium)
                        Text(view.statusText ?: "–", style = MaterialTheme.typography.headlineMedium)
                    }
                }
                Text(stringResource(R.string.dash_water) + ": " + Units.temperature(view.waterTemperature?.value, settings.temperatureUnit))
                Text(
                    stringResource(R.string.dash_water_setpoint) + ": " +
                        Units.temperature(view.waterSetpoint?.value, settings.temperatureUnit),
                )
                Text(stringResource(R.string.dash_power_level) + ": " + (view.powerLevelText ?: "–"))
                Text(
                    stringResource(R.string.dash_flue) + ": " + Units.temperature(view.flueGasTemperature?.value, settings.temperatureUnit),
                )
            }
            ui.error?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
        }
    }
}
