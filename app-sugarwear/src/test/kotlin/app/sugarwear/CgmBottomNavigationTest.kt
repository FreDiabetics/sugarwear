package app.sugarwear

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w192dp-h192dp-round")
class CgmBottomNavigationTest {
    @get:Rule val mainDispatcher = CgmMainDispatcherRule()

    @Test
    fun `shared pill contains three destinations and the fingerstick action and shows labels on long press`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val pill = CgmBottomNavigation.pill(activity, CgmNavTab.OVERVIEW)
            assertEquals("sugarwear-nav-pill", pill.tag)
            val root = pill as ViewGroup
            assertEquals(4, root.childCount)
            val plus = root.findViewWithTag<View>("nav-fingerstick")
            plus.performClick()
            val menu =
                org.robolectric.shadows.ShadowDialog
                    .getLatestDialog()
            descendants(menu.window!!.decorView)
                .filterIsInstance<TextView>()
                .single { it.text == activity.getString(R.string.fingerstick_log) }
                .performClick()
            val logIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertEquals(FingerstickActivity::class.java.name, logIntent.component?.className)
            assertFalse(logIntent.getBooleanExtra("history", false))

            plus.performClick()
            val reopenedMenu =
                org.robolectric.shadows.ShadowDialog
                    .getLatestDialog()
            descendants(reopenedMenu.window!!.decorView)
                .filterIsInstance<TextView>()
                .single { it.text == activity.getString(R.string.fingerstick_history) }
                .performClick()
            val historyIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertEquals(FingerstickActivity::class.java.name, historyIntent.component?.className)
            assertTrue(historyIntent.getBooleanExtra("history", false))
            assertFalse(descendants(pill).any { it is TextView })
            val labels = listOf("Übersicht", "Verbindungen", "Profil")
            val destinations =
                listOf(
                    CgmWatchActivity::class.java.name,
                    CgmConnectionsActivity::class.java.name,
                    CgmSettingsActivity::class.java.name,
                )
            labels.forEachIndexed { index, label ->
                val button = root.getChildAt(index)
                assertEquals("nav-" + CgmNavTab.entries[index].name.lowercase(), button.tag)
                assertTrue(button.contentDescription.toString().contains(label))
                assertEquals(index == 0, button.isSelected)
                assertTrue(button.minimumHeight >= (48 * activity.resources.displayMetrics.density).toInt())
                assertTrue(button.performLongClick())
                if (index != 0) {
                    button.performClick()
                    assertEquals(
                        destinations[index],
                        Shadows
                            .shadowOf(activity)
                            .nextStartedActivity
                            .component
                            ?.className,
                    )
                }
            }
            assertFalse(root.isClickable)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `fingerstick entry and history are hosted by Compose`() {
        for (history in listOf(false, true)) {
            val intent = Intent().putExtra("history", history)
            val controller = Robolectric.buildActivity(FingerstickActivity::class.java, intent).setup()
            try {
                assertTrue(descendants(controller.get().window.decorView).any { it is androidx.compose.ui.platform.ComposeView })
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test
    fun `dismissed future measurement warning is shown on another save attempt`() {
        val intent =
            Intent().apply {
                putExtra("entryId", "fingerstick-test")
                putExtra("value", "115")
                putExtra("measuredAt", System.currentTimeMillis() + 86_400_000L)
            }
        val controller = Robolectric.buildActivity(FingerstickActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val looper = Shadows.shadowOf(Looper.getMainLooper())
            val model = androidx.lifecycle.ViewModelProvider(activity)[FingerstickModel::class.java]
            repeat(2) {
                model.save()
                looper.idleFor(java.time.Duration.ofMillis(100))
                val warning = ShadowDialog.getLatestDialog()
                assertTrue(warning.isShowing)
                warning.dismiss()
                looper.idleFor(java.time.Duration.ofMillis(100))
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `pill is the final scrollable menu item and is not duplicated on rebuild`() {
        val controller = Robolectric.buildActivity(CgmSettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val page =
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(activity).apply { text = "Letzter Menüpunkt" })
                }
            val scroll = ScrollView(activity).apply { addView(page) }
            CgmBottomNavigation.appendAtEnd(activity, scroll)
            val pill = page.getChildAt(page.childCount - 1)
            assertEquals("sugarwear-nav-pill", pill.tag)
            assertEquals(2, page.childCount)
            assertSame(page, pill.parent)
            assertTrue(pill is LinearLayout)
            CgmBottomNavigation.appendAtEnd(activity, scroll)
            assertSame(pill, page.getChildAt(page.childCount - 1))
            assertEquals(2, page.childCount)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `pill follows the tile surface color and uses only configured tile contour`() {
        val activity = Robolectric.buildActivity(CgmConnectionsActivity::class.java).get()
        val page =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply { text = "Inhalt" })
            }
        val scroll = ScrollView(activity).apply { addView(page) }
        val withoutBorder =
            CgmAppearancePalette(
                mapOf(
                    CgmAppearanceRole.GRAPH_BACKGROUND to 0xFF123456.toInt(),
                    CgmAppearanceRole.MENU_BORDER to 0,
                ),
            )
        CgmBottomNavigation.appendAtEnd(activity, scroll, withoutBorder)
        val pill = page.getChildAt(page.childCount - 1)
        val initialBackground = pill.background as GradientDrawable
        assertEquals(0xFF123456.toInt(), initialBackground.color?.defaultColor)
        assertEquals(null, navigationPillBorderArgb(withoutBorder))
        val configuredBorder = 0xFF22EB60.toInt()
        val withBorder =
            CgmAppearancePalette(
                mapOf(
                    CgmAppearanceRole.GRAPH_BACKGROUND to 0xFF654321.toInt(),
                    CgmAppearanceRole.MENU_BORDER to configuredBorder,
                ),
            )
        CgmBottomNavigation.appendAtEnd(activity, scroll, withBorder)
        assertSame(pill, page.getChildAt(page.childCount - 1))
        assertEquals(0xFF654321.toInt(), (pill.background as GradientDrawable).color?.defaultColor)
        assertEquals(configuredBorder, navigationPillBorderArgb(withBorder))
        assertEquals(2, page.childCount)
    }

    private fun descendants(view: View): Sequence<View> =
        sequence {
            yield(view)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
            }
        }
}
