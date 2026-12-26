package app.sugarlicious.complications

import android.content.ContentProvider
import android.app.PendingIntent
import android.content.Intent
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import app.sugarlicious.model.CgmGraphHistoryPresentation
import app.sugarlicious.model.Freshness
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.model.TherapyDisplayState
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WatchfaceCgmGraphRenderer
import app.sugarlicious.uishared.WatchfaceGraphRangeInk

/** Only the signed SugarWear faces can request display artwork. No history is sent across processes. */
class SamsungFaceProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val host = requireNotNull(context)
        val profile = when (callingPackage) {
            "app.sugarwear.watchface.pulse" -> WatchfaceGraphProfile.ORBIT
            "app.sugarwear.watchface.atlas" -> WatchfaceGraphProfile.APEX
            else -> throw SecurityException("Unknown watch face")
        }
        if (host.packageManager.checkSignatures(Binder.getCallingUid(), host.applicationInfo.uid) != PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("Watch face signature mismatch")
        }
        require(method == "artwork")
        val now = System.currentTimeMillis()
        val state = DirectSensorReadingResolver.resolveWatchDirect(host)
        val artwork = SamsungArtwork(host, state, now)
        val ink = extras?.getInt("ink") ?: 0
        val background = extras?.getInt("background") ?: Color.BLACK
        return Bundle().apply {
            putParcelable("chart", artwork.chart(profile, ink))
            putParcelable("trend", artwork.trend(ink))
            putParcelable("chartAction", popup(host, profile, ink, background))
            putParcelable("trendAction", DirectToWatchActions.collector(host))
        }
    }

    private fun popup(host: Context, profile: WatchfaceGraphProfile, ink: Int, background: Int): PendingIntent {
        val board = profile == WatchfaceGraphProfile.APEX
        val name = if (board) "atlas" else "pulse"
        val accent = if (ink != 0) ink else if (board) NativeProgressColors.COB else Color.WHITE
        val uri = Uri.Builder().scheme("app").authority("sugarwear.watchface-graph").appendPath(name)
            .appendQueryParameter("color", "%08X".format(accent or Color.BLACK))
            .appendQueryParameter("background", "%08X".format(background or Color.BLACK))
            .build()
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setClassName(host, "app.sugarwear.WatchfaceGraphActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(host, 704, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun getType(uri: Uri): String? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}

private class SamsungArtwork(
    private val context: Context,
    private val state: TherapyDisplayState?,
    private val now: Long,
) {
    private val glucose = state?.glucose
    private val thresholds = context.complicationCgmThresholds()
    private val guides = (context.applicationContext as? ComplicationGraphGuideSource)?.graphGuideThresholds(now) ?: thresholds

    fun chart(profile: WatchfaceGraphProfile, ink: Int): Bitmap {
        val board = profile == WatchfaceGraphProfile.APEX
        val width = if (board) 460 else 360
        val height = if (board) 224 else 132
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val samples = buildList {
            addAll(state?.glucoseHistory.orEmpty())
            glucose?.let {
                add(
                    GlucoseSample(
                        valueMgDl = it.valueMgDl,
                        measuredAtEpochMs = it.measuredAtEpochMs,
                        source = it.source,
                        sensorId = it.sensorId,
                        sessionId = it.sessionId,
                        sequenceNumber = it.sequenceNumber,
                        receivedAtEpochMs = it.receivedAtEpochMs,
                        quality = it.quality,
                    ),
                )
            }
        }
        val accent = if (ink == 0) NativeProgressColors.COB else ink
        val colors = if (board) {
            WatchfaceGraphRangeInk(accent, accent, accent, accent)
        } else {
            WatchfaceGraphRangeInk(NativeProgressColors.LOW, if (ink == 0) Color.WHITE else ink, NativeProgressColors.HIGH)
        }
        WatchfaceCgmGraphRenderer.render(
            canvas = Canvas(bitmap),
            width = width,
            height = height,
            history = samples,
            window = GraphTimeWindow.live(now, 5_400_000L),
            thresholds = guides,
            pointColorThresholds = thresholds,
            activeIdentity = CgmGraphHistoryPresentation.identity(glucose),
            displayUnit = DirectToWatchPreferences.glucoseUnit(context),
            maximumMgDl = DirectToWatchPreferences.graphMaximumMgDl(context),
            semicircle = !board,
            dynamicScale = !board,
            showThresholdLabels = board,
            showMaximum = board,
            showTimeAxis = board,
            rangeInk = colors,
            targetBandColor = if (board) (accent and 0xffffff) or 0x30000000 else null,
            alwaysShowThresholdGuides = true,
        )
        return bitmap
    }

    fun trend(ink: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val current = TherapyDisplayFormatter.freshness(state, now) in setOf(Freshness.CURRENT, Freshness.DELAYED)
        val reading = glucose?.takeIf { TherapyDisplayFormatter.isGlucoseKnown(state) }
        val range = reading?.takeIf { current }?.let {
            (context.applicationContext as? ApexGlucoseRangeSource)?.apexGlucoseRange(it.valueMgDl, now)
                ?: thresholds.classify(it.valueMgDl)
        }
        val color = if (range == null || ink == 0) NativeProgressColors.glucose(range) else ink
        val maximum = DirectToWatchPreferences.graphMaximumMgDl(context).toFloat()
        val fraction = ((reading?.valueMgDl?.toFloat() ?: 40f) - 40f) / (maximum - 40f)
        val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 19f
            strokeCap = Paint.Cap.ROUND
            this.color = color
            alpha = 90
        }
        canvas.drawArc(21f, 21f, 219f, 219f, 135f, 270f, false, arc)
        arc.alpha = 255
        canvas.drawArc(21f, 21f, 219f, 219f, 135f, fraction.coerceIn(0f, 1f) * 270f, false, arc)
        val boundary = app.sugarlicious.model.cgmBoundaryDisplay(reading?.valueMgDl)
        val label = boundary?.label ?: reading?.let(TherapyDisplayFormatter::glucose) ?: "–"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            SystemTypography.apply(this, emphasized = true)
            textAlign = Paint.Align.CENTER
            textSize = 66f
            this.color = if (current) Color.WHITE else NativeProgressColors.UNAVAILABLE
        }
        val width = paint.measureText(label)
        if (width > 174f) paint.textSize *= 174f / width
        canvas.drawText(label, 120f, 139f, paint)
        if (boundary != null) {
            paint.textSize = 44f
            paint.color = color
            canvas.drawText("!!", 120f, 198f, paint)
        } else if (current && reading != null) {
            val icon = TrendComplicationIcon.watchFaceBitmap(context, reading.trend, 48)
            if (icon != null) {
                val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }
                canvas.drawBitmap(icon, 120f - icon.width / 2f, 179f - icon.height / 2f, tint)
            }
        }
        return bitmap
    }
}
