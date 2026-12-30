package app.sugarwear

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.uishared.ScrollSafeSwitch
import app.sugarlicious.uishared.WearSettingsUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmSettingsPresentationTest {
    @get:org.junit.Rule val mainDispatcher = CgmMainDispatcherRule()

    @Test
    @Config(sdk = [37], qualifiers = "w226dp-h226dp-round-night-xhdpi")
    fun `new round menus use wide cards with compact rows and retain touch targets`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val page = LinearLayout(context).apply { applyCgmMenuPadding() }
        val row = WearSettingsUi.navigationRow(context, "Alarme", "Aktiv", Color.WHITE, Color.GRAY) {}
        val originalPadding = row.paddingTop
        page.addView(cgmMenuGroup(context, listOf(row), Color.DKGRAY))
        assertEquals(WearSettingsUi.dp(context, 6), page.paddingLeft)
        assertEquals(page.paddingLeft, page.paddingRight)
        assertTrue(row.paddingTop < originalPadding)
        assertTrue(row.minimumHeight >= WearSettingsUi.dp(context, 48))
    }

    @Test
    fun `about places the untinted wordmark above a centered installed version`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val decor = activity.window.decorView
        try {
            awaitReady(activity)
            val labels = descendants(decor).filterIsInstance<TextView>()
            val headingColor = Color.rgb(183, 217, 165)
            assertEquals(headingColor, labels.single { it.text == "Profil" }.currentTextColor)
            assertTrue(labels.none { it.text.toString() in setOf("ALARME", "DARSTELLUNG", "SYSTEM") })
            assertEquals(Color.WHITE, labels.single { it.text == "Alarme" }.currentTextColor)
            val active = decor.findViewWithTag<ViewGroup>("nav-profile").getChildAt(0) as ImageView
            val inactive = decor.findViewWithTag<ViewGroup>("nav-overview").getChildAt(0) as ImageView
            val themeAccent = android.util.TypedValue()
            assertTrue(activity.theme.resolveAttribute(android.R.attr.colorAccent, themeAccent, true))
            assertEquals(headingColor, themeAccent.data)
            assertEquals(headingColor, WearSettingsUi.accent(activity))
            assertEquals(headingColor, active.imageTintList?.defaultColor)
            assertEquals(app.sugarlicious.uishared.WearSettingsUi.MENU_SECONDARY, inactive.imageTintList?.defaultColor)
            decor.findViewWithTag<View>("settings-category-about").performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val wordmark = checkNotNull(decor.findViewWithTag<ImageView>("about-wordmark"))
            val version = checkNotNull(decor.findViewWithTag<TextView>("about-version"))
            val card = wordmark.parent as LinearLayout
            assertEquals(version, card.getChildAt(card.indexOfChild(wordmark) + 1))
            assertEquals(null, wordmark.imageTintList)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, wordmark.layoutParams.width)
            assertTrue(card.paddingLeft > 0 && card.paddingLeft == card.paddingRight)
            assertTrue((version.layoutParams as LinearLayout.LayoutParams).topMargin > 0)
            assertEquals(Gravity.CENTER, version.gravity)
            assertEquals("Version ${app.sugarlicious.uishared.AppReleaseInfo.version(activity)}", version.text.toString())
            assertTrue(descendants(card).filterIsInstance<TextView>().none { it.text == "SugarWear" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `fifteenth version tap toggles both Sugarstyle menus across launches`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val decor = activity.window.decorView
        val tags = listOf("settings-category-in_app", "settings-category-tiles")

        fun appearanceTitles(root: View): List<String> {
            val group = checkNotNull(root.findViewWithTag<View>("settings-category-vigil")).parent as View
            val titles = setOf("Diagramm-Höhe", "Einheiten", "In-App", "Tiles", "Vigil")
            return descendants(group)
                .filterIsInstance<TextView>()
                .map { it.text.toString() }
                .filter { it in titles }
                .toList()
        }

        fun assertSugarstyleRows(root: View) {
            assertEquals(listOf("Diagramm-Höhe", "Einheiten", "In-App", "Tiles", "Vigil"), appearanceTitles(root))
            tags.forEach { tag ->
                val row = checkNotNull(root.findViewWithTag<View>(tag))
                assertTrue(descendants(row).filterIsInstance<TextView>().any { it.text == "Sugarstyle mode" })
            }
        }

        try {
            awaitReady(activity)
            tags.forEach { assertNull(decor.findViewWithTag<View>(it)) }
            assertEquals(listOf("Diagramm-Höhe", "Einheiten", "Vigil"), appearanceTitles(decor))
            decor.findViewWithTag<View>("settings-category-about").performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val version = checkNotNull(decor.findViewWithTag<View>("about-version"))
            repeat(14) { assertTrue(version.performClick()) }
            shadowOf(android.os.Looper.getMainLooper()).idle()
            tags.forEach { assertNull(decor.findViewWithTag<View>(it)) }

            assertTrue(version.performClick())
            awaitReady(activity) { decor.findViewWithTag<View>(tags.first()) != null }
            assertSugarstyleRows(decor)
        } finally {
            controller.pause().stop().destroy()
        }

        val reopened = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup().visible()
        try {
            awaitReady(reopened.get())
            val root = reopened.get().window.decorView
            assertSugarstyleRows(root)
            root.findViewWithTag<View>("settings-category-about").performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val version = checkNotNull(root.findViewWithTag<View>("about-version"))
            repeat(14) { assertTrue(version.performClick()) }
            assertSugarstyleRows(root)
            assertTrue(version.performClick())
            awaitReady(reopened.get()) { root.findViewWithTag<View>(tags.first()) == null }
            tags.forEach { assertNull(root.findViewWithTag<View>(it)) }
            assertFalse(reopened.get().isSugarstyleModeEnabled())
        } finally {
            reopened.pause().stop().destroy()
        }
    }

    @Test
    fun `profile owns diagram height and retains the selected scale in the configured unit`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val settings = CgmDirectToWatchSettingsStore(activity)
        settings.saveGlucoseUnit(app.sugarlicious.model.GlucoseUnit.MMOL_L)
        try {
            awaitReady(activity)
            var row: View = descendants(activity.window.decorView).filterIsInstance<TextView>().single { it.text == "Diagramm-Höhe" }
            while (!row.isClickable) row = row.parent as View
            row.performClick()
            val dialog = ShadowDialog.getLatestDialog()
            val decor = checkNotNull(dialog.window).decorView
            descendants(decor)
                .filterIsInstance<TextView>()
                .single { it.text == "13,9 mmol/L" }
                .performClick()
            assertEquals(250, settings.graphMaximumMgDl())
            row.performClick()
            val reopened = ShadowDialog.getLatestDialog()
            val reopenedDecor = checkNotNull(reopened.window).decorView
            val selected =
                descendants(reopenedDecor)
                    .filterIsInstance<TextView>()
                    .single { it.text == "13,9 mmol/L" }
            assertTrue(selected.isSelected)
            reopened.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `profile units show only the menu title and use the same persistent setting as Vigil`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            awaitReady(activity)
            val units = activity.window.decorView.findViewWithTag<View>("settings-category-units")
            val labels =
                descendants(units)
                    .filterIsInstance<TextView>()
                    .map { it.text.toString() }
                    .toList()
            assertEquals(listOf("Einheiten"), labels)
            units.performClick()
            val dialog = ShadowDialog.getLatestDialog()
            descendants(checkNotNull(dialog.window).decorView)
                .filterIsInstance<TextView>()
                .single { it.text == "mmol/L" }
                .performClick()
            val settings = CgmDirectToWatchSettingsStore(activity)
            val mmol = app.sugarlicious.model.GlucoseUnit.MMOL_L
            for (attempt in 0 until 200) {
                if (settings.glucoseUnit() == mmol) break
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(mmol, settings.glucoseUnit())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `saving a slider keeps its current control until the latest write completes`() {
        val controller = Robolectric.buildActivity(CgmAppearanceActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            awaitReady(activity)
            activity.window.decorView
                .findViewWithTag<View>("settings-element-Glukosewert")
                .performClick()
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(50))
            val slider = descendants(activity.window.decorView).filterIsInstance<android.widget.SeekBar>().single()
            val model = androidx.lifecycle.ViewModelProvider(activity)[CgmAppearanceSettingsViewModel::class.java]
            val worker =
                CgmAppearanceSettingsViewModel::class.java
                    .getDeclaredField("worker")
                    .apply { isAccessible = true }
                    .get(model)

            @Suppress("UNCHECKED_CAST")
            val flow =
                CgmSettingsWorker::class.java
                    .getDeclaredField("mutableState")
                    .apply { isAccessible = true }
                    .get(worker) as kotlinx.coroutines.flow.MutableStateFlow<CgmSettingsIoState<CgmAppearanceSettingsSnapshot>>
            val baseline = checkNotNull(flow.value.snapshot)
            slider.progress += 1
            flow.value = flow.value.copy(loading = true)
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(50))
            org.junit.Assert.assertSame(slider, descendants(activity.window.decorView).filterIsInstance<android.widget.SeekBar>().single())
            flow.value = CgmSettingsIoState(snapshot = baseline.copy(glucoseScalePercent = baseline.glucoseScalePercent + 1), loading = false)
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(50))
            assertEquals(baseline.glucoseScalePercent + 1, descendants(activity.window.decorView).filterIsInstance<android.widget.SeekBar>().single().progress + app.sugarlicious.model.GlucoseTrendSizing.MIN_SCALE_PERCENT)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `each plus and minus tap persists once without leaving the settings menu`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = CgmAppearanceStore(context)
        preferences.setGlucoseScalePercent(100)
        val controller = Robolectric.buildActivity(CgmAppearanceActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            awaitReady(activity)
            activity.window.decorView
                .findViewWithTag<View>("settings-element-Glukosewert")
                .performClick()
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(50))
            for ((label, expected) in listOf("+" to 101, "+" to 102, "−" to 101, "−" to 100, "+" to 101)) {
                descendants(activity.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == label }.performClick()
                val deadline =
                    System.nanoTime() +
                        java.util.concurrent.TimeUnit.SECONDS
                            .toNanos(5)
                while (System.nanoTime() < deadline) {
                    org.robolectric.Shadows
                        .shadowOf(android.os.Looper.getMainLooper())
                        .idleFor(java.time.Duration.ofMillis(16))
                    val slider = descendants(activity.window.decorView).filterIsInstance<android.widget.SeekBar>().single()
                    if (preferences.glucoseScalePercent() == expected && slider.progress + app.sugarlicious.model.GlucoseTrendSizing.MIN_SCALE_PERCENT == expected) break
                    Thread.sleep(2)
                }
                assertEquals(expected, preferences.glucoseScalePercent())
                assertEquals(expected, descendants(activity.window.decorView).filterIsInstance<android.widget.SeekBar>().single().progress + app.sugarlicious.model.GlucoseTrendSizing.MIN_SCALE_PERCENT)
                org.junit.Assert.assertFalse(activity.isFinishing)
                org.junit.Assert.assertFalse(activity.isDestroyed)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `settings remain readable with a light or customized display palette`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = CgmAppearanceStore(context)
        store.save(AppearanceMode.LIGHT, CgmAppearanceRole.MENU_TEXT_PRIMARY, Color.BLACK)
        store.save(AppearanceMode.LIGHT, CgmAppearanceRole.MENU_SURFACE, Color.WHITE)
        val palette = store.load(AppearanceMode.LIGHT)

        assertEquals(Color.BLACK, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        assertEquals(Color.WHITE, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))

        val darkPalette = store.load(AppearanceMode.DARK)
        assertEquals(WearSettingsUi.MENU_TEXT, darkPalette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        assertEquals(WearSettingsUi.MENU_SURFACE, darkPalette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
    }

    @Test
    @Config(qualifiers = "w227dp-h227dp-round")
    fun `appearance keeps choice labels unconstrained and does not save on construction`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CgmAppearanceStore(context).load(AppearanceMode.DARK)
        val preferences = context.getSharedPreferences("g7_appearance", Context.MODE_PRIVATE)
        val before = preferences.all.toMap()
        val controller = Robolectric.buildActivity(CgmAppearanceActivity::class.java).setup().visible()
        try {
            awaitReady(controller.get())
            val labels = descendants(controller.get().window.decorView).filterIsInstance<TextView>().toList()
            assertTrue(labels.any { it.text.toString() == "Glukosewert" })
            assertTrue(labels.any { it.text.toString() == "Trendpfeil" })
            assertTrue(labels.any { it.text.toString() == "Graph" })
            assertTrue(labels.any { it.text.toString() == "Glukosekreis" })
            labels.filter { it.text.toString() in listOf("Hell", "Dunkel") }.forEach {
                assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, it.layoutParams.height)
            }
            assertEquals(before, preferences.all)
            val root = controller.get().window.decorView
            root.findViewWithTag<View>("settings-element-Glukosekreis").performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            for (part in CirclePart.entries) {
                root.findViewWithTag<View>("circle-part-${part.name}").performClick()
                val controls = CircleControl.entries.filter { it.part == part && it != CircleControl.STATIC_COLOR }
                shadowOf(android.os.Looper.getMainLooper()).idle()
                controls.forEach { checkNotNull(root.findViewWithTag<View>("circle-control-${it.name}")) }
                controller.get().onBackPressedDispatcher.onBackPressed()
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            assertEquals(before, preferences.all)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `appearance categories open individually and preserve all saved values`() {
        for (type in listOf(CgmAppearanceActivity::class.java, CgmDirectToWatchSettingsActivity::class.java)) {
            val controller = Robolectric.buildActivity(type).setup().visible()
            val activity = controller.get()
            try {
                awaitReady(activity)
                val prefs =
                    listOf("g7_appearance", app.sugarlicious.protocol.DirectToWatchSettingsContract.PREFERENCES)
                        .associateWith { activity.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() }
                val tags = descendants(activity.window.decorView).mapNotNull { (it.tag as? String)?.takeIf { tag -> tag.startsWith("settings-element-") } }.toList()
                assertTrue(tags.isNotEmpty())
                for (tag in tags) {
                    activity.window.decorView
                        .findViewWithTag<View>(tag)
                        .performClick()
                    assertTrue(descendants(activity.window.decorView).none { it.tag == tag })
                    activity.onBackPressedDispatcher.onBackPressed()
                    org.robolectric.Shadows
                        .shadowOf(android.os.Looper.getMainLooper())
                        .idle()
                    assertTrue(descendants(activity.window.decorView).any { it.tag == tag })
                }
                prefs.forEach { (name, before) -> assertEquals(before, activity.getSharedPreferences(name, Context.MODE_PRIVATE).all) }
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `alarm tone switches apply directly and clearing the shared choice restores individual tones`() {
        val controller = Robolectric.buildActivity(CgmAlarmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val mainLooper = shadowOf(android.os.Looper.getMainLooper())
        val high = SugarWearAlarmType.HIGH
        val labels = listOf("Leise", "Normal", "Laut")

        fun clickRow(text: String) {
            var target: View = descendants(activity.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == text }
            while (!target.isClickable) target = target.parent as View
            target.performClick()
        }

        fun switches() =
            descendants(activity.window.decorView)
                .filterIsInstance<ScrollSafeSwitch>()
                .filter { it.text.toString() in labels }
                .toList()

        fun vibrateSwitch() =
            descendants(activity.window.decorView)
                .filterIsInstance<ScrollSafeSwitch>()
                .single { it.text.toString() == "Vibrieren" }

        fun openHighAlarm() {
            descendants(activity.window.decorView).single { it.contentDescription == "Primär bearbeiten" }.performClick()
            clickRow(cgmAlarmTitle(high))
        }

        fun returnToOverview() {
            repeat(2) {
                activity.onBackPressedDispatcher.onBackPressed()
                mainLooper.idle()
            }
        }

        fun checkSwitches(vararg selected: String) {
            assertEquals(labels, switches().map { it.text.toString() })
            assertEquals(selected.toList(), switches().filter { it.isChecked }.map { it.text.toString() })
        }

        fun toggleTone(label: String, vararg selected: String) {
            switches().single { it.text.toString() == label }.performClick()
            checkSwitches(*selected)
            mainLooper.idle()
            checkSwitches(*selected)
        }

        try {
            awaitReady(activity)
            checkSwitches()
            openHighAlarm()
            checkSwitches("Normal")
            toggleTone("Leise", "Leise")
            returnToOverview()
            toggleTone("Normal", "Normal")
            toggleTone("Laut", "Laut")
            assertEquals(SugarWearAlarmSoundLevel.LOUD, CgmAlarmSettingsStore.read(activity).globalSoundLevel)
            vibrateSwitch().performClick()
            mainLooper.idle()

            openHighAlarm()
            checkSwitches("Laut")
            assertTrue(switches().none { it.isEnabled })
            assertTrue(vibrateSwitch().isChecked)
            assertFalse(vibrateSwitch().isEnabled)
            val shared = CgmAlarmSettingsStore.read(activity)
            assertEquals(SugarWearAlarmSoundLevel.SOFT, shared.ruleFor(high).soundLevel)
            assertEquals(SugarWearAlarmSoundLevel.LOUD, shared.soundLevelFor(high))
            assertEquals(SugarWearAlarmSoundLevel.NORMAL, shared.ruleFor(SugarWearAlarmType.LOW).soundLevel)

            returnToOverview()
            checkSwitches("Laut")
            toggleTone("Laut")
            vibrateSwitch().performClick()
            mainLooper.idle()
            assertEquals(SugarWearAlarmSoundLevel.SOFT, CgmAlarmSettingsStore.read(activity).soundLevelFor(high))
            openHighAlarm()
            checkSwitches("Leise")
            assertTrue(switches().all { it.isEnabled })
            assertFalse(vibrateSwitch().isChecked)
            assertTrue(vibrateSwitch().isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `quiet modes are inline and their drawers require a positive duration`() {
        val controller = Robolectric.buildActivity(CgmAlarmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            awaitReady(activity)
            for (tag in listOf("graph-quick-vibrate", "graph-quick-mute")) {
                descendants(activity.window.decorView).single { it.tag == tag }.performClick()
                val dialog =
                    org.robolectric.shadows.ShadowDialog
                        .getLatestDialog()
                shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
                val decor = checkNotNull(dialog.window).decorView
                val width = View.MeasureSpec.makeMeasureSpec(384, View.MeasureSpec.EXACTLY)
                val height = View.MeasureSpec.makeMeasureSpec(384, View.MeasureSpec.AT_MOST)
                decor.measure(width, height)
                decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
                val views = descendants(decor).toList()
                val slider = views.filterIsInstance<android.widget.SeekBar>().single()
                val activate = views.filterIsInstance<TextView>().single { it.text.toString() == "Aktivieren" }
                assertFalse(activate.isEnabled)
                slider.progress = 59
                assertTrue(activate.isEnabled)
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "59 min" })
                slider.progress = 60
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "1 h" })
                slider.progress = 65
                assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "Unbegrenzt" })
                slider.progress = 0
                assertFalse(activate.isEnabled)
                views.filterIsInstance<TextView>().single { it.text.toString() == "Abbrechen" }.performClick()
                assertTrue(dialog.isShowing)
                shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
                assertFalse(dialog.isShowing)
                assertEquals(null, CgmAlarmSettingsStore.read(activity).quietModeAt(System.currentTimeMillis()))
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round")
    fun `only the secondary profile exposes a weekday plan`() {
        val controller = Robolectric.buildActivity(CgmAlarmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val mainLooper = shadowOf(android.os.Looper.getMainLooper())

        fun views() = descendants(activity.window.decorView)

        try {
            awaitReady(activity)
            assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == "Planung" })
            views().single { it.contentDescription == "Primär bearbeiten" }.performClick()
            assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == "Planung" })
            assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == cgmAlarmTitle(SugarWearAlarmType.SENSOR_END_24H) })
            assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == cgmAlarmTitle(SugarWearAlarmType.SENSOR_GRACE_START) })
            activity.onBackPressedDispatcher.onBackPressed()
            mainLooper.idle()
            views().single { it.contentDescription == "Sekundär bearbeiten" }.performClick()
            views().filterIsInstance<ScrollSafeSwitch>().single { it.text.toString() == "Planung" }.performClick()
            mainLooper.idle()
            val days = views().filterIsInstance<TextView>().single { it.text.toString() == "Tage" }
            (days.parent.parent as View).performClick()
            val dialog =
                org.robolectric.shadows.ShadowDialog
                    .getLatestDialog()
            val labels =
                descendants(checkNotNull(dialog.window).decorView)
                    .filterIsInstance<TextView>()
                    .toList()
            val monday = labels.single { it.contentDescription == "Montag" }
            assertTrue(monday.isSelected)
            monday.performClick()
            assertFalse(monday.isSelected)
            labels.single { it.text.toString() == "Speichern" }.performClick()
            mainLooper.idle()
            assertTrue(views().filterIsInstance<TextView>().any { it.text.toString() == "Di Mi Do Fr Sa So" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `alarm list opens each type without triggering or changing an alarm`() {
        val context =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
        context
            .getSharedPreferences("sugarstyle", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("enabled", true)
            .commit()
        val controller = Robolectric.buildActivity(CgmAlarmSettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            awaitReady(activity)
            val before = CgmAlarmSettingsStore.read(activity)
            assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Alarmton Alle" })
            descendants(activity.window.decorView).single { it.contentDescription == "Primär bearbeiten" }.performClick()
            for (type in SugarWearAlarmType.entries) {
                var target: View = descendants(activity.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == cgmAlarmTitle(type) }
                while (!target.isClickable) target = target.parent as View
                target.performClick()
                assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Alarmton" })
                assertTrue(descendants(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Alarm testen" })
                val labels = descendants(activity.window.decorView).filterIsInstance<ScrollSafeSwitch>().map { it.text.toString() }.toList()
                assertEquals(listOf("Leise", "Normal", "Laut"), labels.filter { it in setOf("Leise", "Normal", "Laut") })
                activity.onBackPressedDispatcher.onBackPressed()
                org.robolectric.Shadows
                    .shadowOf(android.os.Looper.getMainLooper())
                    .idle()
            }
            assertEquals(before, CgmAlarmSettingsStore.read(activity))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun awaitReady(activity: android.app.Activity, condition: () -> Boolean = { true }) {
        var attempts = 0
        while (attempts++ < 200) {
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
            val decor = activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(454, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(454, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 454, 454)
            if (!condition()) continue
            if (descendants(decor).any { it.tag?.toString()?.startsWith("settings-element-") == true || it.tag == "settings-category-alarms" } ||
                descendants(decor).filterIsInstance<TextView>().any { it.text.toString() == "Ruhemodi" }
            ) {
                return
            }
        }
        throw AssertionError("Settings snapshot must load in its Compose host")
    }

    private fun descendants(view: View): Sequence<View> =
        sequence {
            yield(view)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
            }
        }
}
