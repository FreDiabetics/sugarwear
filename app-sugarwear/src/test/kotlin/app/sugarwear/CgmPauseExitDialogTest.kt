package app.sugarwear

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmPauseExitDialogTest {
    @get:org.junit.Rule val mainDispatcher = CgmMainDispatcherRule()

    @Test fun `explicit pause offers closing once and reopening stays paused without another dialog`() {
        val controller = Robolectric.buildActivity(CgmSystemStatusActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val store = CgmSensorStateStore(activity)
            val before = store.read().copy(collectorEnabled = true)
            store.save(before)
            val vm = androidx.lifecycle.ViewModelProvider(activity)[CgmSystemStatusViewModel::class.java]
            awaitCgmSettingsUi(activity) { vm.state.value.snapshot != null && !vm.state.value.loading }
            activity.pauseCollectorWithExitOffer()
            val confirmation = ShadowDialog.getLatestDialog()
            assertTrue(confirmation.isShowing)
            assertTrue(store.read().collectorEnabled)
            button(confirmation, "Abbrechen").performClick()
            assertFalse(confirmation.isShowing)
            assertTrue(store.read().collectorEnabled)

            activity.pauseCollectorWithExitOffer()
            button(ShadowDialog.getLatestDialog(), "Pausieren").performClick()
            awaitCgmSettingsUi(activity) {
                !store.read().collectorEnabled && ShadowDialog.getLatestDialog().isShowing
            }
            val dialog = ShadowDialog.getLatestDialog()
            assertNotNull(button(dialog, activity.getString(R.string.cgm_action_stop_app)))
            awaitCgmSettingsUi(activity) { !vm.state.value.loading && !CgmSensorStateStore(activity).read().collectorEnabled }
            assertFalse(CgmSensorStateStore(activity).read().collectorEnabled)
            assertEquals(before.sensor, CgmSensorStateStore(activity).read().sensor)
            assertEquals(before.lastReading, CgmSensorStateStore(activity).read().lastReading)
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        val reopened = Robolectric.buildActivity(CgmSystemStatusActivity::class.java).setup().visible()
        try {
            val reopenedVm = androidx.lifecycle.ViewModelProvider(reopened.get())[CgmSystemStatusViewModel::class.java]
            awaitCgmSettingsUi(reopened.get()) { reopenedVm.state.value.snapshot != null && !reopenedVm.state.value.loading }
            assertFalse(ShadowDialog.getLatestDialog().isShowing)
            assertFalse(CgmSensorStateStore(reopened.get()).read().collectorEnabled)
        } finally {
            reopened.pause().stop().destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private fun button(dialog: android.app.Dialog, label: String): android.widget.Button {
        val matches = ArrayList<android.view.View>()
        dialog.window!!.decorView.findViewsWithText(matches, label, android.view.View.FIND_VIEWS_WITH_TEXT)
        return matches.filterIsInstance<android.widget.Button>().single { it.text.toString() == label }
    }
}
