package app.sugarwear

import android.app.Application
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
}
