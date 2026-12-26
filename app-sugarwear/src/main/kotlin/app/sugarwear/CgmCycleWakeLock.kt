package app.sugarwear

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Each lease expires independently. Only the live cycle can renew it within its original budget. */
internal class CgmCycleWakeLock(
    private val context: Context,
) {
    private var held: PowerManager.WakeLock? = null
    private var renewal: Job? = null

    @Synchronized
    fun acquire(scope: CoroutineScope, budgetMs: Long): Long {
        release()
        replace(minOf(LEASE_MS, budgetMs))
        renewal =
            scope.launch {
                var remaining = budgetMs
                while (remaining > LEASE_MS) {
                    delay(RENEW_AFTER_MS)
                    remaining -= RENEW_AFTER_MS
                    synchronized(this@CgmCycleWakeLock) {
                        if (renewal !== coroutineContext[Job]) return@launch
                        replace(minOf(LEASE_MS, remaining))
                    }
                }
            }
        return System.currentTimeMillis()
    }

    private fun replace(timeoutMs: Long) {
        val next =
            context
                .getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:G7Collection")
        next.setReferenceCounted(false)
        next.acquire(timeoutMs)
        val previous = held
        held = next
        if (previous?.isHeld == true) previous.release()
    }

    @Synchronized
    fun release() {
        renewal?.cancel()
        renewal = null
        held?.let { if (it.isHeld) it.release() }
        held = null
    }

    private companion object {
        const val LEASE_MS = 60_000L
        const val RENEW_AFTER_MS = 50_000L
    }
}
