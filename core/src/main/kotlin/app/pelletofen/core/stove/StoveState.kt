package app.pelletofen.core.stove

import java.math.BigDecimal

/** Coarse operating state used for colors, safety checks and notifications. */
enum class StoveState {
    OFF,
    STARTING,
    HEATING,
    IDLE,
    SHUTTING_DOWN,
    ALARM,
    UNKNOWN,
    ;

    val isRunning: Boolean get() = this == STARTING || this == HEATING || this == IDLE
}

/**
 * Classifies the status from its English clear text (`enc_val`, the register map is the source
 * of truth). The status codes differ between register maps, so the number is only used when the
 * map has no text.
 */
object StatusClassifier {
    private val alarmWords = listOf("ALARM", "ALLARM", "MEM.ALM", "MEM ALM", "ALM", "BLOCK", "ERROR", "FAULT")
    private val shutdownWords = listOf("FINAL", "SHUT", "SPEGNIMENTO")
    private val idleWords = listOf("ECO", "STANDBY", "STAND-BY", "STAND BY", "WAITING RESTART", "MODULATION STOP")
    private val offTexts = setOf("OFF", "STOP", "SPENTO", "AUS", "-")
    private val startWords = listOf("START", "IGNITION", "LIGHT", "LOAD", "CHECK", "CONTROL", "FLAME", "WAIT", "PREP", "TEST", "ACCENSIONE")
    private val heatWords = listOf("WORK", "CLEAN", "MODUL", "RUN", "ON", "HEAT", "POWER", "LAVORO").map { Regex("\\b$it") }

    fun classify(code: BigDecimal?, englishText: String?): StoveState {
        val text = englishText?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != code?.toPlainString() }
        if (text == null) return classifyCode(code)
        return when {
            alarmWords.any { text.contains(it) } -> StoveState.ALARM
            text.contains("PELLET") && (text.contains("DEPLET") || text.contains("FINISH") || text.contains("EMPTY")) -> StoveState.ALARM
            text.contains("FAILED") || text.contains("NO SWITCH ON") -> StoveState.ALARM
            shutdownWords.any { text.contains(it) } -> StoveState.SHUTTING_DOWN
            idleWords.any { text.contains(it) } -> StoveState.IDLE
            text in offTexts -> StoveState.OFF
            startWords.any { text.contains(it) } -> StoveState.STARTING
            heatWords.any { it.containsMatchIn(text) } -> StoveState.HEATING
            code != null && code.signum() == 0 -> StoveState.OFF
            else -> StoveState.UNKNOWN
        }
    }

    /** Fallback for maps without clear text (common Micronova codes). */
    fun classifyCode(code: BigDecimal?): StoveState = when (code?.toInt()) {
        null -> StoveState.UNKNOWN
        0 -> StoveState.OFF
        1, 2, 3 -> StoveState.STARTING
        4, 5 -> StoveState.HEATING
        6 -> StoveState.SHUTTING_DOWN
        7 -> StoveState.IDLE
        8, 9, 10, 11 -> StoveState.ALARM
        else -> StoveState.UNKNOWN
    }
}
