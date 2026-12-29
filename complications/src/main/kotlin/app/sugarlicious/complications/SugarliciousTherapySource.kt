package app.sugarlicious.complications

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.wear.watchface.complications.data.ComplicationType
import app.sugarlicious.model.CanonicalCgmSourceResolver
import app.sugarlicious.model.CgmCanonicalSource
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmSourceCandidate
import app.sugarlicious.model.CgmSourceMode
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.TherapyDisplayState
import app.sugarlicious.protocol.WearProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Read-only SugarAPS input for explicitly selected complications. */
object SugarliciousTherapySource {
    private val uri = Uri.parse("content://app.sugarlicious.therapy/state")
    private const val MAX_BYTES = 512 * 1024
    internal val providers: Set<Class<*>> =
        setOf(
            AapsGlucoseComplication::class.java,
            IobComplication::class.java,
            CobComplication::class.java,
            BasalComplication::class.java,
            LoopComplication::class.java,
        )

    private val generation = AtomicLong()
    private var cachedGeneration = -1L
    private var cached: TherapyDisplayState? = null
    private var cachedAt = -1L

    fun refresh(context: Context) {
        generation.incrementAndGet()
        providers.forEach { ActiveProviderUpdates.requestKnownActive(context, it) }
    }

    internal suspend fun read(context: Context): TherapyDisplayState? =
        withContext(Dispatchers.IO) {
            val state = snapshot(context.applicationContext)
            state?.takeIf { isCurrent(it, System.currentTimeMillis()) }
        }

    // Coalesce concurrent requests from a single watch face. Never persist phone data here.
    @Synchronized
    private fun snapshot(context: Context): TherapyDisplayState? {
        val elapsed = SystemClock.elapsedRealtime()
        val currentGeneration = generation.get()
        if (cachedGeneration == currentGeneration && elapsed - cachedAt < 1_000L) return cached
        cached =
            try {
                query(context)
            } catch (_: RuntimeException) {
                null
            }
        cachedAt = SystemClock.elapsedRealtime()
        cachedGeneration = currentGeneration
        return cached.takeIf { currentGeneration == generation.get() }
    }

    private fun query(context: Context): TherapyDisplayState? {
        val packages = context.packageManager
        val provider = packages.resolveContentProvider("app.sugarlicious.therapy", 0) ?: return null
        if (provider.packageName != "app.sugarlicious" || provider.readPermission != "app.sugarlicious.permission.READ_THERAPY") return null
        if (packages.checkSignatures(context.packageName, provider.packageName) != PackageManager.SIGNATURE_MATCH) return null
        return context.contentResolver.query(uri, arrayOf("payload"), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) decode(cursor.getBlob(cursor.getColumnIndexOrThrow("payload"))) else null
        }
    }

    internal fun decode(bytes: ByteArray): TherapyDisplayState? {
        if (bytes.size !in 1..MAX_BYTES) return null
        return try {
            WearProtocol.decode(bytes)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun isCurrent(state: TherapyDisplayState, now: Long): Boolean {
        val glucose = state.glucose ?: return false
        if (state.source != DataSourceId.ANDROID_APS || glucose.source != DataSourceId.ANDROID_APS) return false
        if (glucose.quality != CgmQuality.VALID || glucose.measuredAtEpochMs <= 0L) return false
        val candidate =
            CgmSourceCandidate(
                CgmCanonicalSource.MOBILE_AAPS,
                glucose.valueMgDl,
                glucose.measuredAtEpochMs,
                glucose.receivedAtEpochMs ?: state.receivedAtEpochMs,
            )
        val resolution = CanonicalCgmSourceResolver.resolve(candidate, null, now, mode = CgmSourceMode.MOBILE_ONLY)
        return resolution.canonicalSource == CgmCanonicalSource.MOBILE_AAPS
    }
}

class AapsGlucoseComplication : TherapyComplicationService(ProviderKind.GLUCOSE_TREND, ComplicationType.SHORT_TEXT)
