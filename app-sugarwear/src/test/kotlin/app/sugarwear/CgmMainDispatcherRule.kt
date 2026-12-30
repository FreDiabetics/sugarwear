package app.sugarwear

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows

/** Robolectric replaces its Application/Looper per test; the process-wide coroutine Main must follow it. */
@OptIn(ExperimentalCoroutinesApi::class)
class CgmMainDispatcherRule : TestWatcher() {
    private var previousRepositoryIo: CoroutineDispatcher? = null
    private var previousWorkerIo: CoroutineDispatcher? = null

    override fun starting(description: Description) {
        previousRepositoryIo = AndroidCgmOverviewRepository.defaultIoDispatcher
        previousWorkerIo = CgmSettingsWorker.defaultIoDispatcher
        AndroidCgmOverviewRepository.defaultIoDispatcher = Dispatchers.Unconfined
        CgmSettingsWorker.defaultIoDispatcher = Dispatchers.Unconfined
        Dispatchers.setMain(Handler(Looper.getMainLooper()).asCoroutineDispatcher("G7RobolectricMain"))
    }

    override fun finished(description: Description) {
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Dispatchers.resetMain()
        } finally {
            AndroidCgmOverviewRepository.defaultIoDispatcher = previousRepositoryIo ?: Dispatchers.IO
            CgmSettingsWorker.defaultIoDispatcher = previousWorkerIo ?: Dispatchers.IO
        }
    }
}
