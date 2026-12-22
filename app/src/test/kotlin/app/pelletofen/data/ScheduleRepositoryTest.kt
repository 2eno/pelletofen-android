package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.DayException
import app.pelletofen.core.schedule.ExceptionKind
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.data.db.ScheduleEntryEntity
import app.pelletofen.data.db.ScheduleExceptionEntity
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Contract of [app.pelletofen.data.schedule.ScheduleRepository] with its storage (Room). */
@RunWith(RobolectricTestRunner::class)
class ScheduleRepositoryTest {
    private lateinit var graph: TestGraph
    private val repo get() = graph.schedules
    private val key = "device-a"
    private val monday = LocalDate.of(2026, 1, 5)

    @Before fun setUp() {
        graph = TestGraph()
    }

    @After fun tearDown() = graph.close()

    private fun entry(profileId: Long, enabled: Boolean = true, vararg actions: ScheduleAction = arrayOf(ScheduleAction.Power(true))) = ScheduleEntry(
        id = 0,
        profileId = profileId,
        days = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
        time = LocalTime.of(6, 30),
        actions = actions.toList(),
        enabled = enabled,
    )

    private suspend fun dueOnMonday() = ScheduleCalculator.entriesFor(monday, repo.load(key))

    @Test fun emptyStoreReturnsDefaults() = runBlocking<Unit> {
        val set = repo.load(key)
        assertTrue(set.profiles.isEmpty())
        assertTrue(set.entries.isEmpty())
        assertTrue(set.exceptions.isEmpty())
        assertTrue(repo.deviceKeys().isEmpty())
        assertNull(repo.entry(1))
        assertNull(repo.profile(1))
        assertTrue(dueOnMonday().isEmpty())
    }

