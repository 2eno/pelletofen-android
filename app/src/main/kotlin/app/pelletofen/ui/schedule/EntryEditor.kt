package app.pelletofen.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.pelletofen.R
import app.pelletofen.core.register.RegisterDef
import app.pelletofen.core.schedule.ActionType
import app.pelletofen.core.schedule.ConflictDetector
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleConflict
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.schedule.ScheduleIssue
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.core.schedule.ScheduleTargets
import app.pelletofen.core.schedule.ScheduleValidator
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.schedule.ScheduleRunner
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.ui.components.Units
import app.pelletofen.work.AlarmScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PowerChoice { NONE, ON, OFF }

/** Editable state of one entry. Values are °C (register values), the UI converts for display. */
data class EntryDraft(
    val id: Long = 0,
    val profileId: Long = 0,
    val time: LocalTime = LocalTime.of(6, 0),
    val days: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
    val power: PowerChoice = PowerChoice.ON,
    val water: BigDecimal? = null,
    val level: BigDecimal? = null,
    val room: BigDecimal? = null,
    /** Operating mode registers to set (key → value); expert registers, confirmed when saving. */
    val modes: Map<String, BigDecimal> = emptyMap(),
    val enabled: Boolean = true,
) {
    fun toEntry(): ScheduleEntry = ScheduleEntry(
        id = id,
        profileId = profileId,
        days = days,
        time = time,
        actions = listOfNotNull(
            when (power) {
                PowerChoice.ON -> ScheduleAction.Power(true)
                PowerChoice.OFF -> ScheduleAction.Power(false)
                PowerChoice.NONE -> null
            },
            water?.let { ScheduleAction.WaterSetpoint(it) },
            level?.let { ScheduleAction.PowerLevel(it) },
            room?.let { ScheduleAction.RoomSetpoint(it) },
        ) + modes.entries.sortedBy { it.key }.map { (key, value) -> ScheduleAction.SetMode(key, value, expert = true) },
        enabled = enabled,
    )

    companion object {
        fun of(e: ScheduleEntry) = EntryDraft(
            id = e.id,
            profileId = e.profileId,
            time = e.time,
            days = e.days,
            power = e.actions.filterIsInstance<ScheduleAction.Power>().firstOrNull()?.let {
                if (it.on) PowerChoice.ON else PowerChoice.OFF
            } ?: PowerChoice.NONE,
            water = e.actions.filterIsInstance<ScheduleAction.WaterSetpoint>().firstOrNull()?.decimal,
            level = e.actions.filterIsInstance<ScheduleAction.PowerLevel>().firstOrNull()?.decimal,
            room = e.actions.filterIsInstance<ScheduleAction.RoomSetpoint>().firstOrNull()?.decimal,
            modes = e.actions.filterIsInstance<ScheduleAction.SetMode>().mapNotNull { m -> m.decimal?.let { d -> m.key to d } }.toMap(),
            enabled = e.enabled,
        )
    }
}

data class EntryEditorUi(
    val draft: EntryDraft = EntryDraft(),
    val profileName: String = "",
    val targets: ScheduleTargets? = null,
    val view: StoveView? = null,
    val set: ScheduleSet = ScheduleSet(emptyList(), emptyList()),
    val settings: AppSettings = AppSettings(),
    val loaded: Boolean = false,
    val saved: Boolean = false,
) {
    val issues: List<ScheduleIssue> get() = targets?.let { ScheduleValidator.validate(draft.toEntry(), it) } ?: emptyList()
    val conflicts: List<ScheduleConflict> get() = ConflictDetector.conflictsFor(draft.toEntry(), set)
}

