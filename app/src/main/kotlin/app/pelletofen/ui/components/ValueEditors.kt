package app.pelletofen.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pelletofen.R
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.stove.ValueOption
import app.pelletofen.data.settings.TemperatureUnit
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Number input with −/+ and slider. The value is only sent with the apply button, so moving the
 * slider never causes a burst of (EEPROM) writes.
 */
@Composable
fun NumberEditor(
    def: RegisterDef,
    current: BigDecimal,
    unit: TemperatureUnit,
    busy: Boolean,
    tag: String,
    enabled: Boolean = true,
    onApply: (BigDecimal) -> Unit,
) {
    val min = def.setMin ?: return
    val max = def.setMax ?: return
    val step = def.step ?: BigDecimal.ONE
    var draftText by rememberSaveable(def.key, current.toPlainString()) { mutableStateOf(current.toPlainString()) }
    val draft = BigDecimal(draftText)
    val changed = draft.compareTo(current) != 0
    val decreaseLabel = stringResource(R.string.dash_decrease)
    val increaseLabel = stringResource(R.string.dash_increase)
    fun set(v: BigDecimal) {
        draftText = v.coerceIn(min, max).toPlainString()
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { set(draft - step) }, enabled = enabled && draft > min, modifier = Modifier.testTag("${tag}_minus")) {
            Text(
                "−",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics { contentDescription = decreaseLabel },
            )
        }
        Text(
            Units.value(def, draft, unit),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("${tag}_draft"),
            textAlign = TextAlign.Center,
        )
        OutlinedButton(onClick = { set(draft + step) }, enabled = enabled && draft < max, modifier = Modifier.testTag("${tag}_plus")) {
            Text(
                "+",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.clearAndSetSemantics { contentDescription = increaseLabel },
            )
        }
    }
    if ((max - min).divide(step, 0, RoundingMode.DOWN) <= BigDecimal(MAX_SLIDER_STEPS)) {
        Slider(
            value = draft.toFloat(),
            onValueChange = { v ->
                if (v.isFinite()) set((BigDecimal(v.toDouble()) - min).divide(step, 0, RoundingMode.HALF_UP) * step + min)
            },
            enabled = enabled,
            valueRange = min.toFloat()..max.toFloat(),
            modifier = Modifier.semantics { stateDescription = Units.value(def, draft, unit) },
        )
    }
    Text(
        stringResource(R.string.dash_range, Units.value(def, min, unit), Units.value(def, max, unit)),
        style = MaterialTheme.typography.bodySmall,
    )
    if (changed) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onApply(draft) }, enabled = enabled && !busy, modifier = Modifier.testTag("${tag}_apply")) {
                Text(stringResource(R.string.dash_apply, Units.value(def, draft, unit)))
            }
            TextButton(onClick = { draftText = current.toPlainString() }) { Text(stringResource(R.string.action_reset)) }
        }
    }
}

@Composable
fun ChoiceEditor(options: List<ValueOption>, current: BigDecimal?, enabled: Boolean, label: String, tag: String, onSelect: (BigDecimal) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { current != null && it.value.compareTo(current) == 0 }
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = "$label: ${selected?.label ?: "–"}" },
        ) {
            Text(selected?.label ?: current?.toPlainString() ?: "–", modifier = Modifier.weight(1f))
            Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    leadingIcon = { if (option == selected) Icon(Icons.Outlined.Check, contentDescription = null) },
                    onClick = {
                        expanded = false
                        if (option != selected) onSelect(option.value)
                    },
                )
            }
        }
    }
}

private const val MAX_SLIDER_STEPS = 400