    @Test fun saveLoadRoundTrip() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "  Week  ")
        val saved = entry(
            profile,
            actions = arrayOf(
                ScheduleAction.Power(true),
                ScheduleAction.WaterSetpoint(BigDecimal("65.0")),
                ScheduleAction.SetMode("eco_stop_set", "1", true),
            ),
        )
        val id = repo.saveEntry(saved)
        repo.addException(key, DayException(0, monday, ExceptionKind.REPLACE, null, profile, DayOfWeek.SUNDAY, "holiday"))

        val set = repo.load(key)
        assertEquals("Week", set.profiles.single().name)
        assertEquals(saved.copy(id = id, actions = saved.actions), set.entries.single())
        val ex = set.exceptions.single()
        assertEquals(ExceptionKind.REPLACE, ex.kind)
        assertEquals(monday, ex.date)
        assertEquals(DayOfWeek.SUNDAY, ex.replaceDay)
        assertEquals("holiday", ex.note)
        assertEquals(setOf(key), repo.deviceKeys())
        assertEquals(set.entries.single(), repo.entry(id))
        // Other devices see nothing.
        assertTrue(repo.load("other").entries.isEmpty())
    }

    @Test fun updateKeepsIdAndChangesValues() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        val id = repo.saveEntry(entry(profile))
        repo.saveEntry(entry(profile, actions = arrayOf(ScheduleAction.Power(false))).copy(id = id))
        val set = repo.load(key)
        assertEquals(listOf(ScheduleAction.Power(false)), set.entries.single().actions)
        assertEquals(id, set.entries.single().id)
    }

    @Test fun corruptActionsJsonDoesNotCrashAndKeepsEntryButNeverFires() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        for (bad in listOf("", "not json", "[{\"type\":\"power\"", "[{\"type\":\"unknown\"}]", "{}", "null")) {
            graph.db.schedules().insertEntry(ScheduleEntryEntity(profileId = profile, daysMask = 0b1111111, minuteOfDay = 390, actionsJson = bad))
        }
        val set = repo.load(key)
        assertEquals(6, set.entries.size) // nothing dropped silently
        assertTrue(set.entries.all { it.actions.isEmpty() })
        assertTrue(dueOnMonday().isEmpty()) // and none of them would fire
    }

    @Test fun partialActionsJsonKeepsUnknownFieldsTolerant() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        graph.db.schedules().insertEntry(
            ScheduleEntryEntity(profileId = profile, daysMask = 1, minuteOfDay = 60, actionsJson = "[{\"type\":\"power\",\"on\":true,\"future\":1}]"),
        )
        assertEquals(listOf(ScheduleAction.Power(true)), repo.load(key).entries.single().actions)
    }

    @Test fun unparsableSetpointIsLoadedButMarkedInvalid() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        graph.db.schedules().insertEntry(
            ScheduleEntryEntity(profileId = profile, daysMask = 1, minuteOfDay = 60, actionsJson = "[{\"type\":\"water\",\"value\":\"abc\"}]"),
        )
        val action = repo.load(key).entries.single().actions.single()
        assertFalse(action.isValid)
    }

    @Test fun unknownExceptionKindFallsBackToSkip() = runBlocking<Unit> {
        graph.db.schedules().insertException(ScheduleExceptionEntity(deviceKey = key, epochDay = monday.toEpochDay(), profileId = null, kind = "BOGUS"))
        assertEquals(ExceptionKind.SKIP, repo.load(key).exceptions.single().kind)
    }

    @Test fun disabledEntryIsNotActive() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        val id = repo.saveEntry(entry(profile, enabled = false))
        assertEquals(1, repo.load(key).entries.size) // still stored
        assertTrue(dueOnMonday().isEmpty())
        repo.setEntryEnabled(id, true)
        assertEquals(1, dueOnMonday().size)
        repo.setEntryEnabled(id, false)
        assertTrue(dueOnMonday().isEmpty())
    }

    @Test fun pausedProfileIsNotActive() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P", active = false)
        repo.saveEntry(entry(profile))
        assertTrue(dueOnMonday().isEmpty())
        repo.updateProfile(profile, active = true)
        assertEquals(1, dueOnMonday().size)
        repo.updateProfile(profile, active = false)
        assertTrue(dueOnMonday().isEmpty())
        assertEquals(1, repo.load(key).entries.size)
    }

    @Test fun skipDayToggleSuppressesEntries() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        repo.saveEntry(entry(profile))
        assertTrue(repo.toggleSkipDay(key, monday))
        assertTrue(dueOnMonday().isEmpty())
        assertFalse(repo.toggleSkipDay(key, monday))
        assertEquals(1, dueOnMonday().size)
    }

    @Test fun outOfRangeStoredValuesDoNotCrashLoad() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        val good = repo.saveEntry(entry(profile))
        graph.db.schedules().insertEntry(
            ScheduleEntryEntity(profileId = profile, daysMask = 1, minuteOfDay = 5000, actionsJson = "[{\"type\":\"power\",\"on\":true}]"),
        )
        graph.db.schedules().insertEntry(
            ScheduleEntryEntity(profileId = profile, daysMask = 1, minuteOfDay = -1, actionsJson = "[{\"type\":\"power\",\"on\":true}]"),
        )
        graph.db.schedules().insertException(ScheduleExceptionEntity(deviceKey = key, epochDay = Long.MAX_VALUE, profileId = null, kind = "SKIP"))
        graph.db.schedules().insertException(ScheduleExceptionEntity(deviceKey = key, epochDay = 0, profileId = null, kind = "REPLACE", replaceDayOfWeek = 9))
        val set = repo.load(key)
        assertTrue(set.entries.any { it.id == good })
        // A corrupt entry must never fire.
        assertTrue(dueOnMonday().all { it.second.id == good })
    }

    @Test fun corruptReplaceExceptionFailsSafeAndNothingFiresThatDay() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        repo.saveEntry(entry(profile))
        assertEquals(1, dueOnMonday().size)
        graph.db.schedules().insertException(
            ScheduleExceptionEntity(
                deviceKey = key,
                epochDay = monday.toEpochDay(),
                profileId = null,
                kind = "REPLACE",
                replaceProfileId = profile,
                replaceDayOfWeek = 9,
            ),
        )
        val exception = repo.load(key).exceptions.single()
        assertEquals(ExceptionKind.SKIP, exception.kind)
        assertEquals(monday, exception.date)
        assertTrue(dueOnMonday().isEmpty())
    }

    @Test fun corruptProfileSkipExceptionNeverLetsEntryFire() = runBlocking<Unit> {
        val profile = repo.addProfile(key, "P")
        repo.saveEntry(entry(profile))
        graph.db.schedules().insertException(
            ScheduleExceptionEntity(deviceKey = key, epochDay = monday.toEpochDay(), profileId = profile, kind = "SKIP", replaceDayOfWeek = 0),
        )
        assertTrue(dueOnMonday().isEmpty())
    }
}
