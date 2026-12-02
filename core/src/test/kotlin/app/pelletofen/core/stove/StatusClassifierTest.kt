package app.pelletofen.core.stove

import java.math.BigDecimal
import kotlin.test.assertEquals
import org.junit.Test

class StatusClassifierTest {
    private fun c(text: String?, code: Int? = 1) = StatusClassifier.classify(code?.let(::BigDecimal), text)

    @Test fun texts() {
        assertEquals(StoveState.OFF, c("OFF", 0))
        assertEquals(StoveState.OFF, c("Off", 0))
        assertEquals(StoveState.STARTING, c("CHECK UP"))
        assertEquals(StoveState.STARTING, c("LOAD PELLET"))
        assertEquals(StoveState.STARTING, c("AWAITING FLAME"))
        assertEquals(StoveState.STARTING, c("FLAME LIGHT"))
        assertEquals(StoveState.HEATING, c("WORK"))
        assertEquals(StoveState.HEATING, c("On"))
        assertEquals(StoveState.HEATING, c("CLEANING FIRE-POT"))
        assertEquals(StoveState.HEATING, c("PELLET WORKING"))
        assertEquals(StoveState.SHUTTING_DOWN, c("FINAL CLEANING"))
        assertEquals(StoveState.SHUTTING_DOWN, c("Shut Off"))
        assertEquals(StoveState.IDLE, c("ECO STOP"))
        assertEquals(StoveState.IDLE, c("STAND-BY"))
        assertEquals(StoveState.IDLE, c("WAITING RESTART"))
        assertEquals(StoveState.ALARM, c("ALARM"))
        assertEquals(StoveState.ALARM, c("Allarm"))
        assertEquals(StoveState.ALARM, c("MEM.ALM"))
        assertEquals(StoveState.ALARM, c("MEMORY ALARM"))
        assertEquals(StoveState.ALARM, c("PELLETS DEPLETED"))
        assertEquals(StoveState.ALARM, c("IGNITION FAILED"))
        assertEquals(StoveState.UNKNOWN, c("SOMETHING NEW", 42))
    }

    @Test fun codesWithoutText() {
        assertEquals(StoveState.OFF, c(null, 0))
        assertEquals(StoveState.HEATING, c(null, 4))
        assertEquals(StoveState.ALARM, c(null, 10))
        assertEquals(StoveState.UNKNOWN, c(null, null))
    }

    /** Italian/English pairs from 30 maps of the Home Assistant fixtures plus the owner's stove. */
    @Test fun italianTextWinsOverWrongEnglish() {
        val cases = listOf(
            Triple("OFF", "START", 0) to StoveState.OFF,
            Triple("SPENTO", "OFF", 0) to StoveState.OFF,
            Triple("Spenta", "Off", 0) to StoveState.OFF,
            Triple("STAND-BY", "OFF", 7) to StoveState.IDLE,
            Triple("Att. Raffred.", "Stand-by", 10) to StoveState.IDLE,
            Triple("ECO STOP", "ECO STOP", 7) to StoveState.IDLE,
            Triple("ATTESA RIAVVIO", "WAITING RESTART", 1) to StoveState.IDLE,
            Triple("ACCENDE", "START", 1) to StoveState.STARTING,
            Triple("ACCENSIONE", "IGNITION", 1) to StoveState.STARTING,
            Triple("ATTESA FIAMMA", "AWAITING FLAME", 2) to StoveState.STARTING,
            Triple("AVVIO FASE II", "START PHASE II", 3) to StoveState.STARTING,
            Triple("CARICA PELLET", "LOAD PELLET", 2) to StoveState.STARTING,
            Triple("CARICO PELLET", "PELLET LOAD", 1) to StoveState.STARTING,
            Triple("CHECK UP", "CHECK UP", 1) to StoveState.STARTING,
            Triple("CONTROLLO", "CONTROL", 1) to StoveState.STARTING,
            Triple("FUOCO PRESENTE", "FLAME LIGHT", 3) to StoveState.STARTING,
            Triple("FIAMMA PRESENTE", "FLAME LIGHT", 3) to StoveState.STARTING,
            Triple("STABILIZZAZIONE", "FLAME LIGHT", 3) to StoveState.STARTING,
            Triple("PREP. ACC. PELLET", "PELLET LIGHT PREP.", 14) to StoveState.STARTING,
            Triple("PROVA ACC A MANO", "MAN TEST START", 12) to StoveState.STARTING,
            Triple("LAVORO", "WORK", 4) to StoveState.HEATING,
            Triple("LAVORO LEGNA", "WOOD WORKING", 13) to StoveState.HEATING,
            Triple("On", "On", 4) to StoveState.HEATING,
            Triple("PULIZIA BRACIERE", "CLEANING FIRE-POT", 5) to StoveState.HEATING,
            Triple("P. BRACERE", null, 5) to StoveState.HEATING,
            Triple("Pulizia", "Cleaning", 5) to StoveState.HEATING,
            Triple("PULIZIA FINALE", "CLEANING FINAL", 6) to StoveState.SHUTTING_DOWN,
            Triple("PUL. FINALE", null, 6) to StoveState.SHUTTING_DOWN,
            Triple("SPEGNIMENTO", "FINAL CLEANING", 6) to StoveState.SHUTTING_DOWN,
            Triple("Spegnimento", "Shut Off", 6) to StoveState.SHUTTING_DOWN,
            Triple("ALLARME", "ALARM", 8) to StoveState.ALARM,
            Triple("MEM. ALLARME", "Mem. Alarm", 9) to StoveState.ALARM,
            Triple("M. ALLARME", "MEMORY ALARM", 11) to StoveState.ALARM,
            Triple("MEM.ALM", "MEM.ALM", 11) to StoveState.ALARM,
            Triple("ARRESTO", "STOP", 7) to StoveState.OFF,
        )
        cases.forEach { (texts, expected) ->
            val (ita, eng, code) = texts
            assertEquals(expected, StatusClassifier.classify(BigDecimal(code), eng, ita), "$ita / $eng")
        }
        // without an Italian text the English one still counts
        assertEquals(StoveState.IDLE, StatusClassifier.classify(BigDecimal(7), "STAND-BY", null))
        // an unknown Italian text falls back to English
        assertEquals(StoveState.HEATING, StatusClassifier.classify(BigDecimal(4), "WORK", "QUALCOSA"))
    }
}