@HiltViewModel
class EntryEditorViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val schedules: ScheduleRepository,
    private val runner: ScheduleRunner,
    private val repository: StoveRepository,
    private val settings: SettingsRepository,
    private val alarms: AlarmScheduler,
) : ViewModel() {
    private val profileId: Long = savedState["profileId"] ?: 0
    private val entryId: Long = savedState["entryId"] ?: 0
    private val _state = MutableStateFlow(EntryEditorUi())
    val state: StateFlow<EntryEditorUi> = _state.asStateFlow()

    init {
        viewModelScope.launch { load(profileId, entryId) }
    }

    suspend fun load(profileId: Long, entryId: Long) {
        val profile = schedules.profile(profileId)
        val stove = repository.state
        val map = stove.map
        val targets = map?.let { ScheduleTargets.resolve(it, stove.reading) }
        val existing = if (entryId != 0L) schedules.entry(entryId) else null
        val draft = existing?.let { EntryDraft.of(it) } ?: EntryDraft(
            profileId = profileId,
            water = null,
        )
        _state.value = EntryEditorUi(
            draft = draft,
            profileName = profile?.name ?: "",
            targets = targets,
            view = stove.view,
            set = profile?.let { schedules.load(it.deviceKey) } ?: ScheduleSet(emptyList(), emptyList()),
            settings = settings.current(),
            loaded = true,
        )
    }

    fun update(transform: (EntryDraft) -> EntryDraft) = _state.update { it.copy(draft = transform(it.draft)) }

    fun save() {
        val ui = _state.value
        if (ui.issues.isNotEmpty()) return
        viewModelScope.launch {
            runner.change { schedules.saveEntry(ui.draft.toEntry()) }
            alarms.reschedule()
            _state.update { it.copy(saved = true) }
        }
    }

    fun delete() {
        val id = _state.value.draft.id
        viewModelScope.launch {
            if (id != 0L) runner.change { schedules.deleteEntry(id) }
            alarms.reschedule()
            _state.update { it.copy(saved = true) }
        }
    }
}

