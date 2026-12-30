package app.sugarwear

import android.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseUnit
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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
    fun `warmup replaces missing glucose on the tile while radio warnings keep priority`() {
        val state = CgmPersistedState(collectorEnabled = true)
        assertNull(cgmWearTileWarning(state, CgmStatusPillState.SIGNAL_LOSS, false, bluetoothOff = false, alarm = null, warmingUp = true))
        assertEquals(
            "Bluetooth deaktiviert",
            cgmWearTileWarning(state, CgmStatusPillState.SIGNAL_LOSS, false, bluetoothOff = true, alarm = null, warmingUp = true),
        )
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
    fun `circle background switches between the three ranges and a static color`() {
        val colors = mapOf(CircleControl.LOW to 0x22551111, CircleControl.HIGH to 0x77555511, CircleControl.TARGET to 0x33115511)
        val style = GlucoseCircleStyle(colors)
        val fixed = GlucoseCircleStyle(colors + mapOf(CircleControl.STATIC to 1, CircleControl.STATIC_COLOR to 0x66001122))
        for ((value, range) in listOf(65.0 to CircleControl.LOW, 120.0 to CircleControl.TARGET, 220.0 to CircleControl.HIGH)) {
            val data = overviewGlucoseCircleData(reading(value), CgmThresholds.DEFAULT, now, alarmSettings = SugarWearAlarmDefaults.defaultSettings())
            assertEquals(colors.getValue(range), data.withCircleStyle(style).fillColor)
            assertEquals(0x66001122, data.withCircleStyle(fixed).fillColor)
        }
    }

    @Test
    fun `high alarm uses black value text while low and normal keep white`() {
        val low = overviewGlucoseCircleData(reading(69.0, delta = -3.0), CgmThresholds.DEFAULT, now, alarm = SugarWearAlarmInstance(SugarWearAlarmType.LOW, SugarWearAlarmState.ACTIVE))
        val normal = overviewGlucoseCircleData(reading(123.0, now - 120_000L, delta = 5.0), CgmThresholds.DEFAULT, now)
        val high = overviewGlucoseCircleData(reading(181.0), CgmThresholds.DEFAULT, now, alarm = SugarWearAlarmInstance(SugarWearAlarmType.HIGH, SugarWearAlarmState.ACTIVE))

        assertEquals(CgmAppearanceRole.GLUCOSE_LOW.defaultArgb, low.fillColor)
        assertEquals(0xFF202020.toInt(), normal.fillColor)
        assertEquals(0xFFFFFFFF.toInt(), normal.valueColor)
        assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, high.fillColor)
        assertEquals(0xFFFFFFFF.toInt(), low.valueColor)
        assertEquals(0xFF000000.toInt(), high.valueColor)
        listOf(low, normal, high).forEach {
            val background = checkNotNull(it.fillColor)
            val ink = overviewGlucoseInkColor(background)
            assertTrue(ColorUtils.calculateContrast(ink, background) >= 4.5)
            assertEquals(Color.red(ink), Color.green(ink))
            assertEquals(Color.red(ink), Color.blue(ink))
            assertEquals(0xFF202020.toInt(), it.ringColor)
            assertEquals("mg/dL", it.unit)
        }
    }

    @Test
    fun `light tile background keeps the value and unit legible`() {
        val palette = CgmAppearancePalette(emptyMap(), AppearanceMode.LIGHT)
        val targetColor = palette.argb(CgmAppearanceRole.MENU_SURFACE)
        val data = overviewGlucoseCircleData(reading(123.0), CgmThresholds.DEFAULT, now, targetColor = targetColor)
        assertEquals(0xFFFFFFFF.toInt(), data.fillColor)
        assertEquals(0xFF000000.toInt(), data.valueColor)
        assertTrue(ColorUtils.calculateContrast(overviewGlucoseInkColor(targetColor), targetColor) >= 4.5)
    }

    @Test
    fun `tile uses dark gray and app chrome preserves the trend indicator`() {
        for (mode in AppearanceMode.entries) {
            val palette = CgmAppearancePalette(mapOf(CgmAppearanceRole.GRAPH_BACKGROUND to 0xFF2C2C2C.toInt()), mode)
            val targetColor = palette.argb(CgmAppearanceRole.GRAPH_BACKGROUND)
            val inRange = overviewGlucoseCircleData(reading(123.0), CgmThresholds.DEFAULT, now, targetColor = targetColor)
            val alarm = SugarWearAlarmInstance(SugarWearAlarmType.HIGH, SugarWearAlarmState.ACTIVE)
            val high = overviewGlucoseCircleData(reading(181.0), CgmThresholds.DEFAULT, now, alarm = alarm, targetColor = targetColor)
            val inRangeApp = inRange.withAppChrome(palette)
            val highApp = high.withAppChrome(palette)
            val dark = mode == AppearanceMode.DARK
            val expectedRing = if (dark) targetColor else CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb

            for (circle in listOf(inRangeApp, highApp)) {
                assertEquals(expectedRing, circle.ringColor)
                assertEquals(6.dp, circle.ringStrokeWidth)
                assertEquals(palette.argb(CgmAppearanceRole.GLUCOSE_TREND), circle.trendColor)
            }
            assertEquals(targetColor, inRangeApp.fillColor)
            assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, highApp.fillColor)
            assertEquals(0xFF202020.toInt(), inRange.withCircleStyle(GlucoseCircleStyle()).ringColor)
            assertEquals(6.dp, inRange.ringStrokeWidth)
        }
    }

    @Test
    fun `circle stays gray with both limits disabled and follows enabled limits after acknowledgment`() {
        val high = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.HIGH).copy(enabled = false, thresholdMgDl = 150.0)
        val low = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.LOW).copy(enabled = false)
        val disabled = SugarWearAlarmSettings(rules = mapOf(high.type to high, low.type to low))
        val enabled = disabled.copy(rules = mapOf(high.type to high.copy(enabled = true), low.type to low.copy(enabled = true)))
        val past = SugarWearAlarmInstance(SugarWearAlarmType.HIGH, SugarWearAlarmState.ACKNOWLEDGED)
        val thresholds = CgmThresholds.DEFAULT
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, overviewGlucoseCircleData(reading(197.0), thresholds, now, alarmSettings = disabled).fillColor)
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, overviewGlucoseCircleData(reading(65.0), thresholds, now, alarmSettings = disabled).fillColor)
        assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, overviewGlucoseCircleData(reading(197.0), thresholds, now, alarm = past, alarmSettings = enabled).fillColor)
        assertEquals(CgmAppearanceRole.GLUCOSE_LOW.defaultArgb, overviewGlucoseCircleData(reading(65.0), thresholds, now, alarmSettings = enabled).fillColor)
    }

    @Test
    fun `range fill survives delayed readings and clears on a new in-range value`() {
        val high = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.HIGH).copy(enabled = true, thresholdMgDl = 150.0)
        val low = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.LOW).copy(enabled = true, thresholdMgDl = 70.0)
        val settings = SugarWearAlarmSettings(rules = mapOf(high.type to high, low.type to low))
        val thresholds = CgmThresholds.DEFAULT
        val oldReadingAt = now - CGM_SIGNAL_LOSS_AFTER_MS

        for ((value, role) in listOf(197.0 to CgmAppearanceRole.GLUCOSE_HIGH, 65.0 to CgmAppearanceRole.GLUCOSE_LOW)) {
            for (age in listOf(7 * 60_000L, 13 * 60_000L, CGM_SIGNAL_LOSS_AFTER_MS)) {
                val stale = reading(value, now - age)
                assertEquals(role.defaultArgb, overviewGlucoseCircleData(stale, thresholds, now, alarmSettings = settings).fillColor)
            }
        }

        val oldHigh = reading(197.0, oldReadingAt)
        val inRange = reading(123.0)
        val sameSession = CgmPersistedState(sensor = CgmSensor(oldHigh.sensorId, oldHigh.sessionId), lastReading = inRange)
        val latest = latestOverviewGlucoseReading(sameSession, oldHigh, now)
        assertEquals(inRange, latest)
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, overviewGlucoseCircleData(latest, thresholds, now, alarmSettings = settings).fillColor)
        val newSession = sameSession.copy(sensor = CgmSensor(oldHigh.sensorId, "new-session"), lastReading = null)
        assertNull(latestOverviewGlucoseReading(newSession, oldHigh, now))
    }

    @Test
    fun `boundary readings show their labels and hide trend and unit`() {
        val low = overviewGlucoseCircleData(reading(40.0), CgmThresholds.DEFAULT, now)
        val high = overviewGlucoseCircleData(reading(400.0), CgmThresholds.DEFAULT, now)
        assertEquals("TIEF", low.value)
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, low.fillColor)
        assertEquals("HOCH", high.value)
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, high.fillColor)
        val activeHigh = overviewGlucoseCircleData(reading(400.0), CgmThresholds.DEFAULT, now, alarm = SugarWearAlarmInstance(SugarWearAlarmType.HIGH, SugarWearAlarmState.ACTIVE))
        assertEquals(0xFF000000.toInt(), activeHigh.valueColor)
        assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, activeHigh.fillColor)
        listOf(low, high, activeHigh).forEach {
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
    fun `mmol circle uses German decimal punctuation and keeps the raw boundaries`() {
        val unit = GlucoseUnit.MMOL_L
        val regular = overviewGlucoseCircleData(reading(210.0), CgmThresholds.DEFAULT, now, displayUnit = unit)
        val high = overviewGlucoseCircleData(reading(400.0), CgmThresholds.DEFAULT, now, displayUnit = unit)
        val low = overviewGlucoseCircleData(reading(40.0), CgmThresholds.DEFAULT, now, displayUnit = unit)
        assertEquals("11,7", regular.value)
        assertEquals("mmol/L", regular.unit)
        assertEquals("HOCH", high.value)
        assertEquals("TIEF", low.value)
        assertNull(high.unit)
        assertNull(low.unit)
    }

    @Test
    fun `app overview colors the inner circle and keeps the outer ring dark across glucose ranges`() {
        val low = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.LOW).copy(enabled = false, thresholdMgDl = 72.0)
        val high = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.HIGH).copy(enabled = false, thresholdMgDl = 175.0)
        val settings = SugarWearAlarmSettings(rules = mapOf(low.type to low, high.type to high))
        for (mode in AppearanceMode.entries) {
            val palette = CgmAppearancePalette(emptyMap(), mode)
            for ((value, role) in listOf(67.0 to CgmAppearanceRole.GLUCOSE_LOW, 125.0 to null, 175.0 to CgmAppearanceRole.GLUCOSE_HIGH)) {
                val latest = reading(value)
                val snapshot =
                    CgmOverviewSnapshot(
                        persisted = CgmPersistedState(sensor = CgmSensor(latest.sensorId, latest.sessionId)),
                        credentialsPresent = true,
                        graphReadings = emptyList(),
                        transition = null,
                        lastValidReading = latest,
                        alarmSettings = settings,
                    )
                val data = checkNotNull(overviewGlucoseForStatus(CgmOverviewPresentation(CgmOverviewMode.LIVE), snapshot, CgmThresholds.DEFAULT, now, palette))
                assertEquals(role?.let(palette::argb) ?: CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, data.fillColor)
                assertEquals(if (role == CgmAppearanceRole.GLUCOSE_HIGH) Color.BLACK else Color.WHITE, data.valueColor)
                assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, data.ringColor)
            }
        }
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
            overviewGlucoseForStatus(CgmOverviewPresentation(mode), data, CgmThresholds.DEFAULT, now, CgmAppearancePalette(emptyMap()))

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
