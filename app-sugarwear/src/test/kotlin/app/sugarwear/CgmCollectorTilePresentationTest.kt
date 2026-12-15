package app.sugarwear

import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.SugarWearTypography
import app.sugarlicious.model.SugarWearTypographyRole
import app.sugarlicious.model.Trend
import app.sugarlicious.model.sugarWearTypographyParitySamples
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CgmCollectorTilePresentationTest {
    private val now = 2_000_000L

    @Test
    fun `Bluetooth off overrides signal loss and active alarms on Wear OS tiles`() {
        val state = CgmPersistedState(collectorEnabled = true)
        val active = SugarWearAlarmInstance(SugarWearAlarmType.SIGNAL_LOSS, SugarWearAlarmState.ACTIVE)
        assertEquals(
            "Bluetooth deaktiviert",
            cgmWearTileWarning(state, CgmStatusPillState.SIGNAL_LOSS, true, bluetoothOff = true, alarm = active),
        )
        assertEquals(
            "Signalverlust",
            cgmWearTileWarning(state, CgmStatusPillState.SIGNAL_LOSS, true, bluetoothOff = false, alarm = active),
        )
        assertEquals(
            "Datenempfang pausiert",
            cgmWearTileWarning(state, CgmStatusPillState.PAUSED, true, bluetoothOff = true, alarm = active),
        )
    }

    @Test
    fun `tile requests registered DeviceVendor system family with portable fallback`() {
        assertEquals("sec", sugarWearTileFontFamily("Samsung"))
        assertEquals("sans-serif", sugarWearTileFontFamily("Google"))
    }

    @Test
    fun `tile emphasis is calibrated to match the in app system font`() {
        assertEquals(700, sugarWearTileWeight(true))
        assertEquals(400, sugarWearTileWeight(false))
    }

    @Test
    fun `collector and graph tiles use shared SugarWear typography roles`() {
        assertEquals(44f, SugarWearTypography.spec(SugarWearTypographyRole.GLUCOSE_VALUE).sizeSp, 0f)
        assertEquals(20f, SugarWearTypography.spec(SugarWearTypographyRole.META).sizeSp, 0f)
        assertEquals(11f, SugarWearTypography.spec(SugarWearTypographyRole.TILE_TITLE).sizeSp, 0f)
        assertEquals("sans-serif", SugarWearTypography.APP_FONT_FAMILY)
        assertEquals(SugarWearTypography.APP_FONT_FAMILY, SugarWearTypography.PROTO_FONT_FAMILY)
        SugarWearTypographyRole.entries.forEach { role ->
            assertEquals("role=$role", "sans-serif", SugarWearTypography.spec(role).fontFamily)
        }
        assertEquals(700, SugarWearTypography.spec(SugarWearTypographyRole.TILE_TITLE).protoWeight)
    }

    @Test
    fun `required parity strings remain real text supported by the shared family`() {
        assertEquals(
            listOf("188", "→", "-3 mg/dL · 2m", "VERBUNDEN"),
            sugarWearTypographyParitySamples(),
        )
    }

    @Test
    fun `circle retains the last valid trend in signal loss and suppresses invalid readings`() {
        val noData = overviewGlucoseCircleData(null, CgmThresholds.DEFAULT, now)
        assertFalse(noData.showRing)
        assertNull(noData.trend)

        val stale = overviewGlucoseCircleData(reading(120.0, now - CGM_SIGNAL_LOSS_AFTER_MS), CgmThresholds.DEFAULT, now)
        assertEquals("120", stale.value)
        assertEquals(0xFFFFFFFF.toInt(), stale.valueColor)
        assertEquals(Trend.FLAT, stale.trend)
        assertTrue(stale.isOutdated)

        val invalid = overviewGlucoseCircleData(reading(120.0, status = CgmReadingStatus.INVALID), CgmThresholds.DEFAULT, now)
        assertFalse(invalid.showRing)
        assertEquals("—", invalid.value)
    }

    @Test
    fun `only the center fill follows the active alarm color`() {
        val low = overviewGlucoseCircleData(reading(69.0, delta = -3.0), CgmThresholds.DEFAULT, now, alarm = SugarWearAlarmInstance(SugarWearAlarmType.LOW, SugarWearAlarmState.ACTIVE))
        val normal = overviewGlucoseCircleData(reading(123.0, now - 120_000L, delta = 5.0), CgmThresholds.DEFAULT, now)
        val high = overviewGlucoseCircleData(reading(181.0), CgmThresholds.DEFAULT, now, alarm = SugarWearAlarmInstance(SugarWearAlarmType.HIGH, SugarWearAlarmState.ACTIVE))

        assertEquals(CgmAppearanceRole.GLUCOSE_LOW.defaultArgb, low.fillColor)
        assertEquals(0xFFFFFFFF.toInt(), normal.valueColor)
        assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, high.fillColor)
        listOf(low, normal, high).forEach {
            assertEquals(0xFFFFFFFF.toInt(), it.valueColor)
            assertEquals(it.valueColor, it.ringColor)
            assertEquals("mg/dL", it.unit)
        }
    }

    @Test
    fun `boundary readings show their labels and hide trend and unit`() {
        val low = overviewGlucoseCircleData(reading(40.0), CgmThresholds.DEFAULT, now)
        val high = overviewGlucoseCircleData(reading(400.0), CgmThresholds.DEFAULT, now)
        assertEquals("TIEF", low.value)
        assertNull(low.fillColor)
        assertEquals("HOCH", high.value)
        assertNull(high.fillColor)
        listOf(low, high).forEach {
            assertNull(it.unit)
            assertNull(it.trend)
        }
        assertEquals("41", overviewGlucoseCircleData(reading(41.0), CgmThresholds.DEFAULT, now).value)
        assertEquals("399", overviewGlucoseCircleData(reading(399.0), CgmThresholds.DEFAULT, now).value)
        val unknownTrend = overviewGlucoseCircleData(reading(123.0, trend = Trend.UNKNOWN), CgmThresholds.DEFAULT, now)
        assertEquals("123", unknownTrend.value)
        assertNull(unknownTrend.trend)
    }

    @Test
    fun `app status replaces the reading only for signal loss or sensor error`() {
        val latest = reading(123.0, delta = 5.0)
        val snapshot =
            CgmOverviewSnapshot(
                persisted = CgmPersistedState(sensor = CgmSensor(latest.sensorId, latest.sessionId)),
                credentialsPresent = true,
                graphReadings = emptyList(),
                transition = null,
                lastValidReading = latest,
            )

        fun shownFor(mode: CgmOverviewMode, data: CgmOverviewSnapshot = snapshot) =
            overviewGlucoseForStatus(CgmOverviewPresentation(mode), data, CgmThresholds.DEFAULT, now)

        assertEquals("--", shownFor(CgmOverviewMode.SIGNAL_LOSS)?.value)
        assertEquals("?", shownFor(CgmOverviewMode.SENSOR_ERROR)?.value)
        assertNull(checkNotNull(shownFor(CgmOverviewMode.SENSOR_ERROR)).unit)
        assertEquals("123", shownFor(CgmOverviewMode.BLUETOOTH_OFF)?.value)
        assertEquals("mg/dL", shownFor(CgmOverviewMode.PAUSED)?.unit)
        assertNull(shownFor(CgmOverviewMode.CONNECTING, snapshot.copy(lastValidReading = null)))
        assertNull(shownFor(CgmOverviewMode.LIVE, snapshot.copy(lastValidReading = latest.copy(sessionId = "other"))))
    }

    @Test
    fun `tile pill uses only stable SugarWear status`() {
        val connected = cgmTileStatusPresentation(CgmStatusPillState.CONNECTED)
        val signalLoss = cgmTileStatusPresentation(CgmStatusPillState.SIGNAL_LOSS)
        val sensorError = cgmTileStatusPresentation(CgmStatusPillState.SENSOR_ERROR)
        val noSensor = cgmTileStatusPresentation(CgmStatusPillState.NO_ACTIVE_SENSOR)

        assertEquals("VERBUNDEN", connected.label)
        assertEquals("SIGNALVERLUST", signalLoss.label)
        assertEquals("SENSORFEHLER", sensorError.label)
        assertEquals("KEIN AKTIVER SENSOR VERBUNDEN", noSensor.label)
        assertEquals(CGM_TILE_ACCENT, connected.color)
        assertEquals(0x246DE892, withTileAlpha(CGM_TILE_ACCENT, 36))
    }

    @Test
    fun `card foreground follows light and dark alarm backgrounds`() {
        assertEquals(CGM_TILE_TEXT_DARK, tileForegroundFor(0xFFFFD040.toInt()))
        assertEquals(CGM_TILE_TEXT_PRIMARY, tileForegroundFor(0xFF242424.toInt()))
    }

    private fun reading(
        value: Double,
        timestamp: Long = now,
        delta: Double? = null,
        trend: Trend = Trend.FLAT,
        status: CgmReadingStatus = CgmReadingStatus.VALID,
    ) = CgmReading(
        id = "reading-$value-$timestamp-$status",
        source = DataSourceId.DEXCOM_G7_WATCH,
        sensorId = "sensor",
        sessionId = "session",
        glucoseMgDl = value,
        timestampEpochMs = timestamp,
        receivedAtEpochMs = timestamp,
        deltaMgDl = delta,
        trend = trend,
        status = status,
    )
}
