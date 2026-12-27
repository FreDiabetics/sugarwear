package app.sugarlicious.complications

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService

internal object DirectToWatchActions {
    const val SUGARWEAR_PACKAGE = "app.sugarwear"

    fun collector(context: Context): PendingIntent {
        val component = ComponentName(SUGARWEAR_PACKAGE, "app.sugarwear.CgmWatchActivity")
        val intent =
            context.packageManager.getLaunchIntentForPackage(component.packageName)?.apply {
                this.component = component
            } ?: Intent().setComponent(component)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 701, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun graphPopup(context: Context, profile: WatchfaceGraphProfile): PendingIntent {
        // The WFF Launch maps the selected palette. This action also works when Wear OS dispatches the slot's own tap.
        val target =
            when (profile) {
                WatchfaceGraphProfile.APEX -> "apex?color=FFFFFFFF&low=FFFF5C69&high=FFFFD040&outline=FFFFFFFF&background=FF252525"
                WatchfaceGraphProfile.SIMPLEULTRA -> "simpleultra?color=FFFAFAFA&low=FFFF4137&high=FFFEBA18&outline=FFFF5F0D&background=FF1C1C1C"
                WatchfaceGraphProfile.ORBIT -> "orbit?style=normal"
                WatchfaceGraphProfile.ATLAS -> "atlas?color=FFF48923&background=FF3D483B"
                WatchfaceGraphProfile.AXIS -> "axis?color=FFF26946&background=FF202020"
                WatchfaceGraphProfile.PULSE -> "pulse?color=FF3EAFFF&background=FF1E1E1E"
            }
        val intent =
            Intent(Intent.ACTION_VIEW, Uri.parse("app://sugarwear.watchface-graph/$target"))
                .setClassName(SUGARWEAR_PACKAGE, "app.sugarwear.WatchfaceGraphActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val requestCode = if (profile.isDialGraph || profile == WatchfaceGraphProfile.SIMPLEULTRA) 704 + profile.ordinal else 703
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun graphScale(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            702,
            Intent(context, DirectToWatchGraphScaleReceiver::class.java).setAction(DirectToWatchGraphScaleReceiver.ACTION_CYCLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

/** Tap-only surfaces never resolve therapy data or render a clinical bitmap. */
abstract class VigilActionComplication(
    private val collector: Boolean,
) : SuspendingComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData = build()

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData = build()

    private fun build(): ComplicationData =
        SmallImageComplicationData
            .Builder(
                transparentImage,
                PlainComplicationText.Builder(if (collector) "SugarWear öffnen" else "Graphzeitraum wechseln").build(),
            ).setTapAction(if (collector) DirectToWatchActions.collector(this) else DirectToWatchActions.graphScale(this))
            .build()

    private companion object {
        val transparentImage by lazy {
            val icon = Icon.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
            SmallImage.Builder(icon, SmallImageType.PHOTO).setAmbientImage(icon).build()
        }
    }
}

class DirectToWatchCollectorActionComplication : VigilActionComplication(true)

class DirectToWatchGraphActionComplication : VigilActionComplication(false)
