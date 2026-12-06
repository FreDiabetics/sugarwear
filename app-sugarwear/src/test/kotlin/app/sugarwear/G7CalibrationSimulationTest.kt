package app.sugarwear

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class G7CalibrationSimulationTest {
    private val now = 1_000_000L
    private val draft = FingerstickDraft("6,2", "mmol/l", now)
    private val handle = SavedStateHandle()
    private val simulation = G7CalibrationSimulation(handle)

    @Test
    fun `validates measurement and checks its age again on confirmation`() {
        assertNull(G7CalibrationMeasurement.from(draft.copy(value = "NaN"), now))
        assertNull(G7CalibrationMeasurement.from(draft.copy(unit = "unknown"), now))
        assertNull(G7CalibrationMeasurement.from(draft.copy(measuredAt = now + 1), now))
        assertNull(G7CalibrationMeasurement.from(FingerstickDraft("39"), now))
        assertNull(G7CalibrationMeasurement.from(FingerstickDraft("401"), now))
        assertNull(G7CalibrationMeasurement.from(FingerstickDraft("400.1"), now))
        assertEquals(40, G7CalibrationMeasurement.from(FingerstickDraft("40"), now)?.mgDl)
        assertEquals(400, G7CalibrationMeasurement.from(FingerstickDraft("400"), now)?.mgDl)
        assertEquals(40, G7CalibrationMeasurement.from(draft.copy(value = "2,2"), now)?.mgDl)
        assertEquals(400, G7CalibrationMeasurement.from(draft.copy(value = "22,2"), now)?.mgDl)
        assertNull(G7CalibrationMeasurement.from(draft.copy(value = "2,19"), now))
        assertNull(G7CalibrationMeasurement.from(draft.copy(value = "22,21"), now))
        val measurement = checkNotNull(G7CalibrationMeasurement.from(draft, now))
        assertEquals(112, measurement.mgDl)
        assertNotNull(simulation.start(measurement, now + 300_000))
        assertNull(G7CalibrationSimulation(SavedStateHandle()).start(measurement, now + 300_001))
    }

    @Test
    fun `only the matching current reply completes a pending attempt`() {
        val attempt = start()
        assertNull(simulation.start(attempt.measurement, now))
        assertFalse(simulation.reply(attempt.copy(sessionId = "old-session"), accepted = true))
        assertFalse(simulation.reply(attempt.copy(id = "old-attempt"), accepted = true))
        assertEquals(G7CalibrationSimulation.Result.PENDING, simulation.result)
        assertTrue(simulation.reply(attempt, accepted = true))
        assertFalse(simulation.reply(attempt, accepted = false))
        assertEquals(G7CalibrationSimulation.Result.ACCEPTED, simulation.result)
        val next = start()
        assertFalse(simulation.reply(attempt, accepted = true))
        assertTrue(simulation.reply(next, accepted = false))
        assertEquals(G7CalibrationSimulation.Result.REJECTED, simulation.result)
    }

    @Test
    fun `interruption or sensor change invalidates late replies`() {
        val attempt = start()
        simulation.interrupt()
        assertFalse(simulation.reply(attempt, accepted = true))
        assertEquals(G7CalibrationSimulation.Result.UNKNOWN, simulation.result)
        val next = start()
        simulation.changeSession()
        assertFalse(simulation.reply(next, accepted = true))
        assertEquals(G7CalibrationSimulation.Result.UNKNOWN, simulation.result)
        assertFalse(start().sessionId == next.sessionId)
    }

    @Test
    fun `restoration turns a pending attempt into unknown with no resend`() {
        val attempt = start()
        val state = handle.keys().associateWith { handle.get<Any?>(it) }
        val restored = G7CalibrationSimulation(SavedStateHandle(state))
        assertEquals(G7CalibrationSimulation.Result.UNKNOWN, restored.result)
        assertNull(restored.pending)
        assertFalse(restored.reply(attempt, accepted = true))
    }

    private fun start(): G7CalibrationSimulation.Attempt =
        checkNotNull(simulation.start(checkNotNull(G7CalibrationMeasurement.from(draft, now)), now))
}
