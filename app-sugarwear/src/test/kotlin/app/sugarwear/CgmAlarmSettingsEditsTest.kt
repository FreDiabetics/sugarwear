package app.sugarwear

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CgmAlarmSettingsEditsTest {
    private fun baseline() = SugarWearAlarmDefaults.defaultSettings()

    @Test
    fun `deleting the secondary profile clears its data and keeps the primary settings`() {
        val primary = applyCgmAlarmSettingsEdit(baseline(), CgmAlarmSettingsEdit.Threshold(SugarWearAlarmType.HIGH, 190.0))
        val enabled = applyCgmAlarmSettingsEdit(primary, CgmAlarmSettingsEdit.Schedule(SugarWearAlarmSchedule(weekdays = setOf(1))))
        val named = applyCgmAlarmSettingsEdit(enabled, CgmAlarmSettingsEdit.ProfileName(SugarWearAlarmProfile.NIGHT, "Schlaf"))
        val deleted = applyCgmAlarmSettingsEdit(named, CgmAlarmSettingsEdit.DeleteSecondaryProfile)
        assertFalse(deleted.secondaryProfileEnabled)
        assertFalse(deleted.scheduleEnabled)
        assertEquals(SugarWearAlarmSchedule(), deleted.schedule)
        assertEquals(SugarWearAlarmProfile.DAY, deleted.manualProfile)
        assertNull(deleted.nightRules)
        assertFalse(SugarWearAlarmProfile.NIGHT in deleted.profileNames)
        assertEquals(primary.rules, deleted.rules)
    }

    @Test
    fun `profile names and exact quiet durations survive serialization`() {
        val now = 1_000L
        val named = applyCgmAlarmSettingsEdit(baseline(), CgmAlarmSettingsEdit.ProfileName(SugarWearAlarmProfile.NIGHT, "Schlaf"))
        val quiet = applyCgmAlarmSettingsEdit(named, CgmAlarmSettingsEdit.SetQuietMode(SugarWearQuietMode.VIBRATE, true, minutes = 59), now = now)
        val restored = Json.decodeFromString<SugarWearAlarmSettings>(Json.encodeToString(quiet))
        assertEquals("Primär", restored.profileName(SugarWearAlarmProfile.DAY))
        assertEquals("Schlaf", restored.profileName(SugarWearAlarmProfile.NIGHT))
        assertEquals(59, restored.quietModeDurationMinutes)
        assertEquals(SugarWearQuietMode.VIBRATE, restored.quietModeAt(now + 59 * 60_000L - 1))
        assertNull(restored.quietModeAt(now + 59 * 60_000L))
    }

    @Test
    fun `older settings keep normal tones and no shared selection`() {
        val settings = Json.decodeFromString<SugarWearAlarmSettings>("""{"rules":{"HIGH":{"type":"HIGH","enabled":true}}}""")

        assertNull(settings.globalSoundLevel)
        assertNull(settings.globalDeliveryMode)
        SugarWearAlarmType.entries.forEach { assertEquals(SugarWearAlarmSoundLevel.NORMAL, settings.soundLevelFor(it)) }
    }

    @Test
    fun `shared output applies across profiles and restores individual output when cleared`() {
        val type = SugarWearAlarmType.HIGH
        val night = SugarWearAlarmProfile.NIGHT
        val individual = applyCgmAlarmSettingsEdit(baseline(), CgmAlarmSettingsEdit.DeliveryMode(type, SugarWearAlertDeliveryMode.SOUND), night)
        val overridden = applyCgmAlarmSettingsEdit(individual, CgmAlarmSettingsEdit.GlobalDeliveryMode(SugarWearAlertDeliveryMode.VIBRATE), night)
        val restored = Json.decodeFromString<SugarWearAlarmSettings>(Json.encodeToString(overridden))
        SugarWearAlarmProfile.entries.forEach { profile ->
            SugarWearAlarmType.entries.forEach { alarm ->
                assertEquals(SugarWearAlertDeliveryMode.VIBRATE, restored.forProfile(profile).deliveryModeFor(alarm))
            }
        }
        val cleared = applyCgmAlarmSettingsEdit(restored, CgmAlarmSettingsEdit.GlobalDeliveryMode(null))
        assertEquals(individual, cleared)
        assertEquals(SugarWearAlertDeliveryMode.SOUND, cleared.forProfile(night).deliveryModeFor(type))
    }

    @Test
    fun `shared tone applies to both profiles and individual tones return after disabling it`() {
        val type = SugarWearAlarmType.HIGH
        val individual =
            applyCgmAlarmSettingsEdit(
                baseline(),
                CgmAlarmSettingsEdit.SoundLevel(type, SugarWearAlarmSoundLevel.SOFT),
                SugarWearAlarmProfile.NIGHT,
            )
        val shared = applyCgmAlarmSettingsEdit(individual, CgmAlarmSettingsEdit.GlobalSoundLevel(SugarWearAlarmSoundLevel.LOUD), SugarWearAlarmProfile.NIGHT)
        val restored = Json.decodeFromString<SugarWearAlarmSettings>(Json.encodeToString(shared))

        SugarWearAlarmProfile.entries.forEach { profile ->
            SugarWearAlarmType.entries.forEach { alarm ->
                assertEquals(SugarWearAlarmSoundLevel.LOUD, restored.forProfile(profile).soundLevelFor(alarm))
            }
        }
        val cleared = applyCgmAlarmSettingsEdit(restored, CgmAlarmSettingsEdit.GlobalSoundLevel(null))
        assertEquals(individual, cleared)
        assertEquals(SugarWearAlarmSoundLevel.NORMAL, cleared.soundLevelFor(type))
        assertEquals(SugarWearAlarmSoundLevel.SOFT, cleared.forProfile(SugarWearAlarmProfile.NIGHT).soundLevelFor(type))
        assertEquals(SugarWearAlarmSoundLevel.NORMAL, cleared.forProfile(SugarWearAlarmProfile.NIGHT).soundLevelFor(SugarWearAlarmType.LOW))
        assertEquals(baseline(), applyCgmAlarmSettingsEdit(restored, CgmAlarmSettingsEdit.ResetAll))
    }

    @Test fun `delayed quiet mode toggles leave only the most recent mode active`() =
        runTest {
            var persisted = baseline()
            val worker = CgmSettingsWorker(backgroundScope, StandardTestDispatcher(testScheduler)) { persisted }
            runCurrent()
            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.SetQuietMode(SugarWearQuietMode.MUTE, true)) })
            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.SetQuietMode(SugarWearQuietMode.VIBRATE, true)) })
            assertFalse(persisted.globalMuteAll)
            assertFalse(persisted.globalVibrateOnly)
            runCurrent()
            assertFalse(persisted.globalMuteAll)
            assertTrue(persisted.globalVibrateOnly)
        }

    @Test fun `quiet modes retain their chosen duration and expire exactly at the stored deadline`() {
        val now = 100_000L
        val mode = SugarWearQuietMode.MUTE
        val active = applyCgmAlarmSettingsEdit(baseline(), CgmAlarmSettingsEdit.SetQuietMode(mode, true), now = now)
        assertEquals(now + 30 * 60_000L, active.quietModeUntilEpochMs)
        val extended = applyCgmAlarmSettingsEdit(active, CgmAlarmSettingsEdit.QuietModeDuration(mode, SugarWearQuietDuration.SIX_HOURS), now = now + 5)
        val restored = Json.decodeFromString<SugarWearAlarmSettings>(Json.encodeToString(extended))
        val until = now + 5 + 6 * 3_600_000L
        assertEquals(SugarWearQuietDuration.SIX_HOURS, restored.quietDuration())
        assertEquals(mode, restored.quietModeAt(until - 1))
        assertEquals(baseline(), restored.expireQuietMode(until))
        assertNull(applyCgmAlarmSettingsEdit(restored, CgmAlarmSettingsEdit.QuietModeDuration(mode, SugarWearQuietDuration.HALF_HOUR), now = until).quietModeAt(until))
    }

    @Test fun `indefinite and legacy quiet modes end only when switched off`() {
        val legacy = Json.decodeFromString<SugarWearAlarmSettings>("""{"globalVibrateOnly":true,"globalMuteAll":true}""")
        val mode = SugarWearQuietMode.MUTE
        assertEquals(mode, legacy.quietModeAt(Long.MAX_VALUE))
        assertEquals(SugarWearQuietDuration.UNTIL_DISABLED, legacy.quietDuration())
        val active = applyCgmAlarmSettingsEdit(baseline(), CgmAlarmSettingsEdit.SetQuietMode(mode, true), now = 1L)
        val indefinite = applyCgmAlarmSettingsEdit(active, CgmAlarmSettingsEdit.QuietModeDuration(mode, SugarWearQuietDuration.UNTIL_DISABLED), now = 2L)
        assertEquals(mode, indefinite.quietModeAt(Long.MAX_VALUE))
        assertEquals(baseline(), applyCgmAlarmSettingsEdit(indefinite, CgmAlarmSettingsEdit.SetQuietMode(mode, false), now = 3L))
    }

    @Test fun `high alert delay range supports 5 minutes to 240 minutes`() =
        runTest {
            var persisted = baseline()
            val worker = CgmSettingsWorker(backgroundScope, StandardTestDispatcher(testScheduler)) { persisted }
            runCurrent()
            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.HighDelay(SugarWearAlarmType.HIGH, 240)) })
            runCurrent()
            assertEquals(240, persisted.ruleFor(SugarWearAlarmType.HIGH).highDelayMinutes)

            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.HighDelay(SugarWearAlarmType.HIGH, 300)) })
            runCurrent()
            assertEquals(240, persisted.ruleFor(SugarWearAlarmType.HIGH).highDelayMinutes)
        }
}