@Composable
@Suppress("UnusedParameter") // ids come from the SavedStateHandle
fun EntryEditorScreen(profileId: Long, entryId: Long, onDone: () -> Unit, viewModel: EntryEditorViewModel = hiltViewModel()) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    if (ui.saved) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onDone() }
    }
    EntryEditorContent(ui, viewModel::update, viewModel::save, viewModel::delete, onDone, isNew = ui.draft.id == 0L)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EntryEditorContent(
    ui: EntryEditorUi,
    onUpdate: ((EntryDraft) -> EntryDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    isNew: Boolean,
) {
    val draft = ui.draft
    val unit = ui.settings.temperatureUnit
    var pickTime by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmModes by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                title = { Text(stringResource(if (isNew) R.string.entry_new_title else R.string.entry_edit_title, ui.profileName)) },
                actions = {
                    if (!isNew) {
                        IconButton(onClick = {
                            confirmDelete = true
                        }) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.action_delete)) }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!ui.loaded) return@Column
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.entry_time), style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { pickTime = true }, modifier = Modifier.testTag("entry_time")) {
                        Text(draft.time.toString(), style = MaterialTheme.typography.headlineMedium)
                    }
                    Text(stringResource(R.string.entry_days), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        DayOfWeek.entries.forEach { d ->
                            FilterChip(
                                selected = d in draft.days,
                                onClick = { onUpdate { it.copy(days = if (d in it.days) it.days - d else it.days + d) } },
                                label = { Text(dayShort(d)) },
                                modifier = Modifier.testTag("day_${d.name}"),
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        AssistChip(onClick = {
                            onUpdate { it.copy(days = DayOfWeek.entries.take(5).toSet()) }
                        }, label = { Text(stringResource(R.string.days_workdays)) })
                        AssistChip(onClick = {
                            onUpdate { it.copy(days = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) }
                        }, label = { Text(stringResource(R.string.days_weekend)) })
                        AssistChip(onClick = { onUpdate { it.copy(days = DayOfWeek.entries.toSet()) } }, label = { Text(stringResource(R.string.days_daily)) })
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.entry_power), style = MaterialTheme.typography.titleMedium)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        PowerChoice.entries.forEachIndexed { i, c ->
                            SegmentedButton(
                                selected = draft.power == c,
                                onClick = { onUpdate { it.copy(power = c) } },
                                shape = SegmentedButtonDefaults.itemShape(i, PowerChoice.entries.size),
                                label = {
                                    Text(
                                        stringResource(
                                            when (c) {
                                                PowerChoice.NONE -> R.string.entry_power_none
                                                PowerChoice.ON -> R.string.action_on_short
                                                PowerChoice.OFF -> R.string.action_off_short
                                            },
                                        ),
                                    )
                                },
                                modifier = Modifier.testTag("power_${c.name}"),
                            )
                        }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.entry_temperatures), style = MaterialTheme.typography.titleMedium)
                    ValueAction(
                        label = stringResource(R.string.entry_water),
                        def = ui.targets?.water,
                        value = draft.water,
                        default = ui.view?.waterSetpoint?.value,
                        unit = unit,
                        tag = "water",
                    ) { v -> onUpdate { it.copy(water = v) } }
                    if (ui.targets?.room != null) {
                        ValueAction(
                            label = stringResource(R.string.entry_room),
                            def = ui.targets.room,
                            value = draft.room,
                            default = ui.view?.roomSetpoint?.value,
                            unit = unit,
                            tag = "room",
                            h2oSpecial = true,
                        ) { v -> onUpdate { it.copy(room = v) } }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.entry_mode), style = MaterialTheme.typography.titleMedium)
                    LevelAction(ui, draft.level) { v -> onUpdate { it.copy(level = v) } }
                    ModeActions(ui, draft.modes) { key, value ->
                        onUpdate {
                            it.copy(
                                modes = if (value ==
                                    null
                                ) {
                                    it.modes - key
                                } else {
                                    it.modes + (key to value)
                                },
                            )
                        }
                    }
                }
            }
            Problems(ui, unit)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (draft.modes.isEmpty()) onSave() else confirmModes = true },
                    enabled = ui.issues.isEmpty(),
                    modifier = Modifier.testTag("entry_save"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
                TextButton(onClick = onBack) { Text(stringResource(R.string.action_cancel)) }
            }
        }
    }
    if (pickTime) {
        val state = rememberTimePickerState(draft.time.hour, draft.time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = {
                    onUpdate { it.copy(time = LocalTime.of(state.hour, state.minute)) }
                    pickTime = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (confirmModes) {
        AlertDialog(
            onDismissRequest = { confirmModes = false },
            icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.entry_mode_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    draft.modes.forEach { (key, value) ->
                        val def = ui.targets?.modes?.firstOrNull { it.key == key }
                        val language = ui.settings.language
                        val old = ui.view?.reading?.value(key)?.let { def?.describe(it, language) ?: it.toPlainString() } ?: "–"
                        val new = def?.describe(value, language) ?: value.toPlainString()
                        Text("${def?.name ?: key} ($key)", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(stringResource(R.string.expert_write_old, old) + "  →  " + stringResource(R.string.expert_write_new, new))
                    }
                    Text(stringResource(R.string.entry_mode_confirm_text), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmModes = false
                        onSave()
                    },
                    modifier = Modifier.testTag("entry_mode_confirm"),
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { confirmModes = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.entry_delete_title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ValueAction(
    label: String,
    def: RegisterDef?,
    value: BigDecimal?,
    default: BigDecimal?,
    unit: TemperatureUnit,
    tag: String,
    h2oSpecial: Boolean = false,
    onChange: (BigDecimal?) -> Unit,
) {
    fun show(v: BigDecimal) = if (h2oSpecial) Units.roomSetpoint(v, unit) else Units.temperature(v, unit)
    val min = def?.setMin
    val max = def?.setMax
    val step = def?.step ?: BigDecimal.ONE
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = value != null,
            enabled = def != null,
            onCheckedChange = { checked -> onChange(if (checked) (default ?: min ?: BigDecimal.ZERO).coerce(min, max) else null) },
            modifier = Modifier.testTag("${tag}_enabled"),
        )
        Text(label, modifier = Modifier.weight(1f))
        if (def == null) Text(stringResource(R.string.entry_not_supported), style = MaterialTheme.typography.bodySmall)
    }
    if (value != null && def != null) {
        val decreaseLabel = stringResource(R.string.dash_decrease)
        val increaseLabel = stringResource(R.string.dash_increase)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                onChange((value - step).coerce(min, max))
            }, enabled = min == null || value > min, modifier = Modifier.testTag("${tag}_minus")) {
                Text("−", modifier = Modifier.clearAndSetSemantics { contentDescription = decreaseLabel })
            }
            Text(show(value), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("${tag}_value"))
            OutlinedButton(onClick = {
                onChange((value + step).coerce(min, max))
            }, enabled = max == null || value < max, modifier = Modifier.testTag("${tag}_plus")) {
                Text("+", modifier = Modifier.clearAndSetSemantics { contentDescription = increaseLabel })
            }
        }
        if (min != null && max != null) {
            Text(stringResource(R.string.dash_range, show(min), show(max)), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelAction(ui: EntryEditorUi, value: BigDecimal?, onChange: (BigDecimal?) -> Unit) {
    val def = ui.targets?.power
    val options = def?.let { d -> ui.view?.options(d) ?: StoveView.optionsWithoutReading(d, ui.settings.language) }.orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = value != null,
            enabled = options.isNotEmpty(),
            onCheckedChange = { checked -> onChange(if (checked) ui.view?.powerLevel ?: options.firstOrNull()?.value else null) },
            modifier = Modifier.testTag("level_enabled"),
        )
        Text(stringResource(R.string.entry_level), modifier = Modifier.weight(1f))
        if (options.isEmpty()) Text(stringResource(R.string.entry_not_supported), style = MaterialTheme.typography.bodySmall)
    }
    if (value != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { o ->
                FilterChip(selected = o.value.compareTo(value) == 0, onClick = {
                    onChange(o.value)
                }, label = { Text(o.label) }, modifier = Modifier.testTag("level_${o.label}"))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeActions(ui: EntryEditorUi, values: Map<String, BigDecimal>, onChange: (String, BigDecimal?) -> Unit) {
    val modes = ui.targets?.modes.orEmpty()
    if (modes.isEmpty()) {
        Text(stringResource(R.string.entry_modes_none), style = MaterialTheme.typography.bodySmall)
        return
    }
    val expert = ui.settings.expertMode
    if (!expert) Text(stringResource(R.string.entry_modes_expert_hint), style = MaterialTheme.typography.bodySmall)
    modes.forEach { def ->
        val selected = values[def.key]
        Text(def.name ?: def.key, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = selected == null,
                onClick = { onChange(def.key, null) },
                label = { Text(stringResource(R.string.entry_power_none)) },
            )
            def.options(ui.settings.language).forEach { (value, text) ->
                FilterChip(
                    selected = selected?.compareTo(value) == 0,
                    onClick = { onChange(def.key, value) },
                    enabled = expert || selected != null,
                    label = { Text(text) },
                    modifier = Modifier.testTag("mode_${def.key}_${value.toPlainString()}"),
                )
            }
        }
    }
}

@Composable
private fun Problems(ui: EntryEditorUi, unit: TemperatureUnit) {
    val messages = ui.issues.map { issueText(it, unit) } + ui.conflicts.map { c ->
        stringResource(
            if (c.sameMinute) R.string.entry_conflict_same else R.string.entry_conflict_near,
            dayLong(c.day),
            c.time.toString(),
            c.entries.filter { it.second.id != ui.draft.id || ui.draft.id == 0L }.joinToString(", ") { it.first.name },
        )
    }
    if (messages.isEmpty()) return
    Card(Modifier.fillMaxWidth().testTag("entry_problems")) {
        Column(Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            messages.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun issueText(issue: ScheduleIssue, unit: TemperatureUnit): String = when (issue) {
    ScheduleIssue.NoDays -> stringResource(R.string.issue_no_days)
    ScheduleIssue.NoActions -> stringResource(R.string.issue_no_actions)
    is ScheduleIssue.NotSupported -> stringResource(R.string.issue_not_supported, typeLabel(issue.type))
    is ScheduleIssue.OutOfRange -> stringResource(
        R.string.issue_range,
        typeLabel(issue.type),
        if (issue.type == ActionType.POWER_LEVEL) issue.min.toPlainString() else Units.temperature(issue.min, unit),
        if (issue.type == ActionType.POWER_LEVEL) issue.max.toPlainString() else Units.temperature(issue.max, unit),
    )
    is ScheduleIssue.InvalidValue -> stringResource(R.string.issue_invalid_value, typeLabel(issue.type))
    is ScheduleIssue.InvalidStep -> stringResource(R.string.issue_step, typeLabel(issue.type), issue.step.toPlainString())
}

@Composable
private fun typeLabel(type: ActionType): String = stringResource(
    when (type) {
        ActionType.POWER -> R.string.entry_power
        ActionType.WATER_SETPOINT -> R.string.entry_water
        ActionType.POWER_LEVEL -> R.string.entry_level
        ActionType.ROOM_SETPOINT -> R.string.entry_room
        ActionType.MODE -> R.string.entry_mode
    },
)
