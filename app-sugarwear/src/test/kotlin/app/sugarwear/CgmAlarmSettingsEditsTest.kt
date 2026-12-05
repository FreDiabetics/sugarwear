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
    fun `older settings keep normal tones and no shared selection`() {
        val settings = Json.decodeFromString<SugarWearAlarmSettings>("""{"rules":{"HIGH":{"type":"HIGH","enabled":true}}}""")

        assertNull(settings.globalSoundLevel)
        SugarWearAlarmType.entries.forEach { assertEquals(SugarWearAlarmSoundLevel.NORMAL, settings.soundLevelFor(it)) }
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

    @Test fun `delayed queued toggles preserve both independent edits`() =
        runTest {
            var persisted = baseline()
            val worker = CgmSettingsWorker(backgroundScope, StandardTestDispatcher(testScheduler)) { persisted }
            runCurrent()
            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.GlobalMuteAll(true)) })
            worker.submit({ persisted = applyCgmAlarmSettingsEdit(persisted, CgmAlarmSettingsEdit.GlobalVibrateOnly(true)) })
            assertFalse(persisted.globalMuteAll)
            assertFalse(persisted.globalVibrateOnly)
            runCurrent()
            assertTrue(persisted.globalMuteAll)
            assertTrue(persisted.globalVibrateOnly)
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
