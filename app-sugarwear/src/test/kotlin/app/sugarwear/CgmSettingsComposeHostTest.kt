package app.sugarwear

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

class PreloadedSettingsTestActivity : CgmSettingsHostActivity() {
    private val loaded = MutableStateFlow("ready")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(loaded) {
            showSettingsView(
                TextView(this).apply {
                    text = loaded.value
                    tag = "loaded-settings"
                },
            )
        }
        showSettingsView(TextView(this).apply { text = "loading" })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmSettingsComposeHostTest {
    @get:org.junit.Rule val mainDispatcher = CgmMainDispatcherRule()

    @Test
    fun `returning to unchanged top-level menus keeps their scroll containers`() {
        for (page in listOf(CgmSettingsActivity::class.java, CgmConnectionsActivity::class.java)) {
            val controller = Robolectric.buildActivity(page).setup().visible()
            try {
                val decor = controller.get().window.decorView
                val before = awaitView(decor) { decor.findViewWithTag<View>("sugarwear-nav-pill")?.parent?.parent as? ScrollView }
                controller.pause().resume()
                val after = awaitView(decor) { decor.findViewWithTag<View>("sugarwear-nav-pill")?.parent?.parent as? ScrollView }
                assertSame(page.simpleName, before, after)
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun `preloaded controls stay mounted through a full stop and restart`() {
        val controller = Robolectric.buildActivity(PreloadedSettingsTestActivity::class.java).setup().visible()
        try {
            val decor = controller.get().window.decorView
            val before = awaitView(decor) { decor.findViewWithTag<TextView>("loaded-settings") }
            controller
                .pause()
                .stop()
                .restart()
                .start()
                .resume()
                .visible()
            val after = awaitView(decor) { decor.findViewWithTag<TextView>("loaded-settings") }
            assertSame(before, after)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun <T : View> awaitView(decor: View, find: () -> T?): T {
        val shadow = Shadows.shadowOf(Looper.getMainLooper())
        val size = View.MeasureSpec.makeMeasureSpec(454, View.MeasureSpec.EXACTLY)
        repeat(30) {
            shadow.idleFor(java.time.Duration.ofMillis(16))
            decor.measure(size, size)
            decor.layout(0, 0, 454, 454)
        }
        return checkNotNull(find())
    }
}
