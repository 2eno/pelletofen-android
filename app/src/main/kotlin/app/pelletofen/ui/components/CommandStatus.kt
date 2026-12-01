package app.pelletofen.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pelletofen.R
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.stove.StoveKeys
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.settings.TemperatureUnit

/** "Befehl gesendet … bestätigt" line for the last command. */
@Composable
fun CommandStatus(progress: CommandProgress, unit: TemperatureUnit, onDismiss: () -> Unit) {
    val label = commandLabel(progress.command, unit)
    val (icon, text) = when (progress.phase) {
        CommandProgress.Phase.SENDING -> null to stringResource(R.string.cmd_sending, label)
        CommandProgress.Phase.ACCEPTED -> null to stringResource(R.string.cmd_accepted, label)
        CommandProgress.Phase.CONFIRMED -> Icons.Outlined.CheckCircle to stringResource(R.string.cmd_confirmed, label)
        CommandProgress.Phase.NOT_CONFIRMED -> Icons.Outlined.WarningAmber to stringResource(R.string.cmd_not_confirmed, label)
        CommandProgress.Phase.FAILED, CommandProgress.Phase.REJECTED ->
            Icons.Outlined.ErrorOutline to stringResource(R.string.cmd_failed, label, progress.error?.let { errorText(it) } ?: "")
    }
    HorizontalDivider()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("command_status"),
    ) {
        if (icon == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(icon, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (progress.isFinished) {
            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_close)) }
        }
    }
    if (progress.eepromOverBudget) {
        Text(stringResource(R.string.cmd_eeprom_over_budget), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun commandLabel(command: StoveCommand, unit: TemperatureUnit): String = when (command) {
    StoveCommand.TurnOn -> stringResource(R.string.action_turn_on)
    StoveCommand.TurnOff -> stringResource(R.string.action_turn_off)
    is StoveCommand.SetClock -> stringResource(R.string.cmd_clock)
    is StoveCommand.SetValues -> command.values.map { commandLabel(it, unit) }.joinToString(", ")
    is StoveCommand.SetValue -> when {
        command.key.startsWith("temp_") -> stringResource(R.string.cmd_setpoint, Units.temperature(command.value, unit))
        command.key == StoveKeys.POWER_SET || command.key == StoveKeys.POWER_WOOD_SET ->
            stringResource(R.string.cmd_power, command.value.stripTrailingZeros().toPlainString())
        else -> "${command.key} = ${command.value.stripTrailingZeros().toPlainString()}"
    }
}
