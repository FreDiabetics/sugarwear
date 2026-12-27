package app.sugarwear

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.model.AppearanceTerminology
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.Trend
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
// Keep the Compose platform dispatcher and Choreographer in this layout suite's sandbox.
@Config(sdk = [35], instrumentedPackages = ["androidx.compose.ui.platform"])
class CgmWatchActivityLayoutTest {
    @get:org.junit.Rule val mainDispatcher = CgmMainDispatcherRule()

    private val activeControllers = mutableListOf<org.robolectric.android.controller.ActivityController<out androidx.activity.ComponentActivity>>()

    @org.junit.After fun destroyComposeActivities() {
        activeControllers.forEach { controller ->
            val lifecycle = controller.get().lifecycle
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) controller.pause()
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) controller.stop()
            if (lifecycle.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED) controller.destroy()
        }
        activeControllers.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    /** Compose needs an attached window and the real IO snapshot before inspecting its views. */
    private fun <T : android.app.Activity> T.awaitUi(): T {
        if (this !is androidx.activity.ComponentActivity) return this
        measureAndLayout(window.decorView)
        var attempts = 0

        fun dataPending(): Boolean =
            this is CgmWatchActivity &&
                androidx.lifecycle
                    .ViewModelProvider(this)[CollectorViewModel::class.java]
                    .state.value.snapshot == null
        while ((findScrollView(window.decorView) == null || dataPending()) && attempts++ < 200) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            measureAndLayout(window.decorView)
        }
        val labels = mutableListOf<String>()
        collectText(window.decorView, labels)
        val dataReady =
            if (this is CgmWatchActivity) {
                androidx.lifecycle
                    .ViewModelProvider(this)[CollectorViewModel::class.java]
                    .state.value.snapshot != null
            } else {
                null
            }
        assertNotNull("Collector UI must load in an attached, resumed window: labels=$labels; dataReady=$dataReady", findScrollView(window.decorView))
        return this
    }

    private fun awaitCondition(activity: android.app.Activity, ready: () -> Boolean) {
        var attempts = 0
        while (!ready() && attempts++ < 200) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            measureAndLayout(activity.window.decorView)
        }
        val labels = mutableListOf<String>()
        collectText(activity.window.decorView, labels)
        assertTrue("Expected lifecycle-driven UI action to complete: $labels", ready())
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `mandatory lifetime alarms are shown in separate drawers and can be acknowledged`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val now = System.currentTimeMillis() + 2 * 86_400_000L
        val current = store.read()
        val sensor =
            checkNotNull(current.sensor).copy(
                sensorStartEpochMs = now - 2 * 86_400_000L,
                sensorEndEpochMs = now - 1_000L,
                graceEndEpochMs = now - 1_000L + 43_200_000L,
            )
        store.save(current.copy(sensor = sensor, collectorEnabled = true))
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        CgmAlarmCoordinator.reconcileSensorLifetime(context, now)
        val warning = SugarWearAlarmType.SENSOR_END_24H
        val grace = SugarWearAlarmType.SENSOR_GRACE_START
        assertEquals(setOf(warning, grace), CgmAlarmCoordinator.overviewNotices(context).map { it.type }.toSet())
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val root = activity.window.decorView
        val drawer = { root.findViewWithTag<View>("overview-alarm-drawer") }

        fun visibleTypes(): List<SugarWearAlarmType> =
            drawer()?.let { panel -> listOf(warning, grace).filter { findText(panel, it.titleGerman) != null } }.orEmpty()

        awaitCondition(activity) { visibleTypes().size == 1 }
        val firstType = visibleTypes().single()
        repeat(2) { index ->
            drawer()!!.findViewWithTag<View>("alarm-acknowledge").performClick()
            awaitCondition(activity) { CgmAlarmCoordinator.overviewNotices(context).count { it.type.isSensorLifetime } == 1 - index }
            if (index == 0) {
                awaitCondition(activity) { visibleTypes() == (listOf(warning, grace) - firstType) }
            }
        }
    }

    @Test
    @Config(qualifiers = "w226dp-h226dp-round-night-340dpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `sensor expiry marquee starts at the leading edge and keeps the full title`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val alarm = SugarWearAlarmInstance(SugarWearAlarmType.SENSOR_END_24H, SugarWearAlarmState.ACTIVE)
        val content = buildCgmAlarmDrawerContent(context, alarm, CgmAppearancePalette(emptyMap()), GlucoseUnit.MG_DL, 100) {}
        val drawer = CgmAlarmDrawer(context, content, animateOpening = false)
        measureAndLayout(drawer)
        val banner = drawer.findViewWithTag<ViewGroup>("glucose-alarm-title")
        val title = banner.getChildAt(1) as TextView
        assertEquals(alarm.type.titleGerman, title.text.toString())
        assertEquals(android.text.TextUtils.TruncateAt.MARQUEE, title.ellipsize)
        assertEquals(android.view.Gravity.START, title.gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        assertEquals(0f, title.layout.getLineLeft(0), 0.1f)
        val lineWidth = title.layout.getLineWidth(0)
        assertTrue("The $lineWidth px title must scroll in a ${title.width} px banner", lineWidth > title.width)
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi", shadows = [PausedOverviewCredentialShadow::class])
    fun `Now Bar opens the alarm in a black bottom drawer with aligned controls`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val now = System.currentTimeMillis()
        val reading = CgmReading("layout-alarm", DataSourceId.DEXCOM_G7_WATCH, "layout-sensor", "layout-session", 65.0, now, now)
        val sensor = CgmSensor(reading.sensorId, reading.sessionId, deviceAddress = "00:11:22:33:44:55")
        store.save(store.read().copy(sensor = sensor, lastReading = reading, collectorEnabled = true))
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        CgmAlarmCoordinator.onReading(context, reading, now)
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
        val episode = CgmAlarmCoordinator.pendingNotices(context).single { it.type == SugarWearAlarmType.LOW }
        val openAlarm = Intent(context, CgmWatchActivity::class.java).putExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE, cgmAlarmEpisodeKey(episode))
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java, openAlarm)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()

        val root = activity.window.decorView
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") != null }
        val drawer = root.findViewWithTag<ViewGroup>("overview-alarm-drawer")
        val alarmView = drawer.findViewWithTag<View>("glucose-tile-alarm")
        val graph = root.findViewWithTag<View>("overview-graph-host")
        val page = graph.parent as ViewGroup
        val navigation = page.findViewWithTag<View>("sugarwear-nav-pill")
        assertEquals(page.indexOfChild(graph) + 1, page.indexOfChild(navigation))
        assertNull(page.findViewWithTag<View>("glucose-tile-alarm"))
        assertNull(alarmView.background)
        val title = alarmView.findViewWithTag<ViewGroup>("glucose-alarm-title")
        val circle = alarmView.findViewWithTag<View>("glucose-alarm-circle")
        val card = alarmView.findViewWithTag<View>("alarm-content-card")
        val ok = alarmView.findViewWithTag<View>("alarm-acknowledge")
        val titleText = title.getChildAt(1) as android.widget.TextView
        assertEquals("Tiefer Glukosewert", titleText.text.toString())
        assertEquals(Color.WHITE, titleText.currentTextColor)
        assertEquals(Color.WHITE, (title.getChildAt(0) as ImageView).imageTintList?.defaultColor)
        val availableSide = minOf(card.width - card.paddingLeft - card.paddingRight, card.height - card.paddingTop - card.paddingBottom)
        assertEquals(availableSide, circle.height)
        assertEquals(availableSide, circle.width)
        assertTrue(circle.height > 0)
        assertTrue(kotlin.math.abs(circle.top - (card.height - circle.bottom)) <= 1)
        assertTrue(kotlin.math.abs(circle.left - (card.width - circle.right)) <= 1)
        val icon = title.getChildAt(0)
        assertTrue(kotlin.math.abs(icon.left - (title.width - titleText.right)) <= 1)
        assertTrue(kotlin.math.abs(icon.top - (title.height - icon.bottom)) <= 1)
        assertTrue(kotlin.math.abs(titleText.top - (title.height - titleText.bottom)) <= 1)
        assertEquals(
            app.sugarlicious.uishared.WearSettingsUi
                .dp(activity, 16),
            icon.width,
        )
        assertEquals(
            app.sugarlicious.uishared.WearSettingsUi
                .dp(activity, 3),
            titleText.left - icon.right,
        )
        assertTrue(title.bottom <= card.top)
        assertTrue(card.bottom <= ok.top)
        assertEquals(title.left, card.left)
        assertTrue(kotlin.math.abs(title.left + title.right - ok.left - ok.right) <= 1)
        assertEquals(title.width, card.width)
        assertTrue(ok.width < title.width)
        assertEquals(
            app.sugarlicious.uishared.WearSettingsUi
                .dp(activity, 34),
            title.height,
        )
        assertEquals(
            app.sugarlicious.uishared.WearSettingsUi
                .dp(activity, 40),
            ok.height,
        )
        assertEquals(1, titleText.lineCount)
        assertEquals(titleText.text.length, titleText.layout.getLineEnd(0))
        val cardColor = (card.background as GradientDrawable).color!!.defaultColor
        assertTrue(Color.red(cardColor) in 16..56)
        assertEquals(Color.red(cardColor), Color.green(cardColor))
        assertEquals(Color.red(cardColor), Color.blue(cardColor))
        val panel = drawer.findViewWithTag<View>("overview-alarm-panel")
        val frame = panel.layoutParams as android.widget.FrameLayout.LayoutParams
        assertEquals(android.view.Gravity.BOTTOM, frame.gravity)
        assertFalse(panel is android.widget.ScrollView)
        assertEquals(panel.height - panel.paddingBottom, alarmView.height)
        assertEquals(alarmView.height, ok.bottom)
        assertEquals(drawer.height * .09f, panel.paddingBottom.toFloat(), 1f)
        assertTrue(card.height > drawer.height * .73f - 2 * ok.height - 2 * (card.top - title.bottom))
        assertFalse(panel.canScrollVertically(1))
        assertFalse(panel.canScrollVertically(-1))
        assertEquals(drawer.height * .85f, panel.height.toFloat(), 1f)
        assertEquals(Color.BLACK, (panel.background as GradientDrawable).color?.defaultColor)
        assertTrue(panel.top > 0)
        awaitCondition(activity) { panel.translationY == 0f }
        val bounds = android.graphics.Rect(0, 0, ok.width, ok.height)
        (root as ViewGroup).offsetDescendantRectToMyCoords(ok, bounds)
        val downTime = android.os.SystemClock.uptimeMillis()

        fun touch(action: Int) {
            val event = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(activity.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }

        touch(MotionEvent.ACTION_DOWN)
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        val tapTimeout = android.view.ViewConfiguration.getTapTimeout()
        mainLooper.idleFor(java.time.Duration.ofMillis(tapTimeout.toLong()))
        assertTrue(ok.isPressed)
        val updated = reading.copy(id = "layout-alarm-update", glucoseMgDl = 64.0, timestampEpochMs = now + 1, receivedAtEpochMs = now + 1)
        store.save(store.read().copy(lastReading = updated))
        CgmAlarmCoordinator.onReading(context, updated, now + 1)
        val model = androidx.lifecycle.ViewModelProvider(activity)[CollectorViewModel::class.java]
        awaitCondition(activity) {
            val snapshot = model.state.value.snapshot
            val pending = snapshot?.pendingAlarms ?: emptyList()
            pending.singleOrNull()?.triggerGlucoseMgDl == 64.0
        }
        mainLooper.idleFor(java.time.Duration.ofMillis(32))
        assertSame(ok, root.findViewWithTag<View>("alarm-acknowledge"))
        touch(MotionEvent.ACTION_UP)
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") == null }
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi", shadows = [PausedOverviewCredentialShadow::class])
    fun `new alarm stays open across back and overview refresh until OK`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val now = System.currentTimeMillis()
        val reading = CgmReading("layout-alarm-live", DataSourceId.DEXCOM_G7_WATCH, "sensor", "session", 120.0, now, now)
        val sensor = CgmSensor(reading.sensorId, reading.sessionId, deviceAddress = "00:11:22:33:44:55")
        store.save(store.read().copy(sensor = sensor, lastReading = reading, collectorEnabled = true))
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
        val activity = controller.get().awaitUi()
        val root = activity.window.decorView
        assertNull(root.findViewWithTag<View>("glucose-tile-alarm"))

        val triggerTime = System.currentTimeMillis()
        val low = reading.copy(id = "layout-alarm-low", glucoseMgDl = 65.0, timestampEpochMs = triggerTime, receivedAtEpochMs = triggerTime)
        store.save(store.read().copy(lastReading = low))
        CgmAlarmCoordinator.onReading(context, low, triggerTime)
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") != null }

        measureAndLayout(root)
        activity.handleSystemBack()
        assertFalse(root.findViewWithTag<CgmAlarmDrawer>("overview-alarm-drawer").isClosing)
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))

        val scroll = checkNotNull(findScrollView(root))
        scroll.scrollTo(0, 0)
        controller.newIntent(Intent(context, CgmWatchActivity::class.java))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        measureAndLayout(root)
        scroll.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0, scroll.scrollY)
        assertNotNull(root.findViewWithTag<View>("overview-alarm-drawer"))

        val episode = CgmAlarmCoordinator.pendingNotices(context).single { it.type == SugarWearAlarmType.LOW }
        controller.newIntent(Intent(context, CgmWatchActivity::class.java).putExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE, cgmAlarmEpisodeKey(episode)))
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") != null }
        root.findViewWithTag<View>("alarm-acknowledge").performClick()
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") == null }
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `signal loss and sensor error open in separate drawers`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val state = CgmSensorStateStore(context).read()
        val sensor = checkNotNull(state.sensor)
        val now = System.currentTimeMillis()
        val types = listOf(SugarWearAlarmType.SIGNAL_LOSS, SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM)
        val notices = types.map { SugarWearAlarmInstance(it, SugarWearAlarmState.ACTIVE, sensor.sensorId, sensor.sessionId, triggeredAtEpochMs = now) }
        val json = kotlinx.serialization.json.Json
        CgmAlarmSettingsStore.read(context)
        context
            .getSharedPreferences(CgmAlarmCoordinator.PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("pending_notices_v2", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(SugarWearAlarmInstance.serializer()), notices))
            .commit()
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val root = activity.window.decorView
        val graph = root.findViewWithTag<ViewGroup>("overview-graph-host")
        val page = graph.parent as ViewGroup

        fun drawerShows(label: String): Boolean =
            root.findViewWithTag<View>("overview-alarm-drawer")?.let { findTextStartingWith(it, label) != null } == true

        awaitCondition(activity) { drawerShows("Signalverlust") }
        assertFalse(drawerShows("Sensorfehler"))
        val firstDrawer = root.findViewWithTag<View>("overview-alarm-drawer")
        assertNull(firstDrawer.findViewWithTag<View>("glucose-alarm-circle"))
        assertNotNull(findText(firstDrawer.findViewWithTag<View>("alarm-content-card"), "Bleiben Sie in Reichweite des Sensors"))
        assertNull(page.findViewWithTag<View>("glucose-tile-alarm"))
        root.findViewWithTag<View>("alarm-acknowledge").performClick()
        awaitCondition(activity) { !drawerShows("Signalverlust") && drawerShows("Sensorfehler") }
        val sensorErrorDrawer = root.findViewWithTag<View>("overview-alarm-drawer")
        assertFalse(firstDrawer === sensorErrorDrawer)
        assertNull(sensorErrorDrawer.findViewWithTag<View>("glucose-alarm-circle"))
        assertNotNull(findText(sensorErrorDrawer.findViewWithTag<View>("alarm-content-card"), "Diese Phase kann bis zu 3h dauern."))
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM))
        root.findViewWithTag<View>("alarm-acknowledge").performClick()
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") == null }
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM))
    }

    @Test
    @Config(sdk = [37], qualifiers = "w226dp-h226dp-round-night-xhdpi")
    fun `gesture only confirms the attached visible alarm and never a closed drawer`() {
        val controller = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var clicks = 0
            val content =
                android.widget.LinearLayout(activity).apply {
                    addView(View(activity).apply { tag = "glucose-alarm-title" })
                    addView(View(activity).apply { tag = "alarm-content-card" })
                    addView(
                        android.widget.Button(activity).apply {
                            tag = "alarm-acknowledge"
                            setOnClickListener { clicks++ }
                        },
                    )
                }
            val drawer = CgmAlarmDrawer(activity, content, animateOpening = false)
            drawer.confirmByGesture()
            assertEquals(0, clicks)
            activity.setContentView(drawer)
            controller.windowFocusChanged(true)
            measureAndLayout(activity.window.decorView)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(drawer.isAttachedToWindow)
            assertTrue(drawer.hasWindowFocus())
            assertTrue(drawer.findViewWithTag<View>("alarm-acknowledge").isShown)
            drawer.confirmByGesture()
            assertEquals(1, clicks)
            drawer.close {}
            drawer.confirmByGesture()
            assertEquals(1, clicks)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-notnight-xhdpi")
    fun `technical alarm variants keep their own text inside the common dark drawer`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val light = CgmAppearancePalette(emptyMap(), AppearanceMode.LIGHT)
        val technical = SugarWearAlarmInstance(SugarWearAlarmType.TECHNICAL_WARNING, SugarWearAlarmState.ACTIVE)
        val cases =
            listOf(
                technical to "Bitte den Systemstatus prüfen.",
                technical.copy(technicalErrorSignature = CGM_BLUETOOTH_OFF_CODE) to "Bitte aktivieren Sie Ihr Bluetooth in den Einstellungen",
                technical.copy(technicalErrorSignature = G7_CALIBRATION_REJECTED_CODE) to context.getString(R.string.fingerstick_calibration_retry_later),
            )
        for ((notice, description) in cases) {
            var confirmed = false
            val content = buildCgmAlarmDrawerContent(context, notice, light, GlucoseUnit.MG_DL, 100) { confirmed = true }
            val drawer = CgmAlarmDrawer(context, content, animateOpening = false)
            measureAndLayout(drawer)

            val panel = drawer.findViewWithTag<View>("overview-alarm-panel")
            val banner = drawer.findViewWithTag<View>("glucose-alarm-title")
            val card = drawer.findViewWithTag<TextView>("alarm-content-card")
            val button = drawer.findViewWithTag<Button>("alarm-acknowledge")
            assertEquals(Color.BLACK, (panel.background as GradientDrawable).color?.defaultColor)
            assertNull(drawer.findViewWithTag<View>("glucose-alarm-circle"))
            assertEquals(description, card.text.toString())
            val headline = (banner as ViewGroup).getChildAt(banner.childCount - 1) as TextView
            assertEquals(1, headline.maxLines)
            assertEquals(1, headline.lineCount)
            assertEquals(android.text.TextUtils.TruncateAt.MARQUEE, headline.ellipsize)
            assertEquals(-1, headline.marqueeRepeatLimit)
            assertTrue(headline.isSelected)
            assertEquals(headline.text.length, headline.layout.getLineEnd(0))
            assertEquals(banner.width, card.width)
            assertTrue(button.width < banner.width)
            assertTrue(banner.height < button.height)
            assertFalse(panel is android.widget.ScrollView)
            assertEquals(panel.height - panel.paddingBottom, button.bottom)
            assertTrue(card.height > 0)
            assertTrue(banner.width > drawer.width * .70f)
            assertEquals(banner.left, card.left)
            assertTrue(kotlin.math.abs(banner.left + banner.right - button.left - button.right) <= 1)
            val bannerBounds = android.graphics.Rect(0, 0, banner.width, banner.height)
            val buttonBounds = android.graphics.Rect(0, 0, button.width, button.height)
            drawer.offsetDescendantRectToMyCoords(banner, bannerBounds)
            drawer.offsetDescendantRectToMyCoords(button, buttonBounds)
            val centerX = drawer.width / 2.0
            val centerY = drawer.height / 2.0
            val radius = minOf(centerX, centerY)
            val corner = (banner.background as GradientDrawable).cornerRadius
            val bannerX = bannerBounds.right - corner - centerX
            val bannerY = bannerBounds.top + corner - centerY
            assertTrue(kotlin.math.hypot(bannerX, bannerY) + corner <= radius)
            val capRadius = minOf(button.width, button.height) / 2.0
            val capX = buttonBounds.right - capRadius - centerX
            val capY = buttonBounds.bottom - capRadius - centerY
            assertTrue(kotlin.math.hypot(capX, capY) + capRadius <= radius)
            assertTrue(button.performClick())
            assertTrue(confirmed)
        }
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `paused overview offers direct resume and preserves sensor and last reading`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val before = store.read().copy(collectorEnabled = false)
        store.save(before)
        CgmCollectorUiTransitionStore.record(context, CgmUiSensorAction.PAUSE)
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val root = activity.window.decorView
        val resume = root.findViewWithTag<View>("overview-resume-collector")
        assertEquals(View.VISIBLE, resume.visibility)
        val warningIcon = ((resume.parent as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0) as ImageView
        assertEquals(R.drawable.ic_status_paused, Shadows.shadowOf(warningIcon.drawable).createdFromResId)
        assertEquals((CGM_NOTICE_ICON_SIZE_DP * activity.resources.displayMetrics.density).toInt(), warningIcon.layoutParams.width)
        assertEquals((CGM_NOTICE_ICON_SIZE_DP * activity.resources.displayMetrics.density).toInt(), warningIcon.layoutParams.height)
        val card = resume.parent as ViewGroup
        val lastValue = findText(card, "Letzter Messwert: ${kotlin.math.round(before.lastReading!!.glucoseMgDl).toInt()} mg/dL")!!
        val expectedTextSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, activity.resources.displayMetrics)
        assertEquals(expectedTextSize, lastValue.textSize, 0.01f)
        assertFalse(lastValue.typeface.isBold)
        assertTrue(resume is CgmTileActionButton)
        val title = findText(card, "Datenempfang pausiert")!!
        assertStatusFillsOpeningViewport(root)
        val originalHeight = card.height
        title.text = "Datenempfang pausiert\nZusätzliche lange Statusbeschreibung für große Systemschrift und kleine runde Displays."
        measureAndLayout(root)
        assertTrue(card.height > originalHeight)
        assertTrue(resume.bottom <= card.height - card.paddingBottom)
        assertSame(card, resume.parent)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, card.layoutParams.height)
        assertNotNull(findScrollView(root))
        val controls = root.findViewWithTag<View>("graph-scale-control").parent as View
        val graphHost = controls.parent as View
        val glucoseHost = root.findViewWithTag<View>("glucose-host")
        assertEquals("glucose-host", glucoseHost.tag)
        assertTrue(glucoseHost.bottom <= graphHost.top)
        assertNull(glucoseHost.findViewWithTag<View>("overview-glucose-circle"))
        val titleCopies = mutableListOf<String>()
        collectText(root, titleCopies)
        assertEquals(1, titleCopies.count { it.startsWith("Datenempfang pausiert") })
        resume.performClick()
        awaitCondition(activity) { store.read().collectorEnabled && root.findViewWithTag<View>("overview-resume-collector") == null }
        assertEquals(before.sensor, store.read().sensor)
        assertEquals(before.lastReading, store.read().lastReading)
        assertEquals(CgmUiSensorAction.RESUME, CgmCollectorUiTransitionStore.read(context)?.action)
        assertNull(findText(root, "Neustarten"))
        assertTrue(findText(root, "Abbrechen") is CgmTileActionButton)
        assertNull(findText(root, "Sensorcode korrigieren"))
        assertNull(findText(root, "Zurück"))
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class], qualifiers = "w226dp-h226dp-round-night-340dpi")
    fun `paused status remains reachable on 480 pixel round display with large font`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        `paused overview offers direct resume and preserves sensor and last reading`()
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class], qualifiers = "w192dp-h192dp-round-night-xhdpi")
    fun `paused status remains reachable on smaller round display`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmAppearanceStore(context).setActiveMode(AppearanceMode.DARK)
        `paused overview offers direct resume and preserves sensor and last reading`()
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `graph heading fits title scale and reading metadata above plot`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val pill = activity.window.decorView.findViewWithTag<TextView>("graph-scale-control")
        val controls = pill.parent as ViewGroup
        val graphHost = controls.parent as ViewGroup
        measureAndLayout(activity.window.decorView)
        val button = controls.findViewWithTag<ImageView>("graph-maximum-settings")
        assertNotNull(button)
        assertTrue(button.drawable != null)
        assertTrue(pill.right <= button.left)
        assertEquals((48 * activity.resources.displayMetrics.density).roundToInt(), button.width)
        assertTrue(button.height < button.width)
        assertEquals(pill.paddingTop, button.paddingTop)
        assertTrue(button.paddingTop > button.paddingBottom)
        val tile = graphHost.getChildAt(1)
        assertTrue(tile is CgmCollectorGraphView)
        assertTrue(controls.bottom <= tile.top)
        assertTrue(pill.text.matches(Regex("Diagramm · [0-9]+h(?: · [0-9]+m(?: · [+-]?[0-9]+)?)?")))
        assertEquals(android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL, pill.gravity)
        assertEquals(700, pill.typeface.weight)
        assertTrue(pill.measuredWidth >= pill.paint.measureText(pill.text.toString()) + pill.paddingLeft + pill.paddingRight)
        val oldText = pill.text.toString()
        assertFalse(tile.performClick())
        assertEquals(oldText, pill.text.toString())
        button.performClick()
        val choices =
            org.robolectric.shadows.ShadowDialog
                .getLatestDialog()
        val graphMenu = requireNotNull(choices.window).decorView
        assertNotNull(findText(graphMenu, "Alarme"))
        assertNull(graphMenu.findViewWithTag<View>("graph-quick-maximum"))
        assertNull(findText(graphMenu, "Abbrechen"))
        choices.dismiss()
        assertEquals(oldText, pill.text.toString())
        pill.performClick()
        assertFalse(oldText == pill.text.toString())
        assertTrue(pill.text.matches(Regex("Diagramm · [0-9]+h(?: · [0-9]+m(?: · [+-]?[0-9]+)?)?")))
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi")
    fun `graph quick alarm controls edit the displayed profile and global quiet mode`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val type = SugarWearAlarmType.HIGH
        val before = SugarWearAlarmDefaults.defaultSettings()
        val nightRule = before.ruleFor(type).copy(enabled = true, thresholdMgDl = 190.0)
        val configured =
            before.copy(
                manualProfile = SugarWearAlarmProfile.NIGHT,
                nightRules = before.rules + (type to nightRule),
            )
        CgmAlarmSettingsStore.write(activity, configured)
        val masterEnabled = CgmAlertPolicyStore.configuredEnabled(activity)
        activity.window.decorView
            .findViewWithTag<View>("graph-maximum-settings")
            .performClick()
        val menu =
            org.robolectric.shadows.ShadowDialog
                .getLatestDialog()
        val decor = requireNotNull(menu.window).decorView
        val warning = decor.findViewWithTag<android.widget.Switch>("graph-quick-warning-high")
        val slider = decor.findViewWithTag<android.widget.SeekBar>("graph-quick-threshold-high")
        awaitCondition(activity) { warning.isChecked && slider.progress == 190 }
        assertEquals(100, slider.min)
        assertEquals(400, slider.max)
        assertEquals(10, slider.keyProgressIncrement)
        val lowSlider = decor.findViewWithTag<SeekBar>("graph-quick-threshold-low")
        val palette = CgmAppearanceStore(activity).load()

        fun trackBase(view: SeekBar): Int? {
            val layers = view.progressDrawable as android.graphics.drawable.LayerDrawable
            return (layers.findDrawableByLayerId(android.R.id.background) as android.graphics.drawable.GradientDrawable).color?.defaultColor
        }

        assertEquals(palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), trackBase(slider))
        assertEquals(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY), trackBase(lowSlider))
        assertEquals("Alarm \"Hoch\"", warning.text.toString())
        assertNull(findText(decor, "Alarmprofil · Nacht"))
        assertNull(findText(decor, "Warnungen"))
        measureAndLayout(decor)
        val readout = checkNotNull(findText(decor, "190 mg/dL"))
        assertSame(slider.parent, readout.parent)
        assertTrue(slider.width > slider.paddingLeft + slider.paddingRight)
        assertTrue(readout.left >= slider.right)
        assertTrue(readout.top < slider.bottom && readout.bottom > slider.top)
        assertNotNull(findText(decor, "Alarm \"Tief\""))
        val quietModesLabel = checkNotNull(findText(decor, "Ruhemodi"))
        assertEquals(palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), quietModesLabel.currentTextColor)
        assertEquals(android.view.Gravity.CENTER, (quietModesLabel.parent as LinearLayout).gravity)
        assertEquals(android.view.Gravity.CENTER, quietModesLabel.gravity)
        assertEquals(configured, CgmAlarmSettingsStore.read(activity))

        slider.layout(0, 0, 300, 48)

        fun touch(action: Int, x: Float, y: Float = 24f) {
            MotionEvent.obtain(1L, 10L, action, x, y, 0).also {
                slider.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 101f, 100f)
        touch(MotionEvent.ACTION_UP, 101f, 105f)
        assertEquals(190, slider.progress)
        touch(MotionEvent.ACTION_DOWN, 100f)
        touch(MotionEvent.ACTION_MOVE, 230f)
        assertTrue(slider.progress > 190)
        assertEquals(0, slider.progress % 10)
        touch(MotionEvent.ACTION_CANCEL, 230f)
        assertEquals(190, slider.progress)
        assertEquals(configured, CgmAlarmSettingsStore.read(activity))

        val value = android.os.Bundle().apply { putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 205f) }
        assertTrue(slider.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, value))
        awaitCondition(activity) { CgmAlarmSettingsStore.readActive(activity).ruleFor(type).thresholdMgDl == 210.0 }
        value.putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 100f)
        assertTrue(slider.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, value))
        awaitCondition(activity) { CgmAlarmSettingsStore.readActive(activity).ruleFor(type).thresholdMgDl == 100.0 }
        warning.performClick()
        awaitCondition(activity) { !CgmAlarmSettingsStore.readActive(activity).ruleFor(type).enabled }
        assertEquals(configured.ruleFor(type), CgmAlarmSettingsStore.read(activity).ruleFor(type))
        assertEquals(masterEnabled, CgmAlertPolicyStore.configuredEnabled(activity))

        val chevron = checkNotNull(decor.findViewWithTag<ImageView>("graph-quick-quiet-chevron"))
        assertEquals(0f, chevron.rotation)
        decor.findViewWithTag<View>("graph-quick-quiet-modes").performClick()
        assertEquals(180f, chevron.rotation)
        assertEquals(android.view.Gravity.CENTER, findText(decor, "Überschreibt alle Einstellungen des Alarmprofils")?.gravity)
        val mute = decor.findViewWithTag<android.widget.Switch>("graph-quick-mute")
        assertTrue(mute.isShown)
        val vibrate = decor.findViewWithTag<android.widget.Switch>("graph-quick-vibrate")
        for ((control, title) in listOf(vibrate to "Vibrieren", mute to "Alle Stumm")) {
            val row = control.parent as LinearLayout
            val icon = row.getChildAt(0)
            assertTrue(icon is ImageView)
            assertEquals((4 * activity.resources.displayMetrics.density).roundToInt(), (icon.layoutParams as LinearLayout.LayoutParams).marginEnd)
            assertEquals(title, (row.getChildAt(1) as TextView).text.toString())
        }
        val muteDuration = decor.findViewWithTag<SeekBar>("graph-quick-duration-mute")
        val vibrateDuration = decor.findViewWithTag<SeekBar>("graph-quick-duration-vibrate")
        val muteActions = decor.findViewWithTag<View>("graph-quick-actions-mute")
        val vibrateActions = decor.findViewWithTag<View>("graph-quick-actions-vibrate")

        fun setDuration(seekBar: SeekBar, progress: Int) {
            value.putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress.toFloat())
            assertTrue(seekBar.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, value))
        }
        vibrate.performClick()
        assertEquals(0, vibrateDuration.progress)
        assertFalse(vibrateActions.isShown)
        setDuration(vibrateDuration, 1)
        assertTrue(vibrateActions.isShown)
        assertFalse(CgmAlarmSettingsStore.read(activity).globalVibrateOnly)
        findText(vibrateActions, activity.getString(android.R.string.cancel))!!.performClick()
        assertFalse(vibrateDuration.isShown)

        mute.performClick()
        assertTrue(muteDuration.isShown)
        assertEquals(0, muteDuration.progress)
        assertFalse(muteActions.isShown)
        assertFalse(vibrateDuration.isShown)
        setDuration(muteDuration, 1)
        assertTrue(muteActions.isShown)
        setDuration(muteDuration, 0)
        assertFalse(muteActions.isShown)
        assertFalse(CgmAlarmSettingsStore.read(activity).globalMuteAll)
        setDuration(muteDuration, muteDuration.max)
        findText(muteActions, "Aktivieren")!!.performClick()
        awaitCondition(activity) { CgmAlarmSettingsStore.read(activity).globalMuteAll }
        assertFalse(CgmAlarmSettingsStore.read(activity).globalVibrateOnly)
        assertNull(CgmAlarmSettingsStore.read(activity).quietModeUntilEpochMs)
        menu.dismiss()
        val root = activity.window.decorView
        awaitCondition(activity) { root.findViewWithTag<ImageView>("glucose-quiet-mode") != null }
        val badge = checkNotNull(root.findViewWithTag<ImageView>("glucose-quiet-mode"))
        assertEquals("Alle Alarme sind stummgeschaltet.", badge.contentDescription)
        assertEquals(CgmAppearanceRole.GLUCOSE_LOW.defaultArgb, badge.imageTintList?.defaultColor)
        badge.performClick()
        val status = ShadowDialog.getLatestDialog()
        assertNotNull(findText(checkNotNull(status.window).decorView, "Alle Alarme sind stummgeschaltet."))
        status.dismiss()
        val muted = CgmAlarmSettingsStore.read(activity)
        CgmAlarmSettingsStore.write(activity, muted.withQuietMode(SugarWearQuietMode.VIBRATE, SugarWearQuietDuration.HALF_HOUR, System.currentTimeMillis()))
        awaitCondition(activity) { root.findViewWithTag<ImageView>("glucose-quiet-mode")?.imageTintList?.defaultColor == CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb }
        val expired = CgmAlarmSettingsStore.read(activity).copy(quietModeUntilEpochMs = System.currentTimeMillis())
        CgmAlarmSettingsStore.write(activity, expired)
        awaitCondition(activity) { root.findViewWithTag<ImageView>("glucose-quiet-mode") == null }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi")
    fun `graph alarm drawer starts at the settings header and closes from the header or back`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val button = activity.window.decorView.findViewWithTag<View>("graph-maximum-settings")
        button.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        val decor = checkNotNull(dialog.window).decorView
        val scroll = checkNotNull(findScrollView(decor))
        measureAndLayout(decor)
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        assertNull(decor.findViewWithTag<View>("cgm-dialog-drawer-handle"))
        val page = scroll.getChildAt(0) as ViewGroup
        val header = page.getChildAt(0)
        val title = checkNotNull(findText(page, "Alarme"))
        assertSame(title.parent, header)
        assertEquals(page.paddingTop, header.top)

        fun drag(target: View, from: Float, to: Float, x: Float = target.width / 2f) {
            val downTime = android.os.SystemClock.uptimeMillis()

            fun touch(action: Int, y: Float) {
                MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, x, y, 0).also {
                    target.dispatchTouchEvent(it)
                    it.recycle()
                }
            }
            touch(MotionEvent.ACTION_DOWN, from)
            touch(MotionEvent.ACTION_MOVE, to)
            touch(MotionEvent.ACTION_UP, to)
            mainLooper.idleFor(java.time.Duration.ofMillis(500))
        }

        scroll.scrollTo(0, 100)
        assertTrue(scroll.scrollY > 0)
        drag(scroll, 140f, 340f, x = 3f)
        assertTrue(dialog.isShowing)
        scroll.scrollTo(0, 0)
        drag(scroll, 190f, 330f, x = 3f)
        assertTrue(dialog.isShowing)
        assertEquals(0f, scroll.translationY)
        val start = header.height / 2f
        drag(header, start, start + 140f)
        assertFalse(dialog.isShowing)

        button.performClick()
        val reopened = ShadowDialog.getLatestDialog()
        assertTrue(reopened.isShowing)
        mainLooper.idleFor(java.time.Duration.ofMillis(300))
        measureAndLayout(checkNotNull(reopened.window).decorView)
        reopened.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        reopened.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        assertTrue(reopened.isShowing)
        mainLooper.idleFor(java.time.Duration.ofMillis(500))
        assertFalse(reopened.isShowing)
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `canonical sensor error uses its original icon even with a previous valid reading`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(collectorEnabled = true, sensor = CgmSensor("layout-sensor", "layout-session", state = CgmSensorState.ERROR)))
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        awaitCondition(activity) { findTextStartingWith(activity.window.decorView, "Sensorfehler") != null }
        val title = findTextStartingWith(activity.window.decorView, "Sensorfehler")!!
        val icon = (title.parent as ViewGroup).getChildAt(0) as ImageView
        assertEquals(R.drawable.ic_status_sensor_error, Shadows.shadowOf(icon.drawable).createdFromResId)
        assertStatusFillsOpeningViewport(activity.window.decorView)
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `missing Bluetooth permission uses a status card with a direct settings action`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.app.Application>()
        Shadows.shadowOf(context).denyPermissions(android.Manifest.permission.BLUETOOTH_SCAN)
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val root = activity.window.decorView
        awaitCondition(activity) { root.findViewWithTag<View>("overview-bluetooth-permissions") != null }
        val card = root.findViewWithTag<View>("overview-status-card")
        assertNotNull(findText(card, "Technisches Problem"))
        assertNotNull(findText(card, CGM_BLUETOOTH_PERMISSION_HINT))
        assertNull(root.findViewWithTag<View>("overview-alarm-drawer"))
        card.findViewWithTag<View>("overview-bluetooth-permissions").performClick()
        val destination = Shadows.shadowOf(activity).nextStartedActivity
        assertEquals(CgmPermissionsActivity::class.java.name, destination.component?.className)
        assertTrue(destination.getBooleanExtra("bluetooth_only", false))
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `signal loss card uses solid grey even when the last value was high`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val state = store.read()
        val measuredAt = System.currentTimeMillis() - CGM_SIGNAL_LOSS_AFTER_MS
        val lastHigh = checkNotNull(state.lastReading).copy(glucoseMgDl = 197.0, timestampEpochMs = measuredAt, receivedAtEpochMs = measuredAt)
        store.save(state.copy(lastReading = lastHigh))
        val high = SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.HIGH).copy(enabled = true, thresholdMgDl = 150.0)
        CgmAlarmSettingsStore.write(context, SugarWearAlarmSettings(rules = mapOf(high.type to high)))
        val now = System.currentTimeMillis()
        val notice = SugarWearAlarmInstance(SugarWearAlarmType.SIGNAL_LOSS, SugarWearAlarmState.ACTIVE, lastHigh.sensorId, lastHigh.sessionId, triggeredAtEpochMs = now)
        context
            .getSharedPreferences(CgmAlarmCoordinator.PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString(
                "pending_notices_v2",
                kotlinx.serialization.json.Json
                    .encodeToString(kotlinx.serialization.builtins.ListSerializer(SugarWearAlarmInstance.serializer()), listOf(notice)),
            ).commit()
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()

        awaitCondition(activity) { findTextStartingWith(activity.window.decorView, "Signalverlust") != null }
        val root = activity.window.decorView
        val card = root.findViewWithTag<View>("overview-status-card")
        val background = card.background as android.graphics.drawable.GradientDrawable
        assertEquals(CgmAppearanceRole.MENU_SURFACE.defaultArgb, background.color?.defaultColor)
        awaitCondition(activity) { root.findViewWithTag<View>("alarm-acknowledge") != null }
        root.findViewWithTag<View>("alarm-acknowledge").performClick()
        awaitCondition(activity) { root.findViewWithTag<View>("overview-alarm-drawer") == null }
        assertNotNull(findText(root.findViewWithTag<View>("overview-status-card"), "Signalverlust"))
        assertNotNull(findText(root, "Keine Alarme"))
        assertEquals(View.GONE, root.findViewWithTag<View>("glucose-wordmark").visibility)
    }

    @Test
    fun `appearance exposes one shared graph settings section`() {
        val activity =
            Robolectric
                .buildActivity(CgmAppearanceActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val page = activity.window.decorView
        assertNull(page.findViewWithTag<View>("settings-element-WearOS-Tile · Graph"))
        page.findViewWithTag<View>("settings-element-Graph").performClick()
        val text = mutableListOf<String>()
        collectText(page, text)
        assertTrue(text.contains("Zeitachse"))
        assertTrue(text.contains("Graphkontur"))
        CgmAppearanceRole.entries.filter { it.section == CgmAppearanceSection.GRAPH }.forEach { role ->
            assertTrue("missing ${role.label}", text.contains(role.label))
        }
    }

    @Test
    fun `collector updates cannot advance an unstarted pairing flow`() {
        val backgroundPairing = CgmPersistedState(sensor = CgmSensor("old"), collectorEnabled = true)
        assertEquals(CgmPairingScreenStep.ENTER_CODE, advanceCgmPairingScreen(CgmPairingScreenStep.ENTER_CODE, backgroundPairing))
        assertEquals(CgmPairingScreenStep.CONNECTING, advanceCgmPairingScreen(CgmPairingScreenStep.CONNECTING, backgroundPairing))
    }

    @Test
    fun `direct graph scale cycles through every duration and wraps`() {
        assertEquals(2, nextDirectGraphHours(1))
        assertEquals(3, nextDirectGraphHours(2))
        assertEquals(6, nextDirectGraphHours(3))
        assertEquals(12, nextDirectGraphHours(6))
        assertEquals(24, nextDirectGraphHours(12))
        assertEquals(1, nextDirectGraphHours(24))
        assertEquals(1, nextDirectGraphHours(99))
    }

    @Test
    fun `pairing success delay is three seconds`() {
        val startedAt = 1_000_000L
        val deadline = startedAt + 3_000L
        assertEquals(3_000L, pairingSuccessRemainingMs(deadline, startedAt))
        assertEquals(0L, pairingSuccessRemainingMs(deadline, startedAt + 3_000L))
    }

    @Test
    fun `rejected authentication returns to actionable sensor move form`() {
        val now = 1_000_000L
        val rejected =
            CgmPersistedState(
                collectorEnabled = true,
                pairingAttemptId = "pairing",
                pairingDeadlineEpochMs = now + 60_000L,
                lastError =
                    app.sugarlicious.sensor.protocol
                        .CgmCollectorError("G7-AUTH-204", false, now, "rejected"),
            )

        assertFalse(isCgmPairingAttemptActive(rejected, now))
        assertTrue(isCgmPairingAttemptActive(rejected.copy(lastError = null), now))
        assertTrue(isCgmPairingAttemptActive(rejected.copy(lastError = null), now + 60_000L))
        assertFalse(isCgmPairingAttemptActive(rejected.copy(pairingAttemptId = null, lastError = null), now))
    }

    @Before
    fun resetGraphPeriod() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        Shadows.shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        Shadows.shadowOf(context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter).setState(android.bluetooth.BluetoothAdapter.STATE_ON)
        CgmAppearanceStore(context).setGraphHours(3)
        CgmDirectToWatchSettingsStore(context).saveGraphHours(3)
        CgmCollectorUiTransitionStore.clear(context)
        val seed =
            CgmReading(
                id = "layout-seed",
                source = DataSourceId.DEXCOM_G7_WATCH,
                sensorId = "layout-sensor",
                sessionId = "layout-session",
                glucoseMgDl = 120.0,
                timestampEpochMs = System.currentTimeMillis(),
                receivedAtEpochMs = System.currentTimeMillis(),
                status = CgmReadingStatus.VALID,
            )
        CgmSensorStateStore(context).save(
            CgmSensorStateStore(context).read().copy(
                sensor = CgmSensor("layout-sensor", "layout-session"),
                lastReading = seed,
                collectorEnabled = true,
            ),
        )
    }

    @Test
    fun `ordinary launch never selects pairing from sensor state alone`() {
        listOf(
            CgmPersistedState(),
            CgmPersistedState(sensor = CgmSensor("ended", state = CgmSensorState.ENDED)),
            CgmPersistedState(sensor = CgmSensor("prepared"), collectorEnabled = false),
            CgmPersistedState(sensor = CgmSensor("error", state = CgmSensorState.ERROR), collectorEnabled = true),
        ).forEach { assertNull(initialCgmPairingScreenStep(it)) }
        assertEquals(CgmPairingScreenStep.ENTER_CODE, initialCgmPairingScreenStep(CgmPersistedState(), CgmPairingScreenStep.ENTER_CODE))
    }

    @Test
    fun `association action distinguishes prepared metadata from a connected sensor`() {
        assertFalse(hasCgmSensorAssociation(CgmPersistedState()))
        assertFalse(hasCgmSensorAssociation(CgmPersistedState(sensor = CgmSensor("prepared"), collectorEnabled = false)))
        assertTrue(hasCgmSensorAssociation(CgmPersistedState(sensor = CgmSensor("paired", deviceAddress = "AA:BB:CC:DD:EE:FF"))))
    }

    @Test
    fun `pairing starts explicitly and every page has scroll fallback without field chrome`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)

        assertNotNull(findScrollView(root))
        assertNotNull(findGraph(root))
        assertNull(findEditor(root))
        assertNull(findText(root, "Verbinden"))
        assertNotNull(findText(root, "Sensor verbinden"))
        assertNotNull(findText(root.findViewWithTag<View>("overview-status-card"), "Kein Sensor\nverbunden"))
        activity.intent = android.content.Intent(context, CgmWatchActivity::class.java).putExtra(CgmWatchActivity.EXTRA_OPEN_PAIRING, true)
        CgmWatchActivity::class.java
            .getDeclaredMethod("onNewIntent", android.content.Intent::class.java)
            .apply { isAccessible = true }
            .invoke(activity, activity.intent)
        val codeRoot = activity.findViewById<android.view.View>(android.R.id.content)
        assertNotNull(findScrollView(codeRoot))
        assertNotNull(findText(codeRoot, "Sensorcode eingeben"))
        assertNull(findText(codeRoot, "Sensor verbinden"))
        assertNull(findText(codeRoot, "Kein Sensor\nverbunden"))
        assertNull(findText(codeRoot, "Vierstelligen Sensorcode eingeben"))
        assertNotNull(findText(codeRoot, "Verbinden"))
        val editor = findEditor(codeRoot)
        assertNotNull(editor)
        assertTrue(editor?.isFocusable == true)
        assertTrue(editor?.isFocusableInTouchMode == true)
        assertNull(editor?.background)
        activity.finish()
    }

    @Test
    fun `system status has one explicit pairing action and no automatic editor`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val controller = Robolectric.buildActivity(CgmSystemStatusActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        try {
            val statusModel = androidx.lifecycle.ViewModelProvider(activity)[CgmSystemStatusViewModel::class.java]
            assertSame(activity.application, statusModel.getApplication<android.app.Application>())
            assertNull("Cleared sensor state must remain cleared before rendering", CgmSensorStateStore(activity).read().sensor)
            awaitCondition(activity) { findText(activity.window.decorView, "Sensor verbinden") != null }
            val texts = mutableListOf<String>()
            collectText(activity.window.decorView, texts)
            assertEquals(1, texts.count { it == "Sensor verbinden" })
            assertFalse(texts.contains("Sensor trennen"))
            assertFalse(texts.contains("Fortsetzen"))
            assertNull(findEditor(activity.window.decorView))
            findText(activity.window.decorView, "Sensor verbinden")!!.performClick()
            val target = Shadows.shadowOf(activity).nextStartedActivity
            assertEquals(CgmWatchActivity::class.java.name, target.component?.className)
            assertTrue(target.getBooleanExtra(CgmWatchActivity.EXTRA_OPEN_PAIRING, false))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `overview centers the compact wordmark close to the top edge`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val state = store.read()
        store.save(state.copy(sensor = checkNotNull(state.sensor).copy(deviceAddress = "AA:BB:CC:DD:EE:FF")))
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
        try {
            val activity = controller.get()
            val root =
                activity
                    .awaitUi()
                    .window.decorView
            awaitCondition(activity) { root.findViewWithTag<View>("overview-glucose-circle") != null }
            val texts = mutableListOf<String>()
            collectText(root, texts)
            assertFalse(texts.any { it.contains("VERBUNDEN") || it.contains("SENSOREMPFANG PAUSIERT") })
            assertNull(root.findViewWithTag<View>("signal-loss-warning"))
            assertNull(findText(root, "Glukose"))
            val wordmark = checkNotNull(root.findViewWithTag<ImageView>("glucose-wordmark"))
            assertEquals(View.VISIBLE, wordmark.visibility)
            val host = wordmark.parent as ViewGroup
            val page = host.parent as ViewGroup
            val density = activity.resources.displayMetrics.density
            assertEquals(0xFF363636.toInt(), wordmark.imageTintList?.defaultColor)
            measureAndLayout(root)
            assertTrue(wordmark.width < host.width)
            assertTrue(wordmark.height <= (18 * density).roundToInt())
            assertTrue(kotlin.math.abs((wordmark.left + wordmark.right) - host.width) <= 2)
            assertTrue(page.paddingTop >= 0)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `sensor management stays outside the overview`() {
        val overview = Robolectric.buildActivity(CgmWatchActivity::class.java).also { activeControllers += it }.setup()
        val settings = Robolectric.buildActivity(CgmConnectionsActivity::class.java).also { activeControllers += it }.setup()
        val sensor = Robolectric.buildActivity(CgmSystemStatusActivity::class.java).also { activeControllers += it }.setup()
        try {
            assertNull(
                findText(
                    overview
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "Sensor trennen",
                ),
            )
            assertNull(
                findText(
                    overview
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "Pausieren",
                ),
            )
            assertNotNull(
                findText(
                    settings
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "SENSOR",
                ),
            )
            assertNotNull(
                findText(
                    sensor
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "Sensor vollständig trennen",
                ),
            )
            assertNotNull(findText(sensor.get().window.decorView, "Für andere Uhr freigeben"))
            assertTrue(
                findText(
                    sensor
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "Pausieren",
                ) != null ||
                    findText(
                        sensor
                            .get()
                            .awaitUi()
                            .window.decorView,
                        "Fortsetzen",
                    ) != null,
            )
        } finally {
            overview.pause().stop().destroy()
            settings.pause().stop().destroy()
            sensor.pause().stop().destroy()
        }
    }

    @Test
    fun `explicit code entry survives recreation without starting collection`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.ENTER_CODE.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        try {
            assertNotNull(
                findEditor(
                    controller
                        .get()
                        .awaitUi()
                        .window.decorView,
                ),
            )
            assertNotNull(
                findText(
                    controller
                        .get()
                        .awaitUi()
                        .window.decorView,
                    "Verbinden",
                ),
            )
            val root = controller.get().window.decorView
            val tile = root.findViewWithTag<View>("glucose-tile-pairing")
            assertNotNull(tile)
            assertEquals("glucose-host", (tile.parent as View).tag)
            assertNull(root.findViewWithTag<View>("overview-glucose-circle"))
            assertNotNull(root.findViewWithTag<View>("graph-scale-control"))
            val editor = findEditor(root)!!
            editor.setText("0123")
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            assertSame(editor, findEditor(root))
            assertEquals("0123", findEditor(root)!!.text.toString())
            assertTrue(editor.left >= (editor.parent as View).paddingLeft)
            assertTrue(editor.right <= (editor.parent as View).width - (editor.parent as View).paddingRight)
            assertFalse(CgmSensorStateStore(context).read().collectorEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w224dp-h224dp-round-night-xhdpi")
    fun `pairing keeps one tile height and restores uniform pill geometry`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.ENTER_CODE.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        val activity = controller.get().awaitUi()
        val model = androidx.lifecycle.ViewModelProvider(activity)[SensorConnectionViewModel::class.java]

        @Suppress("UNCHECKED_CAST")
        val flow =
            SensorConnectionViewModel::class.java
                .getDeclaredField("mutableState")
                .apply { isAccessible = true }
                .get(model) as kotlinx.coroutines.flow.MutableStateFlow<CgmPairingUiState>
        val keepScreenOn = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val heights = mutableMapOf<CgmPairingScreenStep, Int>()
        for (step in CgmPairingScreenStep.entries) {
            flow.value = CgmPairingUiState(step = step, draft = "0123", startedAt = System.currentTimeMillis())
            CgmWatchActivity::class.java
                .getDeclaredMethod("refreshScreen")
                .apply { isAccessible = true }
                .invoke(activity)
            measureAndLayout(activity.window.decorView)
            val expectedWakeFlag = if (step == CgmPairingScreenStep.ENTER_CODE) 0 else keepScreenOn
            assertEquals(expectedWakeFlag, activity.window.attributes.flags and keepScreenOn)
            val viewport = activity.window.decorView.findViewWithTag<ViewGroup>("glucose-tile-pairing")
            heights[step] = viewport.height
            assertEquals((CgmPairingTileLayout.TILE_HEIGHT_DP * activity.resources.displayMetrics.density).toInt(), viewport.height)
            val card = viewport.getChildAt(0) as CgmPairingTileLayout
            assertTrue(card.height >= viewport.height)
            val actions = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<CgmTileActionButton>()
            assertEquals(
                when (step) {
                    CgmPairingScreenStep.ENTER_CODE -> 2
                    CgmPairingScreenStep.CONNECTING -> 1
                    CgmPairingScreenStep.CONNECTED -> 0
                },
                actions.size,
            )
            if (actions.isNotEmpty()) {
                val contentWidth = card.width - card.paddingLeft - card.paddingRight
                val alarmWidth = (contentWidth * CgmAlarmDesignTokens.ACTION_WIDTH / CgmAlarmDesignTokens.SIZE).toInt()
                val expectedWidth = (contentWidth * 0.82f).toInt()
                val expectedHeight = (alarmWidth * CgmAlarmDesignTokens.ACTION_HEIGHT / CgmAlarmDesignTokens.ACTION_WIDTH).toInt()
                assertEquals(1, actions.map { it.width to it.height }.distinct().size)
                assertEquals(1, actions.map { it.textSize }.distinct().size)
                actions.forEach { button ->
                    assertEquals(expectedWidth, button.width)
                    assertEquals(expectedHeight, button.height)
                    assertTrue("BOTTOM_OVERFLOW: step=$step text=${button.text} bottom=${button.bottom} max=${card.height - card.paddingBottom}", button.bottom <= card.height - card.paddingBottom)
                    assertEquals(android.graphics.Color.WHITE, button.currentTextColor)
                    assertTrue(button.typeface.isBold || button.typeface.style == android.graphics.Typeface.BOLD)
                    assertEquals(CgmAlarmDesignTokens.BUTTON, (button.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
                }
            }
            if (step == CgmPairingScreenStep.ENTER_CODE) {
                val title = checkNotNull(findText(card, "Sensorcode eingeben"))
                val icon = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<ImageView>().single()
                val code = checkNotNull(findEditor(card))
                val outerGap = icon.top - title.bottom
                val iconGap = code.top - icon.bottom
                assertEquals(outerGap, actions.first().top - code.bottom)
                assertTrue(outerGap > iconGap)
                assertTrue(iconGap > (1 * activity.resources.displayMetrics.density).toInt())
            }
            if (step == CgmPairingScreenStep.CONNECTING) {
                val status = card.findViewWithTag<View>("pairing-progress-status")
                val progress = card.getChildAt(1)
                val description = checkNotNull(findText(card, "Der Sensor wird anhand des Kopplungscodes gesucht."))
                val code = card.findViewWithTag<TextView>("connection-sensor-code")
                assertTrue(status.bottom <= progress.top)
                assertTrue(progress.bottom <= description.top)
                val gap = (10 * activity.resources.displayMetrics.density).toInt()
                assertEquals(gap, status.paddingBottom)
                assertEquals(gap, description.paddingTop)
                assertTrue(code.bottom <= actions.single().top)
                assertTrue(actions.single().bottom <= description.top)
                assertEquals("0123", code.text.toString())
                assertEquals(android.graphics.Color.WHITE, code.currentTextColor)
                assertNull(findText(card, "Neustarten"))
                assertTrue(findText(card, "Abbrechen") is CgmTileActionButton)
                assertNull(findText(card, "Sensorcode korrigieren"))
                assertNull(findText(card, "Zurück"))
            }
            if (step == CgmPairingScreenStep.CONNECTED) {
                val check = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<ImageView>().single()
                assertEquals((26 * activity.resources.displayMetrics.density).toInt(), check.layoutParams.width)
            }
        }
        flow.value =
            CgmPairingUiState(
                step = CgmPairingScreenStep.CONNECTING,
                draft = "0123",
                startedAt = System.currentTimeMillis(),
                bondFailure = "Die Kopplungsanfrage ist fehlgeschlagen.\n".repeat(24),
            )
        CgmWatchActivity::class.java
            .getDeclaredMethod("refreshScreen")
            .apply { isAccessible = true }
            .invoke(activity)
        measureAndLayout(activity.window.decorView)
        assertEquals(0, activity.window.attributes.flags and keepScreenOn)
        val errorTile = activity.window.decorView.findViewWithTag<androidx.core.widget.NestedScrollView>("glucose-tile-pairing")
        assertEquals(heights.getValue(CgmPairingScreenStep.ENTER_CODE), errorTile.height)
        errorTile.scrollTo(0, 0)
        assertTrue(errorTile.canScrollVertically(1))
        val errorContent = errorTile.getChildAt(0) as ViewGroup
        val errorIcon = (0 until errorContent.childCount).map { errorContent.getChildAt(it) }.filterIsInstance<ImageView>().single()
        assertEquals((30 * activity.resources.displayMetrics.density).toInt(), errorIcon.layoutParams.width)
        val retry = findText(errorTile, "Neustarten") as CgmTileActionButton
        val cancel = findText(errorTile, "Abbrechen") as CgmTileActionButton
        val failureCode = errorTile.findViewWithTag<TextView>("connection-sensor-code")
        assertTrue(failureCode.bottom <= retry.top)
        assertTrue(retry.bottom <= cancel.top)
        assertTrue(cancel.bottom <= errorTile.height)
        assertEquals(cancel.width, retry.width)
        assertEquals(cancel.height, retry.height)
        assertEquals(cancel.textSize, retry.textSize, 0.01f)
        assertEquals(1, heights.values.distinct().size)
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi")
    fun `inline pairing remains inside its tile on a small round display with large text`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        `explicit code entry survives recreation without starting collection`()
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-night-xhdpi")
    fun `pairing actions keep uniform pill geometry with large text`() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        `pairing keeps one tile height and restores uniform pill geometry`()
    }

    @Test
    fun `immediate unlink preserves overview history scroll and guards duplicate taps`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val stateStore = CgmSensorStateStore(context)
        val reading = stateStore.read().lastReading!!
        runBlocking { CgmReadingDatabase(context).use { it.insert(reading) } }
        val beforeHistory = CgmReadingDatabase(context).use { it.query(limit = 300) }
        val controller = Robolectric.buildActivity(CgmWatchActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        var calls = 0
        var pending: (() -> Unit)? = null
        activity.prepareUnlinkAccess = { ready, _ -> ready() }
        activity.executeAssociationTask = { pending = it }
        activity.unlinkSensor = {
            calls++
            stateStore.save(CgmPersistedState())
            CgmUnlinkResult(CgmBondRemovalStatus.REMOVED)
        }
        try {
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val overview = content.getChildAt(0)
            val scroll = findScrollView(overview)!!
            overview.measure(View.MeasureSpec.makeMeasureSpec(454, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(454, View.MeasureSpec.EXACTLY))
            overview.layout(0, 0, 454, 454)
            scroll.scrollTo(0, 30)
            val oldY = scroll.scrollY
            activity.performSensorUnlink()
            activity.performSensorUnlink()
            assertEquals(0, calls)
            awaitCondition(activity) { pending != null }
            assertNotNull(pending)
            pending!!.invoke()
            awaitCondition(activity) { calls == 1 }
            assertEquals(1, calls)
            assertSame(overview, content.getChildAt(0))
            assertEquals(oldY, scroll.scrollY)
            assertNull(findText(overview, "App Stoppen"))
            awaitCondition(activity) { findText(overview, "Sensor verbinden") != null }
            assertNotNull(findText(overview, "Sensor verbinden"))
            assertNull(findEditor(overview))
            assertNull(findText(overview, "Sensor trennen"))
            assertEquals(beforeHistory, CgmReadingDatabase(context).use { it.query(limit = 300) })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `failed immediate unlink retains association and offers retry action`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val before = CgmSensorStateStore(context).read()
        val controller = Robolectric.buildActivity(CgmWatchActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        activity.prepareUnlinkAccess = { ready, _ -> ready() }
        activity.executeAssociationTask = { it() }
        activity.unlinkSensor = { CgmUnlinkResult(CgmBondRemovalStatus.FAILED) }
        try {
            activity.performSensorUnlink()
            awaitCondition(activity) { findText(activity.window.decorView, "Entkopplung durch Android nicht bestätigt. Sensor bleibt pausiert und kann nicht als vollständig getrennt gelten. Auf Samsung-Uhren sind BLE-Geräte im Bluetooth-Menü oft nicht sichtbar; bitte die Entkopplung hier erneut versuchen. Die Glukosehistorie bleibt erhalten.") != null }
            assertEquals(before.sensor, CgmSensorStateStore(context).read().sensor)
            assertNull(findText(activity.window.decorView, "Sensor trennen"))
            assertNull(findText(activity.window.decorView, "Sensor verbinden"))
            assertNotNull(findText(activity.window.decorView, "Entkopplung erneut versuchen"))
            assertNotNull(findText(activity.window.decorView, "Entkopplung durch Android nicht bestätigt. Sensor bleibt pausiert und kann nicht als vollständig getrennt gelten. Auf Samsung-Uhren sind BLE-Geräte im Bluetooth-Menü oft nicht sichtbar; bitte die Entkopplung hier erneut versuchen. Die Glukosehistorie bleibt erhalten."))
            assertNull(findEditor(activity.window.decorView))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(shadows = [PairingCredentialShadow::class])
    fun `cancelling pairing returns to no sensor and stops collection`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val now = System.currentTimeMillis()
        val state = CgmPersistedState(sensor = CgmSensor("pairing"), collectorEnabled = true)
        context
            .getSharedPreferences(CGM_CREDENTIAL_PREFERENCES, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("pairing_code", "test-setup")
            .apply()
        store.save(startCgmPairingAttempt(state, now))
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        val root = activity.window.decorView
        val cancel = checkNotNull(findText(root, "Abbrechen"))
        assertTrue(cancel.performClick())
        awaitCondition(activity) {
            store.read().sensor == null &&
                findText(root, "Kein Sensor\nverbunden") != null &&
                findText(root, "Sensor verbinden")?.isEnabled == true
        }
        assertFalse(store.read().collectorEnabled)
        assertNull(findText(root, "Abbrechen"))
    }

    @Test
    fun `local unlink permits new pairing without companion access`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val store = CgmSensorStateStore(context)
        val controller = Robolectric.buildActivity(CgmWatchActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        var unlinkCalls = 0
        activity.prepareUnlinkAccess = { _, failed -> failed("Systemfreigabe abgebrochen") }
        activity.unlinkSensor = {
            unlinkCalls++
            store.reset()
            CgmUnlinkResult(CgmBondRemovalStatus.REMOVED)
        }
        try {
            activity.performSensorUnlink()
            awaitCondition(activity) {
                unlinkCalls == 1 && findText(activity.window.decorView, "Sensor verbinden")?.isEnabled == true
            }
            findText(activity.window.decorView, "Sensor verbinden")!!.performClick()
            awaitCondition(activity) { findEditor(activity.window.decorView) != null }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `system back leaves explicit code entry on the overview before closing the activity`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.ENTER_CODE.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        val activity = controller.get().awaitUi()
        try {
            assertNotNull(findEditor(activity.window.decorView))
            activity.handleSystemBack()
            awaitCondition(activity) { findEditor(activity.window.decorView) == null }
            assertFalse(activity.isFinishing)
            assertNull(findEditor(activity.window.decorView))
            assertNotNull(findText(activity.window.decorView, "Sensor verbinden"))
            activity.handleSystemBack()
            assertTrue(activity.isFinishing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `new sensor start does not require companion consent for a stale old bond`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.app.Application>()
        Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.ENTER_CODE.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        val activity = controller.get().awaitUi()
        var starts = 0
        activity.prepareUnlinkAccess = { _, _ -> error("Companion consent must not gate new sensor pairing") }
        activity.executeAssociationTask = { it() }
        activity.connectSensor = { _, code ->
            assertEquals("0123", code)
            starts++
        }
        try {
            findEditor(activity.window.decorView)!!.setText("0123")
            findText(activity.window.decorView, "Verbinden")!!.performClick()
            awaitCondition(activity) { starts == 1 }
            assertEquals(1, starts)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `missing nearby device access cannot start a new sensor`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.app.Application>()
        Shadows.shadowOf(context).denyPermissions(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.ENTER_CODE.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        val activity = controller.get().awaitUi()
        var starts = 0
        activity.prepareUnlinkAccess = { _, _ -> error("Denied runtime BLE access must not trigger companion consent") }
        activity.executeAssociationTask = { it() }
        activity.connectSensor = { _, _ -> starts++ }
        try {
            findEditor(activity.window.decorView)!!.setText("0123")
            findText(activity.window.decorView, "Verbinden")!!.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, starts)
            assertTrue(CgmSystemAccess.missingBluetoothPermissions(activity).isNotEmpty())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `permissions entry opens the dedicated app permissions page`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        try {
            activity.window.decorView
                .findViewWithTag<View>("settings-category-permissions")
                .performClick()
            assertEquals(
                CgmPermissionsActivity::class.java.name,
                Shadows
                    .shadowOf(activity)
                    .nextStartedActivity.component
                    ?.className,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `only connecting can consume pairing success`() {
        val reading =
            CgmReading(
                id = "success",
                source = DataSourceId.DEXCOM_G7_WATCH,
                sensorId = "sensor",
                sessionId = "session",
                glucoseMgDl = 120.0,
                timestampEpochMs = 1_000L,
                receivedAtEpochMs = 1_000L,
                status = CgmReadingStatus.VALID,
            )
        val beforeAddress = CgmPersistedState(sensor = CgmSensor("sensor", "session"), lastReading = reading)
        assertEquals(CgmPairingScreenStep.CONNECTING, advanceCgmPairingScreen(CgmPairingScreenStep.CONNECTING, beforeAddress))
        val connected = beforeAddress.copy(sensor = beforeAddress.sensor!!.copy(deviceAddress = "AA:BB:CC:DD:EE:FF"))
        assertEquals(CgmPairingScreenStep.ENTER_CODE, advanceCgmPairingScreen(CgmPairingScreenStep.ENTER_CODE, connected))
        assertEquals(CgmPairingScreenStep.CONNECTED, advanceCgmPairingScreen(CgmPairingScreenStep.CONNECTING, connected))
        assertEquals(CgmPairingScreenStep.CONNECTED, advanceCgmPairingScreen(CgmPairingScreenStep.CONNECTED, connected))
    }

    @Test
    fun `connect action is debounced and completion is scheduled once`() {
        assertTrue(canStartCgmPairing(CgmPairingScreenStep.ENTER_CODE, false, "1234"))
        assertFalse(canStartCgmPairing(CgmPairingScreenStep.ENTER_CODE, true, "1234"))
        assertFalse(canStartCgmPairing(CgmPairingScreenStep.CONNECTING, false, "1234"))
        assertFalse(canStartCgmPairing(CgmPairingScreenStep.ENTER_CODE, false, "123"))
        assertTrue(shouldScheduleCgmPairingCompletion(CgmPairingScreenStep.CONNECTED, false))
        assertFalse(shouldScheduleCgmPairingCompletion(CgmPairingScreenStep.CONNECTED, true))
    }

    @Test
    fun `recoverable BLE errors keep pairing active but terminal errors stop it`() {
        val startedAt = 1_000_000L
        val recoverable =
            CgmPersistedState(
                pairingStartedAtEpochMs = startedAt,
                pairingDeadlineEpochMs = startedAt + 60_000L,
                lastError =
                    app.sugarlicious.sensor.protocol
                        .CgmCollectorError("G7-GATT-133", true, startedAt + 1_000L, "temporary"),
            )
        assertFalse(isTerminalCgmPairingFailure(recoverable, startedAt, startedAt + 2_000L))
        assertFalse(
            isTerminalCgmPairingFailure(
                recoverable.copy(
                    lastError =
                        app.sugarlicious.sensor.protocol
                            .CgmCollectorError("G7-AUTH-MISMATCH", true, startedAt + 1_000L, "candidate mismatch"),
                ),
                startedAt,
                startedAt + 2_000L,
            ),
        )
        assertTrue(
            isTerminalCgmPairingFailure(
                recoverable.copy(
                    lastError =
                        app.sugarlicious.sensor.protocol
                            .CgmCollectorError("G7-AUTH-204", false, startedAt + 1_000L, "rejected"),
                ),
                startedAt,
                startedAt + 2_000L,
            ),
        )
        assertFalse(isTerminalCgmPairingFailure(recoverable, startedAt, startedAt + 60_000L))
    }

    @Test
    fun `durable background pairing does not open the wizard without an explicit UI request`() {
        val state =
            CgmPersistedState(
                sensor = CgmSensor("pairing"),
                collectorEnabled = true,
                pairingAttemptId = "pairing-request",
                pairingStartedAtEpochMs = 1_000L,
                pairingDeadlineEpochMs = 2_000L,
                lastError =
                    app.sugarlicious.sensor.protocol
                        .CgmCollectorError("G7-BLE-111", true, 2_000L, "retry"),
            )

        assertNull(initialCgmPairingScreenStep(state))
        assertEquals(CgmPairingScreenStep.CONNECTING, initialCgmPairingScreenStep(state, CgmPairingScreenStep.CONNECTING))
    }

    @Test
    fun `restored connecting screen never animates a paused collector as an ongoing scan`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(CgmPersistedState())
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.CONNECTING.name) }
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
        try {
            val root =
                controller
                    .get()
                    .awaitUi()
                    .window.decorView
            assertNotNull(findText(root, "Sensorsuche pausiert"))
            assertFalse(requireNotNull(findConnectionDots(root)).isAnimating)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `connecting screen has one animated indicator and a cancel action`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val now = System.currentTimeMillis()
        CgmSensorStateStore(context).save(
            CgmPersistedState(
                sensor = CgmSensor("pairing"),
                collectorEnabled = true,
                pairingAttemptId = "pairing-request",
                pairingStartedAtEpochMs = now,
                pairingDeadlineEpochMs = now + 60_000L,
            ),
        )
        val saved = android.os.Bundle().apply { putString("pairing_step", CgmPairingScreenStep.CONNECTING.name) }
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create(saved)
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)

        assertNotNull(findConnectionDots(root))
        assertNull(findProgressBar(root))
        assertNotNull(findText(root, "Zurück"))
        activity.finish()
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `three tabs appear on connections and profile only`() {
        val pages =
            listOf(
                CgmConnectionsActivity::class.java,
                CgmSettingsActivity::class.java,
                CgmAppearanceActivity::class.java,
                CgmDirectToWatchSettingsActivity::class.java,
            )
        for (page in pages) {
            val activity =
                Robolectric
                    .buildActivity(page)
                    .also { activeControllers += it }
                    .setup()
                    .visible()
                    .get()
                    .awaitUi()
            val root = activity.window.decorView
            val pill = root.findViewWithTag<View>("sugarwear-nav-pill")
            assertNull(root.findViewWithTag<View>("nav-fingerstick"))
            if (page != CgmConnectionsActivity::class.java && page != CgmSettingsActivity::class.java) {
                assertNull(pill)
                continue
            }
            assertNotNull(pill)
            val menuScroll = findScrollView(root)
            assertNotNull(menuScroll)
            val menuContent = menuScroll!!.getChildAt(0) as ViewGroup
            assertSame(menuContent, pill.parent)
            assertSame(pill, menuContent.getChildAt(menuContent.childCount - 1))
            for (tab in listOf("overview", "connections", "profile")) {
                assertNotNull("Missing $tab on ${page.simpleName}", root.findViewWithTag<View>("nav-$tab"))
            }
            val selected = if (activity is CgmConnectionsActivity) "nav-connections" else "nav-profile"
            assertTrue(root.findViewWithTag<View>(selected).isSelected)
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `connections show lifetime segments and only available integrations`() {
        val activity =
            Robolectric
                .buildActivity(CgmConnectionsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .visible()
                .get()
                .awaitUi()
        awaitCondition(activity) {
            activity.window.decorView.findViewWithTag<View>("sensor-life-segments") != null
        }
        val root = activity.window.decorView
        val segments = root.findViewWithTag<View>("sensor-life-segments") as ViewGroup
        assertEquals(11, segments.childCount)
        assertEquals("sensor-life-grace-segment", segments.getChildAt(0).tag)
        val graceSegment = segments.getChildAt(0).layoutParams as LinearLayout.LayoutParams
        assertEquals(0.5f, graceSegment.weight, 0f)
        assertNull(root.findViewWithTag<View>("connections-health-placeholder"))
        assertNull(findText(root, "Health Connect"))
        assertTrue(root.findViewWithTag<View>("connections-share").isClickable)
        assertNull(findText(root, "Einrichtung und Uploadstatus"))
    }

    @Test
    fun `collector settings contain product sections and retain about`() {
        val activity =
            Robolectric
                .buildActivity(CgmSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)
        val headers = mutableListOf<android.view.View>()

        fun collect(view: android.view.View) {
            if (view.tag?.toString()?.startsWith("settings-category-") == true) headers += view
            if (view is ViewGroup) (0 until view.childCount).forEach { collect(view.getChildAt(it)) }
        }
        collect(root)

        assertNotNull(findText(root, "Profil"))
        assertEquals(
            listOf("alarms", "units", "appearance", "vigil", "permissions", "about").map { "settings-category-$it" },
            headers.map { it.tag.toString() },
        )
        assertTrue(headers.all { it.minimumHeight >= (48 * activity.resources.displayMetrics.density).toInt() })
        activity.finish()
    }

    @Test
    fun `associated sensor card opens sensor management`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        CgmSensorStateStore(context).save(
            CgmPersistedState(sensor = CgmSensor("test-sensor", "test-session")),
        )
        val activity =
            Robolectric
                .buildActivity(CgmConnectionsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)

        val sensorCard = checkNotNull(root.findViewWithTag<ViewGroup>("connections-manage-sensor"))
        val heading = sensorCard.getChildAt(0) as ViewGroup
        val icon = heading.getChildAt(1) as ImageView
        assertEquals(ImageView.ScaleType.MATRIX, icon.scaleType)
        sensorCard.performClick()

        assertEquals(
            CgmSystemStatusActivity::class.java.name,
            Shadows
                .shadowOf(activity)
                .nextStartedActivity.component
                ?.className,
        )
        activity.finish()
    }

    @Test
    fun `alarm settings menu opens alarm configuration and not system status`() {
        val activity =
            Robolectric
                .buildActivity(CgmSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)

        root.findViewWithTag<View>("settings-category-alarms").performClick()

        val intent = Shadows.shadowOf(activity).nextStartedActivity
        assertEquals(CgmAlarmSettingsActivity::class.java.name, intent.component?.className)
        assertFalse(intent.component?.className == CgmSystemStatusActivity::class.java.name)
        activity.finish()
    }

    @Test
    fun `direct to watch category opens complete watchface settings`() {
        val settings =
            Robolectric
                .buildActivity(CgmSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = settings.findViewById<android.view.View>(android.R.id.content)
        root.findViewWithTag<View>("settings-category-vigil").performClick()
        assertEquals(
            CgmDirectToWatchSettingsActivity::class.java.name,
            Shadows
                .shadowOf(settings)
                .nextStartedActivity.component
                ?.className,
        )

        val activity =
            Robolectric
                .buildActivity(CgmDirectToWatchSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val allTexts = mutableListOf<String>()
        val settingsRoot = activity.findViewById<View>(android.R.id.content)
        assertNotNull(findText(settingsRoot, "Vigil"))

        fun cardText(title: String): List<String> {
            settingsRoot.findViewWithTag<View>("settings-element-$title").performClick()
            val texts = mutableListOf<String>().also { collectText(settingsRoot, it) }
            allTexts += texts
            activity.onBackPressedDispatcher.onBackPressed()
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
            return texts
        }
        val glucose = cardText("Glukose")
        assertTrue("mg/dL" in glucose)
        assertTrue("Zielbereich" in glucose)
        assertTrue("Zuckerwert fett" in glucose)
        assertTrue(cardText("Alter und Skala").any { it.startsWith("Größe ·") })
        assertTrue("Farbe" in cardText("Uhrzeit"))
        assertTrue("Füllfarbe" in cardText("Trendpfeil"))
        val graph = cardText("Graph")
        assertTrue("LOW-Bereich" in graph)
        assertTrue("HIGH-Bereich" in graph)
        assertTrue("Graphkontur" in graph)
        assertTrue("Zeitachsenskala" in graph)
        assertTrue(AppearanceTerminology.GRAPH_HISTORICAL_DOT_OUTLINE in graph)
        assertTrue(graph.any { it.startsWith("Aktuell ·") })
        assertTrue(AppearanceTerminology.DELTA_UNIT in cardText("Delta und Einheit"))
        assertFalse("Horizontale Zielwert-Striche" in allTexts)
        assertFalse("Kontur · aktueller Wert" in allTexts)
        assertFalse("Range-Hintergrundfärbung" in allTexts)
        assertFalse(allTexts.any { it.startsWith("Prognose ·") })
        activity.finish()
        settings.finish()
    }

    @Test
    fun `direct to watch keeps independent unit and target range`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        context
            .getSharedPreferences(
                app.sugarlicious.protocol.DirectToWatchSettingsContract.PREFERENCES,
                android.content.Context.MODE_PRIVATE,
            ).edit()
            .clear()
            .commit()
        val store = CgmDirectToWatchSettingsStore(context)
        val thresholds = CgmThresholds(250.0, 168.0, 81.0, 50.0)

        store.saveGlucoseUnit(GlucoseUnit.MMOL_L)
        store.saveGlucoseBold(false)
        store.saveActiveAppearanceMode(AppearanceMode.LIGHT)
        assertTrue(store.saveThresholds(thresholds))

        assertEquals(GlucoseUnit.MMOL_L, store.glucoseUnit())
        assertFalse(store.glucoseBold())
        assertEquals(AppearanceMode.LIGHT, store.activeAppearanceMode(AppearanceMode.DARK))
        assertEquals(thresholds, store.thresholds())
    }

    @Test
    fun `direct settings keep prior fields when several controls update rapidly`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        context
            .getSharedPreferences(
                app.sugarlicious.protocol.DirectToWatchSettingsContract.PREFERENCES,
                android.content.Context.MODE_PRIVATE,
            ).edit()
            .clear()
            .commit()
        val store = CgmDirectToWatchSettingsStore(context)

        store.saveGraphStyle(store.graphStyle().copy(dotRadiusDp = 5f))
        store.saveGraphStyle(store.graphStyle().copy(rangeBackgroundEnabled = false))
        store.saveGraphColors(store.graphColors().copy(graphBackground = 0xFF010203.toInt()))
        store.saveGraphColors(store.graphColors().copy(rangeHigh = 0x44112233))
        store.saveTrendStyle(AppearanceMode.DARK, store.trendStyle(AppearanceMode.DARK).copy(sizePercent = 200))
        store.saveTrendStyle(AppearanceMode.DARK, store.trendStyle(AppearanceMode.DARK).copy(alpha = .4f))

        assertEquals(5f, store.graphStyle().dotRadiusDp)
        assertTrue(store.graphStyle().rangeBackgroundEnabled)
        assertEquals(0xFF010203.toInt(), store.graphColors().graphBackground)
        assertEquals(0x44112233, store.graphColors().rangeHigh)
        assertEquals(200, store.trendStyle(AppearanceMode.DARK).sizePercent)
        assertEquals(.4f, store.trendStyle(AppearanceMode.DARK).alpha)
    }

    @Test
    fun `direct to watch settings preserve the scroll view and position when a choice changes`() {
        val activity =
            Robolectric
                .buildActivity(CgmDirectToWatchSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)
        root.findViewWithTag<View>("settings-element-Glukose").performClick()
        val scroll = findScrollView(root)!!
        assertFalse(scroll.isVerticalFadingEdgeEnabled)
        assertEquals(0, scroll.verticalFadingEdgeLength)
        measureAndLayout(root)
        scroll.scrollTo(0, 180)

        findText(root, "mmol/L")!!.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertSame(scroll, findScrollView(activity.findViewById(android.R.id.content)))
        assertEquals(180, scroll.scrollY)
        activity.finish()
    }

    @Test
    fun `direct settings sliders and toggles do not rebuild or reset the page`() {
        val activity =
            Robolectric
                .buildActivity(CgmDirectToWatchSettingsActivity::class.java)
                .also { activeControllers += it }
                .setup()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)
        root.findViewWithTag<View>("settings-element-Graph").performClick()
        val scroll = findScrollView(root)!!
        measureAndLayout(root)
        scroll.scrollTo(0, 220)

        val sliderRow = findTextStartingWith(root, "Punktgröße ·")!!.parent as ViewGroup
        val seekBar = findSeekBar(sliderRow)!!
        seekBar.setProgress((seekBar.progress + 4).coerceAtMost(seekBar.max), true)
        val toggleRow = findText(root, "Graphkontur")!!.parent as ViewGroup
        val toggle = (0 until toggleRow.childCount).map { toggleRow.getChildAt(it) }.filterIsInstance<Switch>().single()
        toggle.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertSame(scroll, findScrollView(activity.findViewById(android.R.id.content)))
        assertEquals(220, scroll.scrollY)
        activity.finish()
    }

    @Test
    fun `collector overview contains only primary data and action elements`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val texts = mutableListOf<String>()
        collectText(activity.findViewById(android.R.id.content), texts)

        assertFalse(texts.any { it.contains("3h Verlauf", ignoreCase = true) })
        assertTrue(texts.any { it == "Diagramm · 3h" || it.startsWith("Diagramm · 3h · ") })
        assertFalse(texts.any { it.contains("Watch Direct", ignoreCase = true) })

        assertFalse(texts.contains("Systemstatus"))
        assertFalse(texts.contains("SugarWear"))
        assertFalse(texts.contains("by Sugarlicious"))
        assertFalse(texts.contains("SENSOR"))
        assertFalse(texts.contains("VERBINDUNG"))
        assertFalse(texts.contains("ZEITPLANUNG"))
        assertFalse(texts.contains("DIAGNOSE"))
        assertFalse(texts.any { it == "Sensor einrichten" || it == "Sensor neu verbinden" })
        assertFalse(texts.any { it == "Collector starten" || it == "Collector stoppen" })
        assertFalse(texts.contains("←"))
        val root = activity.findViewById<View>(android.R.id.content)
        val pill = root.findViewWithTag<View>("sugarwear-nav-pill")
        assertNotNull(pill)
        assertSame(findScrollView(root)?.getChildAt(0), pill.parent)
        assertNotNull(root.findViewWithTag<View>("nav-overview"))
        assertNotNull(root.findViewWithTag<View>("nav-connections"))
        assertNotNull(root.findViewWithTag<View>("nav-profile"))
        assertNull(findText(root, "Einstellungen"))
        assertNull(findImageByDescription(root, "SugarWear"))
        activity.finish()
    }

    @Test
    fun `new reading updates existing graph and preserves scroll position`() {
        val controller =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
        val activity = controller.get().awaitUi()
        val before = findGraph(activity.findViewById(android.R.id.content))
        assertNotNull(before)
        val scroll = findScrollView(activity.findViewById(android.R.id.content))!!
        measureAndLayout(activity.findViewById(android.R.id.content))
        // Use an interior offset so a shorter card can settle without clamping to the bottom.
        scroll.scrollTo(0, 64)
        val scrollBefore = scroll.scrollY
        assertTrue(scrollBefore > 0)

        val now = System.currentTimeMillis()
        runBlocking {
            val database = CgmReadingDatabase(activity)
            try {
                database.insert(
                    CgmReading(
                        id = "ui-refresh-${System.nanoTime()}",
                        source = DataSourceId.DEXCOM_G7_WATCH,
                        sensorId = "sensor-ui-refresh",
                        sessionId = "session-ui-refresh",
                        glucoseMgDl = 123.0,
                        timestampEpochMs = now,
                        receivedAtEpochMs = now + 1_000L,
                        trend = Trend.FLAT,
                        status = CgmReadingStatus.VALID,
                    ),
                )
            } finally {
                database.close()
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val after = findGraph(activity.findViewById(android.R.id.content))
        assertNotNull(after)
        assertSame(before, after)
        assertEquals(scrollBefore, scroll.scrollY)

        controller.pause().stop().destroy()
    }

    @Test
    fun `overview opens profile from the permanent footer`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val root = activity.findViewById<android.view.View>(android.R.id.content)

        assertNull(findText(root, "Systemstatus"))

        val profile = root.findViewWithTag<View>("nav-profile")
        assertNotNull(profile)
        assertTrue(profile.minimumHeight >= (48 * activity.resources.displayMetrics.density).toInt())
        profile.performClick()
        assertEquals(
            CgmSettingsActivity::class.java.name,
            Shadows
                .shadowOf(activity)
                .nextStartedActivity.component
                ?.className,
        )
        activity.finish()
    }

    private fun findImageByDescription(
        root: android.view.View,
        description: String,
    ): ImageView? {
        if (root is ImageView && root.contentDescription?.toString() == description) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findImageByDescription(root.getChildAt(index), description)?.let { return it }
            }
        }
        return null
    }

    private fun findProgressBar(root: android.view.View): ProgressBar? {
        if (root is ProgressBar) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) findProgressBar(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun findConnectionDots(root: android.view.View): CgmConnectionDotsView? {
        if (root is CgmConnectionDotsView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findConnectionDots(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `collector overview renders the glucose trend circle for a live reading`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        val now = System.currentTimeMillis() - 4 * 60_000L
        val reading =
            CgmReading(
                id = "canonical-trend-${System.nanoTime()}",
                source = DataSourceId.DEXCOM_G7_WATCH,
                sensorId = "1234",
                sessionId = "layout-session",
                glucoseMgDl = 123.0,
                timestampEpochMs = now,
                receivedAtEpochMs = now,
                trend = Trend.FORTY_FIVE_UP,
                deltaMgDl = 1.0,
                status = CgmReadingStatus.VALID,
            )
        runBlocking {
            CgmReadingDatabase(context).let { database ->
                try {
                    database.insert(reading)
                } finally {
                    database.close()
                }
            }
        }
        CgmSensorStateStore(context).save(
            CgmSensorStateStore(context).read().copy(
                sensor = CgmSensor(reading.sensorId, reading.sessionId, deviceAddress = "AA:BB:CC:DD:EE:FF"),
                collectorEnabled = true,
                lastReading = reading,
            ),
        )
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val root = activity.findViewById<View>(android.R.id.content)
        awaitCondition(activity) { root.findViewWithTag<View>("overview-glucose-circle") != null }
        val circle = root.findViewWithTag<View>("overview-glucose-circle")
        assertTrue(circle is androidx.compose.ui.platform.ComposeView)
        assertEquals("glucose-host", (circle.parent as View).tag)
        assertNull(circle.background)
        measureAndLayout(activity.window.decorView)
        val viewport = checkNotNull(findScrollView(root))
        val graph = root.findViewWithTag<View>("overview-graph-host")
        val circleBounds = android.graphics.Rect(0, 0, circle.width, circle.height)
        val graphBounds = android.graphics.Rect(0, 0, graph.width, graph.height)
        viewport.offsetDescendantRectToMyCoords(circle, circleBounds)
        viewport.offsetDescendantRectToMyCoords(graph, graphBounds)
        val density = activity.resources.displayMetrics.density
        val tileSide = (centeredGlucoseCircleSideDp(minOf(viewport.width, viewport.height) / density) * density).toInt()
        assertEquals(tileSide, circle.width)
        val logo = root.findViewWithTag<View>("glucose-wordmark")
        val logoBounds = android.graphics.Rect(0, 0, logo.width, logo.height)
        viewport.offsetDescendantRectToMyCoords(logo, logoBounds)
        assertEquals((GLUCOSE_WORDMARK_GAP_DP * density).toInt(), circleBounds.top - logoBounds.bottom)
        assertTrue(kotlin.math.abs(circleBounds.centerY() - viewport.height / 2) <= 1)
        assertTrue("Graph header should start below the opening viewport", graphBounds.top >= viewport.height)
        val graphHeading = root.findViewWithTag<TextView>("graph-scale-control")
        assertTrue(graphHeading.text.matches(Regex("Diagramm · [0-9]+h · 4m · \\+1")))
        assertEquals(ArcIndicator(centerAngle = -45f, sweepAngle = 40f, triangleCount = 1), reading.trend.toArcIndicator())
        activity.finish()
    }

    @Test
    fun `system status separates operational controls from preserved technical detail pages`() {
        val controller = Robolectric.buildActivity(CgmSystemStatusActivity::class.java).also { activeControllers += it }.setup()
        val activity = controller.get().awaitUi()
        val before = CgmSensorStateStore(activity).read()
        try {
            val texts = mutableListOf<String>()
            collectText(activity.window.decorView, texts)
            assertTrue(texts.contains("Systemstatus"))
            assertFalse(texts.contains("GATT verbunden"))
            assertFalse(texts.contains("Sensorcode"))
            assertTrue(texts.any { it == "Sensor verbinden" || it == "Sensor vollständig trennen" })
            val pages =
                mapOf(
                    "Sensor" to listOf("Sensorcode", "GTIN", "Seriennummer", "Sensorstart · berechnet", "Sensorende · berechnet", "Kulanzende · berechnet"),
                    "Verbindung" to listOf("Reconnect-Strategie", "Empfohlene Aktion"),
                    "Zeitplanung und Rechte" to listOf("Nächster Reconnect", "Geräte in der Nähe"),
                    "LIVE COLLECTOR STATUS" to listOf("Aktueller Attempt", "FGS"),
                    "Hardwaretest" to listOf("GATT verbunden", "Erwartete Fenster"),
                    "Diagnose" to listOf("Aktiver Attempt", "Fehlercode"),
                )
            pages.forEach { (key, fields) ->
                activity.window.decorView
                    .findViewWithTag<View>("status-details-$key")
                    .performClick()
                texts.clear()
                collectText(activity.window.decorView, texts)
                fields.forEach { assertTrue("Missing $key field $it", texts.contains(it)) }
                activity.onBackPressedDispatcher.onBackPressed()
                org.robolectric.Shadows
                    .shadowOf(android.os.Looper.getMainLooper())
                    .idle()
                assertFalse(activity.isFinishing)
            }
            assertEquals(before, CgmSensorStateStore(activity).read())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h400dp")
    fun `period change updates only graph state and preserves screen and scroll`() {
        val activity =
            Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .also { activeControllers += it }
                .also { activeControllers += it }
                .create()
                .start()
                .resume()
                .visible()
                .get()
                .awaitUi()
        val rootBefore = activity.findViewById<android.view.View>(android.R.id.content).let { (it as ViewGroup).getChildAt(0) }
        val graphBefore = findGraph(rootBefore)!!
        val scroll = findScrollView(rootBefore)!!
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        scroll.scrollTo(0, 80)
        val originalScrollY = scroll.scrollY
        val originalGeometry = "scroll=${scroll.width}x${scroll.height}, content=${scroll.getChildAt(0).width}x${scroll.getChildAt(0).height}, root=${rootBefore.width}x${rootBefore.height}"
        assertEquals(80, originalScrollY)

        val scale = rootBefore.findViewWithTag<TextView>("graph-scale-control")
        val scaleBefore = scale.text.toString()
        assertTrue(scaleBefore.startsWith("Diagramm · 3h"))
        scale.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val rootAfter = activity.findViewById<android.view.View>(android.R.id.content).let { (it as ViewGroup).getChildAt(0) }
        assertSame(rootBefore, rootAfter)
        assertSame(graphBefore, findGraph(rootAfter))
        assertEquals(scaleBefore.replaceFirst("Diagramm · 3h", "Diagramm · 6h"), scale.text.toString())
        assertEquals("Before: $originalGeometry; after: scroll=${scroll.width}x${scroll.height}, content=${scroll.getChildAt(0).width}x${scroll.getChildAt(0).height}, root=${rootAfter.width}x${rootAfter.height}", originalScrollY, scroll.scrollY)
        activity.finish()
    }

    private fun collectText(
        view: android.view.View,
        output: MutableList<String>,
    ) {
        if (view is TextView) output += view.text?.toString().orEmpty()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectText(view.getChildAt(index), output)
        }
    }

    private fun findSeekBar(view: View): SeekBar? {
        if (view is SeekBar) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findSeekBar(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun findGraph(view: android.view.View): CgmCollectorGraphView? {
        if (view is CgmCollectorGraphView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findGraph(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun findScrollView(view: android.view.View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findScrollView(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun findText(
        view: android.view.View,
        value: String,
    ): TextView? {
        if (view is TextView && view.text?.toString() == value) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findText(view.getChildAt(index), value)?.let { return it }
        return null
    }

    private fun findEditor(view: android.view.View): android.widget.EditText? {
        if (view is android.widget.EditText) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findEditor(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun findTextStartingWith(
        view: android.view.View,
        value: String,
    ): TextView? {
        if (view is TextView && view.text?.toString()?.startsWith(value) == true) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findTextStartingWith(view.getChildAt(index), value)?.let { return it }
        return null
    }

    private fun assertStatusFillsOpeningViewport(root: View) {
        measureAndLayout(root)
        val viewport = checkNotNull(findScrollView(root))
        val graph = root.findViewWithTag<ViewGroup>("overview-graph-host")
        val card = root.findViewWithTag<View>("overview-status-card")
        val warning = root.findViewWithTag<View>("overview-no-alarms")
        val status = root.findViewWithTag<View>("overview-status")
        val logo = root.findViewWithTag<View>("glucose-wordmark")
        val cardBounds = android.graphics.Rect(0, 0, card.width, card.height)
        val graphBounds = android.graphics.Rect(0, 0, graph.width, graph.height)
        val statusBounds = android.graphics.Rect(0, 0, status.width, status.height)
        viewport.offsetDescendantRectToMyCoords(card, cardBounds)
        viewport.offsetDescendantRectToMyCoords(graph, graphBounds)
        viewport.offsetDescendantRectToMyCoords(status, statusBounds)
        assertEquals(View.GONE, logo.visibility)
        assertNotNull(findText(warning, "Keine Alarme"))
        assertTrue(warning.bottom <= card.top)
        val graphHeight = graph.getChildAt(1).height
        assertTrue(card.height >= graphHeight)
        assertFalse(card is ScrollView)
        assertEquals(graph.getChildAt(1).width, card.width)
        assertTrue("Status card must start inside the opening viewport: $cardBounds", cardBounds.top in 0 until viewport.height)
        assertTrue("Status card must be horizontally centered: $cardBounds", kotlin.math.abs(cardBounds.centerX() - viewport.width / 2) <= 1)
        val compactCenter = statusBounds.centerY() - (card.height - graphHeight) / 2
        assertTrue("Larger status cards grow downward: $statusBounds", kotlin.math.abs(compactCenter - viewport.height / 2) <= 1)
        assertTrue("Graph header must start below the opening viewport", graphBounds.top >= viewport.height)
    }

    private fun measureAndLayout(view: android.view.View) {
        val size = if (view.resources.configuration.isScreenRound) view.resources.displayMetrics.widthPixels else 400
        view.measure(
            android.view.View.MeasureSpec
                .makeMeasureSpec(size, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec
                .makeMeasureSpec(size, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, size, size)
    }

    private fun containsNativeButton(view: android.view.View): Boolean {
        if (view is Button) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (containsNativeButton(view.getChildAt(index))) return true
            }
        }
        return false
    }
}
