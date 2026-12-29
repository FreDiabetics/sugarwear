package app.sugarlicious.complications

import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseState
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.InsulinState
import app.sugarlicious.model.LoopState
import app.sugarlicious.model.TherapyDisplayState
import app.sugarlicious.protocol.WearProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SugarliciousTherapySourceTest {
    private val now = 1_800_000_000_000L
    private val state =
        TherapyDisplayState(
            receivedAtEpochMs = now,
            glucose = GlucoseState(120.0, GlucoseUnit.MG_DL, measuredAtEpochMs = now),
            insulin = InsulinState(totalIob = 1.5),
            loop = LoopState(status = "closed"),
        )

    @Test fun `SugarAPS state survives the local wire format`() {
        val decoded = SugarliciousTherapySource.decode(WearProtocol.encode(state))
        assertEquals(state, decoded)
        assertTrue(SugarliciousTherapySource.isCurrent(state, now))
    }

    @Test fun `invalid or missing data cannot replace a G7 reading`() {
        assertNull(SugarliciousTherapySource.decode(byteArrayOf()))
        assertNull(SugarliciousTherapySource.decode("invalid".encodeToByteArray()))
        assertFalse(SugarliciousTherapySource.isCurrent(state.copy(source = DataSourceId.DEXCOM_G7_WATCH), now))
        assertFalse(SugarliciousTherapySource.isCurrent(state.copy(glucose = null), now))
        assertFalse(SugarliciousTherapySource.isCurrent(state, now + 15 * 60_000L + 1))
        assertFalse(SugarliciousTherapySource.isCurrent(state, now - 6 * 60_000L))
        assertTrue(SugarliciousTherapySource.providers.intersect(SugarWearComplicationUpdates.providers.toSet()).isEmpty())
    }
}
