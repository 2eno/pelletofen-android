package app.pelletofen.data.repo

import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import java.time.Instant

sealed interface Session {
    data object LoggedOut : Session

    data object Demo : Session

    data class Cloud(val email: String) : Session
}

enum class CommandSource { MANUAL, SCHEDULE, WIDGET, TILE }

/** Progress of the last command, shown as "Befehl gesendet … bestätigt". */
data class CommandProgress(
    val id: Long,
    val deviceKey: String,
    val command: StoveCommand,
    val phase: Phase,
    val startedAt: Instant,
    val error: Throwable? = null,
    val eepromOverBudget: Boolean = false,
) {
    enum class Phase { SENDING, ACCEPTED, CONFIRMED, NOT_CONFIRMED, FAILED, REJECTED }

    val isFinished: Boolean get() = phase !in setOf(Phase.SENDING, Phase.ACCEPTED)
}

/** Outcome of a command for callers that need to know (schedules, tests). */
sealed interface CommandResult {
    data class Confirmed(val view: StoveView) : CommandResult

    /** Accepted by the stove ("Cmd") but the new value/state was not seen (yet). */
    data class Unconfirmed(val view: StoveView?) : CommandResult

    data class Rejected(val reason: CommandRejected) : CommandResult

    data class Failed(val error: Throwable) : CommandResult

    /** The command was accepted; confirmation continues in the background (UI commands). */
    data object Accepted : CommandResult
}

data class StoveUiState(
    val session: Session = Session.LoggedOut,
    val devices: List<StoveDevice> = emptyList(),
    val selectedKey: String? = null,
    val map: RegisterMap? = null,
    val reading: StoveReading? = null,
    val view: StoveView? = null,
    val lastSuccess: Instant? = null,
    val refreshing: Boolean = false,
    val error: Throwable? = null,
    val command: CommandProgress? = null,
    val language: String = "ENG",
    val loadingDevices: Boolean = false,
) {
    val selected: StoveDevice? get() = devices.firstOrNull { it.key == selectedKey }

    /** The cloud reports the stove offline, or the last read timed out. */
    val offline: Boolean get() = selected?.isOnline == false || error is StoveException.StoveNotResponding
}

/** Called after every successful or failed read of a stove (history, alerts, widget). */
interface ReadingListener {
    suspend fun onReading(device: StoveDevice, view: StoveView) {}

    suspend fun onReadFailed(device: StoveDevice, error: Throwable) {}
}
