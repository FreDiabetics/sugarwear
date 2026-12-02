package app.sugarwear

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal enum class CgmSettingsIoError { STORAGE_UNAVAILABLE }

internal data class CgmSettingsIoState<T>(
    val snapshot: T? = null,
    val loading: Boolean = true,
    val error: CgmSettingsIoError? = null,
)

/** One ordered, lifecycle-owned queue: no preference/database/channel IO runs on the UI thread. */
internal class CgmSettingsWorker<T>(
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = defaultIoDispatcher,
    private val read: () -> T,
) {
    private data class Work(
        val action: () -> Unit = {},
        val completed: () -> Unit = {},
        val failed: () -> Unit = {},
        val refreshDelayMs: Long = 0L,
        val readOnlyRefresh: Boolean = false,
    )

    private val queue = Channel<Work>(Channel.UNLIMITED)
    private var pending = 1
    private var refreshQueued = true
    private val mutableState = MutableStateFlow(CgmSettingsIoState<T>())
    val state = mutableState.asStateFlow()

    init {
        queue.trySend(Work(readOnlyRefresh = true))
        scope
            .launch {
                for (work in queue) {
                    if (work.readOnlyRefresh) refreshQueued = false
                    mutableState.value = state.value.copy(loading = true, error = null)
                    try {
                        if (!work.readOnlyRefresh) withContext(io) { work.action() }
                        if (work.refreshDelayMs > 0L) delay(work.refreshDelayMs)
                        val snapshot = withContext(io) { read() }
                        pending -= 1
                        mutableState.value = CgmSettingsIoState(snapshot = snapshot, loading = pending > 0)
                        work.completed()
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        if (error !is IOException && error !is SecurityException && error !is android.database.SQLException) throw error
                        java.util.logging.Logger
                            .getLogger("G7Settings")
                            .warning("Settings IO failed: ${error.javaClass.simpleName}")
                        pending -= 1
                        mutableState.value = state.value.copy(loading = pending > 0, error = CgmSettingsIoError.STORAGE_UNAVAILABLE)
                        work.failed()
                    }
                }
            }.invokeOnCompletion { queue.close() }
    }

    fun submit(action: () -> Unit = {}, completed: () -> Unit = {}, failed: () -> Unit = {}, refreshDelayMs: Long = 0L) {
        enqueue(Work(action, completed, failed, refreshDelayMs))
    }

    /** Collapse pending read-only invalidations while keeping every ordered write. */
    fun refresh() {
        if (refreshQueued) return
        refreshQueued = true
        enqueue(Work(readOnlyRefresh = true))
    }

    private fun enqueue(work: Work) {
        pending += 1
        mutableState.value = state.value.copy(loading = true)
        if (queue.trySend(work).isFailure) {
            pending -= 1
            if (work.readOnlyRefresh) refreshQueued = false
            mutableState.value = state.value.copy(loading = pending > 0)
        }
    }

    fun snapshot(): T = checkNotNull(state.value.snapshot) { "Settings have not loaded" }

    companion object {
        internal var defaultIoDispatcher: CoroutineDispatcher = Dispatchers.IO
    }
}
