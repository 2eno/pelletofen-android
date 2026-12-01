package app.pelletofen.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.pelletofen.R
import app.pelletofen.core.backend.StoveDevice

/** Top bar with the stove selection (if the account has several stoves), model and serial number. */
@Composable
fun StoveTopBar(
    title: String,
    devices: List<StoveDevice>,
    selected: StoveDevice?,
    onSelect: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    TopAppBar(
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            }
        },
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                if (selected != null) {
                    if (devices.size > 1) {
                        TextButton(onClick = { open = true }) {
                            Text(deviceSubtitle(selected), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Outlined.ArrowDropDown, contentDescription = stringResource(R.string.device_select))
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            devices.forEach { d ->
                                DropdownMenuItem(
                                    text = { Text(deviceSubtitle(d)) },
                                    leadingIcon = { if (d.key == selected.key) Icon(Icons.Outlined.Check, contentDescription = null) },
                                    onClick = {
                                        open = false
                                        onSelect(d.key)
                                    },
                                )
                            }
                        }
                    } else {
                        Text(deviceSubtitle(selected), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        actions = actions,
    )
}

@Composable
fun deviceSubtitle(d: StoveDevice): String = listOfNotNull(
    d.name,
    d.productName,
    d.serial?.let { stringResource(R.string.device_serial, it) },
).joinToString(" · ")
