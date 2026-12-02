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
 * Classifies the status from its clear text (`enc_val`, the register map is the source of truth).
 * The Italian text is used first: it is the manufacturer's own language and consistent in all
 * known maps, while English translations contain errors (e.g. "START" for off and "OFF" for
 * stand-by in the owner's NEW YORK map, which made the app skip scheduled on/off commands).
 * The status codes differ between register maps, so the number is only used without text.
 */
object StatusClassifier {
    private val alarmWords = listOf("ALARM", "ALLARM", "MEM.ALM", "MEM ALM", "ALM", "BLOCK", "ERROR", "FAULT")
    private val shutdownWords = listOf("FINAL", "SHUT", "SPEGNIMENTO")
    private val idleWords = listOf("ECO", "STANDBY", "STAND-BY", "STAND BY", "WAITING RESTART", "MODULATION STOP")
    private val offTexts = setOf("OFF", "STOP", "SPENTO", "AUS", "-")
    private val startWords = listOf("START", "IGNITION", "LIGHT", "LOAD", "CHECK", "CONTROL", "FLAME", "WAIT", "PREP", "TEST", "ACCENSIONE")
    private val heatWords = listOf("WORK", "CLEAN", "MODUL", "RUN", "ON", "HEAT", "POWER", "LAVORO").map { Regex("\\b$it") }

    private val itaAlarm = listOf("ALLARM", "ALARM", "MEM.ALM", "BLOCCO", "ERRORE")
    private val itaShutdown = listOf("FINALE", "SPEGNIMENTO")
    private val itaIdle = listOf("STAND", "ECO", "RIAVVIO", "RAFFRED", "MODULAZIONE")
    private val itaOff = setOf("SPENTO", "SPENTA", "OFF", "ARRESTO", "-")
    private val itaHeat = listOf("LAVORO", "BRACIERE", "BRACERE", "PULIZIA", "P. BRAC")
    private val itaStart = listOf("ACCEN", "ATTESA", "AVVIO", "CARIC", "CHECK", "CONTROLLO", "FIAMMA", "FUOCO", "PREP", "PROVA", "STABILIZZ", "START")

    /** Italian text first, then English, then the code. */
    fun classify(code: BigDecimal?, englishText: String?, italianText: String? = null): StoveState {
        val italian = italianText?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != code?.toPlainString() }
        val fromItalian = italian?.let(::classifyItalian) ?: StoveState.UNKNOWN
        return if (fromItalian != StoveState.UNKNOWN) fromItalian else classifyEnglish(code, englishText)
    }

    private fun classifyItalian(text: String): StoveState = when {
        itaAlarm.any { text.contains(it) } -> StoveState.ALARM
        itaShutdown.any { text.contains(it) } -> StoveState.SHUTTING_DOWN
        itaIdle.any { text.contains(it) } -> StoveState.IDLE
        text in itaOff -> StoveState.OFF
        text == "ON" || itaHeat.any { text.contains(it) } -> StoveState.HEATING
        itaStart.any { text.contains(it) } -> StoveState.STARTING
        else -> StoveState.UNKNOWN
    }

    private fun classifyEnglish(code: BigDecimal?, englishText: String?): StoveState {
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
