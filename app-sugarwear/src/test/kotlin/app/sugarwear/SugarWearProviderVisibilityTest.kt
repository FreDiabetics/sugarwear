package app.sugarwear

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.complications.ApexGlucoseRangeComplication
import app.sugarlicious.complications.GlucoseComplication
import app.sugarlicious.complications.GlucoseLongTextComplication
import app.sugarlicious.complications.GlucoseRangedValueComplication
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SugarWearProviderVisibilityTest {
    @Test fun `Vigil internals stay bindable but hidden while ordinary providers stay selectable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        @Suppress("DEPRECATION")
        val services =
            context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA)
                .services
                .orEmpty()
                .filter { it.permission == "com.google.android.wearable.permission.BIND_COMPLICATION_PROVIDER" }
        val nativeFaces = setOf(ApexGlucoseRangeComplication::class.java.simpleName, "NativeApexGraphComplication", "NativeSimpleUltraGraphComplication", "NativeAtlasGraphComplication", "NativeAxisGraphComplication", "NativePulseGraphComplication", "NativeOrbitGraphComplication", "NativeOrbitLayeredGraphComplication", "OrbitDailyTirComplication")
        val internal =
            services.filter {
                val name = it.name.substringAfterLast('.')
                name.startsWith("DirectToWatch") || name in nativeFaces
            }
        assertEquals(nativeFaces, internal.map { it.name.substringAfterLast('.') }.filter { it in nativeFaces }.toSet())
        val ordinary = services - internal.toSet()
        assertEquals(21, internal.size)
        assertEquals(92, ordinary.size)
        val aapsProviders = setOf("AapsGlucoseComplication", "IobComplication", "CobComplication", "BasalComplication", "LoopComplication")
        assertTrue(ordinary.map { it.name.substringAfterLast('.') }.containsAll(aapsProviders))
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context, TherapyChangedReceiver::class.java), 0)
        assertEquals("app.sugarlicious.permission.READ_THERAPY", receiver.permission)
        assertTrue(ordinary.any { it.name.endsWith(".TirPairTextComplication") })
        assertTrue(ordinary.any { it.name.endsWith(".TirTextComplication") })
        assertTrue(ordinary.any { it.name.endsWith(".TitrTextComplication") })
        assertTrue(internal.any { it.name == ApexGlucoseRangeComplication::class.java.name })
        assertTrue(internal.all { it.exported && it.enabled && it.metaData.getBoolean("android.support.wearable.complications.HIDDEN") })
        assertTrue(ordinary.all { it.exported && it.enabled && it.metaData?.getBoolean("android.support.wearable.complications.HIDDEN") != true })
    }

    @Test fun `plain glucose providers declare the glucose drop in the picker`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val providers = listOf(GlucoseComplication::class.java, GlucoseLongTextComplication::class.java, GlucoseRangedValueComplication::class.java)
        providers.forEach { provider ->
            @Suppress("DEPRECATION")
            val service = context.packageManager.getServiceInfo(ComponentName(context, provider), PackageManager.GET_META_DATA)
            assertEquals(provider.simpleName, app.sugarlicious.complications.R.drawable.ic_complication_glucose, service.icon)
        }
    }

    @Test fun `Vigil is bundled as the validated SugarWear default`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        @Suppress("DEPRECATION")
        val app = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val token = app.metaData.getString("com.google.android.wearable.marketplace.DEFAULT_WATCHFACE_VALIDATION_TOKEN")
        assertFalse(token.isNullOrBlank())
        val entries =
            java.util.zip.ZipInputStream(context.assets.open("default_watchface.apk")).use { apk ->
                generateSequence { apk.nextEntry }.map { it.name }.toList()
            }
        assertTrue("AndroidManifest.xml" in entries)
        assertFalse(entries.any { it.endsWith(".dex") })
    }

    @Test fun `only SugarWear face popup links select the two native graph profiles`() {
        fun parse(value: String) = GraphPopupTarget.parse(android.net.Uri.parse(value))

        val legacyApex = requireNotNull(parse("app://sugarwear.watchface-graph/apex?color=FF001122"))
        assertEquals(app.sugarlicious.complications.WatchfaceGraphProfile.APEX, legacyApex.profile)
        assertEquals(android.graphics.Color.WHITE, legacyApex.argb)
        assertEquals(android.graphics.Color.WHITE, legacyApex.rangeInk?.low)
        val apex = requireNotNull(parse("app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=FFFF4137&high=FFFEBA18"))
        val inks = requireNotNull(apex.rangeInk)
        assertEquals(0xFFFF4137.toInt(), inks.low)
        assertEquals(android.graphics.Color.WHITE, inks.target)
        assertEquals(0xFFFEBA18.toInt(), inks.high)
        assertEquals(android.graphics.Color.LTGRAY, apex.outlineArgb)
        assertNull(parse("app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=FFFF4137"))
        val orbit = requireNotNull(parse("app://sugarwear.watchface-graph/orbit?color=FF001122&inRange=FF334455&outline=FF667788"))
        assertEquals(app.sugarlicious.complications.WatchfaceGraphProfile.ORBIT, orbit.profile)
        assertEquals(0xFF334455.toInt(), orbit.inRangeArgb)
        assertEquals(0xFF667788.toInt(), orbit.outlineArgb)
        assertNull(parse("app://sugarlicious.watchface-graph/orbit?color=FF001122"))
    }
}
