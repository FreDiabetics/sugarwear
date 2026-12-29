package app.sugarwear

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.sensor.protocol.CgmConnectionState
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.CollectorOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CgmStateStoreTest {
    @Test
    fun `provider observer sees pause resume and sensor changes without a new reading`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = CgmSensorStateStore(context)
        val sensor = CgmSensor("sensor", "session", state = CgmSensorState.ACTIVE)
        val active = CgmPersistedState(sensor = sensor, collectorEnabled = true)
        store.save(active)
        val changes = mutableListOf<CgmPersistedState>()
        val observer =
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    assertEquals(CgmReadingProvider.STATE_URI, uri)
                    changes += store.read()
                }
            }
        val resolver = context.contentResolver
        resolver.registerContentObserver(Uri.parse("content://app.sugarwear.readings"), true, observer)
        try {
            val paused = active.copy(collectorEnabled = false)
            store.save(paused)
            assertFalse(store.saveFromCollector(active))
            store.save(active)
            store.save(active.copy(connectionState = CgmConnectionState.CONNECTED))
            val grace = active.copy(sensor = sensor.copy(state = CgmSensorState.GRACE_PERIOD))
            assertTrue(store.saveFromCollector(grace))
            val replacement = active.copy(sensor = sensor.copy(sessionId = "replacement"))
            store.save(replacement)
            assertEquals(listOf(paused, active, grace, replacement), changes)
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }

    @Test
    fun `pairing code is masked outside the pairing editor`() {
        assertEquals("••••", maskedPairingCode("1234"))
        assertEquals("—", maskedPairingCode(null))
    }

    @Test
    fun `pairing code is revealed only for an explicit in-memory reveal state`() {
        assertEquals("••••", pairingCodeDisplayValue("1234", revealed = false))
        assertEquals("1234", pairingCodeDisplayValue("1234", revealed = true))
        assertEquals("—", pairingCodeDisplayValue(null, revealed = true))
    }

    @Test fun `collector state survives process recreation`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState(collectorEnabled = true, collectorOwner = CollectorOwner.WATCH))
        val restored = CgmSensorStateStore(context).read()
        assertTrue(restored.collectorEnabled)
        assertEquals(CollectorOwner.WATCH, restored.collectorOwner)
    }

    @Test fun `scanner accepts only current G7 advertising families`() {
        assertTrue(isCgmAdvertisedName("DXCM12"))
        assertTrue(isCgmAdvertisedName("DX01AB"))
        assertTrue(isCgmAdvertisedName("DX02CD"))
        assertFalse(isCgmAdvertisedName("DXCM-OLD-SENSOR-NAME-TOO-LONG"))
        assertFalse(isCgmAdvertisedName("Dexcom"))
    }
}
