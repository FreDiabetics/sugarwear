package app.sugarwear

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FingerstickModelTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `keypad types a single decimal point and replaces an existing selection`() {
        assertEquals("0.", typeFingerstickKey("", ".", replace = false))
        assertEquals("6.", typeFingerstickKey("6", ".", replace = false))
        assertEquals("6.2", typeFingerstickKey("6,2", ".", replace = false))
        assertEquals("6.", typeFingerstickKey("6.2", "⌫", replace = false))
        assertEquals("4", typeFingerstickKey("6.2", "4", replace = true))
    }

    @Test
    fun `a rejected calibration locks only its session for thirty minutes and can be unlocked`() {
        val target = G7CalibrationCollector.Target("sensor", "session", 1)
        val now = 1_000L
        val store = G7CalibrationStateStore(application)
        store.reject(target, now)

        assertEquals(1_800_000L, G7CalibrationStateStore(application).lockRemaining(target, now))
        assertEquals(0L, store.lockRemaining(target.copy(sessionId = "other"), now))
        assertEquals(0L, store.lockRemaining(target, now + 1_800_000L))

        store.reject(target, System.currentTimeMillis())
        store.unlock(target)
        assertEquals(0L, G7CalibrationStateStore(application).lockRemaining(target))
    }

    @Test
    fun `editing preserves the entered value unit and time across recreation`() {
        val handle = SavedStateHandle()
        val entry = FingerstickDraft("115", "mg/dl", 1_000L)
        val model = FingerstickModel(application, handle)
        model.initialize("entry-1", entry)
        model.updateValue("6,2")
        model.toggleUnit()
        model.selectTime(2_000L)

        val saved = handle.keys().associateWith { handle.get<Any?>(it) }
        val restored = FingerstickModel(application, SavedStateHandle(saved))
        restored.initialize("entry-1", entry)

        assertEquals(FingerstickDraft("6,2", "mmol/l", 2_000L), restored.uiState.value.draft)
        restored.useCurrentTime()
        assertNull(restored.uiState.value.draft.measuredAt)
    }

    @Test
    fun `invalid draft can be corrected and future time can be dismissed repeatedly`() {
        val model = FingerstickModel(application, SavedStateHandle())
        model.initialize(null, FingerstickDraft())
        model.save()
        assertEquals(FingerstickModel.Status.INVALID, model.uiState.value.status)

        model.updateValue("6,2")
        model.selectTime(System.currentTimeMillis() + 60_000L)
        repeat(2) {
            model.save()
            assertEquals(FingerstickModel.Status.FUTURE, model.uiState.value.status)
            model.dismissFutureTimeWarning()
            assertEquals(FingerstickModel.Status.READY, model.uiState.value.status)
        }
    }

    @Test
    fun `simulation confirms separately and never changes journal save status`() {
        val info = application.applicationInfo
        val originalFlags = info.flags
        try {
            info.flags = originalFlags or ApplicationInfo.FLAG_DEBUGGABLE
            val model = FingerstickModel(application, SavedStateHandle())
            model.initialize(null, FingerstickDraft("115"))
            model.requestCalibrationSimulation()
            check(model.uiState.value.prompt is FingerstickPrompt.Calibration)
            assertNull(model.uiState.value.calibrationResult)
            model.confirmCalibrationSimulation()
            assertEquals(G7CalibrationSimulation.Result.PENDING, model.uiState.value.calibrationResult)
            val attempt = (model.uiState.value.prompt as FingerstickPrompt.CalibrationPending).attempt
            model.simulateCalibrationReply(attempt.copy(id = "old-attempt"), accepted = false)
            assertEquals(G7CalibrationSimulation.Result.PENDING, model.uiState.value.calibrationResult)
            model.simulateCalibrationReply(attempt, accepted = true)
            assertEquals(G7CalibrationSimulation.Result.ACCEPTED, model.uiState.value.calibrationResult)
            assertEquals(FingerstickModel.Status.READY, model.uiState.value.status)
        } finally {
            info.flags = originalFlags
        }
    }

    @Test
    fun `simulation is disabled when editing an entry or running a release build`() {
        val info = application.applicationInfo
        val originalFlags = info.flags
        try {
            info.flags = originalFlags or ApplicationInfo.FLAG_DEBUGGABLE
            val edit = FingerstickModel(application, SavedStateHandle())
            edit.initialize("entry-1", FingerstickDraft("115"))
            edit.requestCalibrationSimulation()
            assertNull(edit.uiState.value.prompt)

            info.flags = originalFlags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            val release = FingerstickModel(application, SavedStateHandle())
            release.initialize(null, FingerstickDraft("115"))
            release.requestCalibrationSimulation()
            assertNull(release.uiState.value.prompt)
        } finally {
            info.flags = originalFlags
        }
    }
}
