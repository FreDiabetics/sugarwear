package app.sugarwear.watchface

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Entry points called by the original Samsung renderer and tap dispatcher. */
object SamsungOverlay {
    private const val TAG = "SugarWearFace"
    private const val RELOAD_MS = 30_000L
    private const val EXPIRE_MS = 90_000L
    private const val DIAL_SIZE = 360f
    private val source = Uri.parse("content://app.sugarwear.face-artwork")
    private val executor = Executors.newSingleThreadExecutor()
    private val pending = AtomicBoolean()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pulseGraph = RectF(90f, 21f, 270f, 87f)
    private val pulseTrend = RectF(147f, 273f, 213f, 339f)
    private val atlasGraph = RectF(65f, 106f, 295f, 218f)
    private val atlasTrend = RectF(140f, 227f, 220f, 307f)
    @Volatile private var reply: Bundle? = null
    @Volatile private var updatedAt = 0L
    @Volatile private var nextRequest = 0L
    @Volatile private var lastInk = 0
    @Volatile private var lastBackground = 0
    @Volatile private var chartEnabled = false
    @Volatile private var trendEnabled = false
    @Volatile private var multicolor = false
    @Volatile private var nextSettingsCheck = 0L

    @Volatile private var nextVisibilityCheck = 0L

    @JvmStatic
    fun preparePulse(configuration: Any?, slots: java.util.HashMap<*, *>) {
        if (configuration == null) return
        val now = SystemClock.elapsedRealtime()
        if (now < nextVisibilityCheck) return
        nextVisibilityCheck = now + 250L
        val digital = "clock_digital".equals(selection(configuration, "clocktype"))
        for (key in arrayOf("complication-top", "complication-left", "complication-right")) {
            val item = slots[key] ?: continue
            val widget = item.javaClass.getField("h").get(item) ?: continue
            val visible = java.lang.Boolean.TRUE.equals(widget.javaClass.getMethod("getVisible").invoke(widget))
            if (visible == digital) {
                widget.javaClass.getMethod("setVisible", Boolean::class.javaPrimitiveType).invoke(widget, !digital)
            }
        }
    }

    private fun selection(configuration: Any, key: String): Any? =
        configuration.javaClass.getMethod("d", String::class.java, Boolean::class.javaPrimitiveType)
            .invoke(configuration, key, true)

    @JvmStatic
    fun color(slot: Any, original: Int): Int {
        if (!multicolor) return original
        val name = slot.javaClass.getField("b").get(slot) as? String ?: return original
        return when {
            "circle_battery".equals(name) || "circle_iob".equals(name) -> 0xFF42B9E1.toInt()
            "circle_steps".equals(name) || "circle_running".equals(name) -> 0xFF14DC6F.toInt()
            "circle_uv_index".equals(name) || "circle_delta".equals(name) -> 0xFFFEBA18.toInt()
            "circle_date".equals(name) || "circle_age".equals(name) || "circle_hr".equals(name) -> 0xFFFF4137.toInt()
            "circle_cob".equals(name) || "circle_weather".equals(name) -> 0xFFFD861D.toInt()
            else -> original
        }
    }

    @JvmStatic
    fun draw(context: Context, canvas: Canvas, configuration: Any?, ambient: Boolean, ink: Int, background: Int) {
        if (configuration == null) return
        val atlas = "app.sugarwear.watchface.atlas".equals(context.packageName)
        val now = SystemClock.elapsedRealtime()
        if (now >= nextSettingsCheck) {
            nextSettingsCheck = now + 250L
            chartEnabled = if (atlas) {
                "box_sugarwear".equals(selection(configuration, "complication-box"))
            } else {
                "clock_digital".equals(selection(configuration, "clocktype"))
            }
            val slot = if (atlas) "complication-middle" else "complication-bottom"
            trendEnabled = "circle_none".equals(selection(configuration, slot))
            val palette = selection(configuration, if (atlas) "complication_color" else "color")
            multicolor = (if (atlas) "color_0" else "color_17").equals(palette)
        }
        if (ambient || !chartEnabled && !trendEnabled) return
        val accent = if (multicolor) 0 else ink
        if ((now >= nextRequest || accent != lastInk || background != lastBackground) && pending.compareAndSet(false, true)) {
            nextRequest = now + RELOAD_MS
            lastInk = accent
            lastBackground = background
            executor.execute { refresh(context.applicationContext, accent, background) }
        }
        val frame = reply ?: return
        if (now - updatedAt > EXPIRE_MS) return
        val save = canvas.save()
        canvas.scale(canvas.width / DIAL_SIZE, canvas.height / DIAL_SIZE)
        if (chartEnabled) {
            val bitmap = frame.getParcelable("chart", Bitmap::class.java)
            if (bitmap != null) canvas.drawBitmap(bitmap, null, if (atlas) atlasGraph else pulseGraph, paint)
        }
        if (trendEnabled) {
            val bitmap = frame.getParcelable("trend", Bitmap::class.java)
            if (bitmap != null) canvas.drawBitmap(bitmap, null, if (atlas) atlasTrend else pulseTrend, paint)
        }
        canvas.restoreToCount(save)
    }

    private fun refresh(context: Context, ink: Int, background: Int) {
        try {
            val options = Bundle()
            options.putInt("ink", ink)
            options.putInt("background", background)
            reply = context.contentResolver.call(source, "artwork", null, options)
            updatedAt = SystemClock.elapsedRealtime()
        } catch (failure: SecurityException) {
            reply = null
            Log.w(TAG, "SugarWear denied the artwork request", failure)
        } catch (failure: IllegalArgumentException) {
            reply = null
            Log.w(TAG, "SugarWear artwork is unavailable", failure)
        } finally {
            pending.set(false)
        }
    }

    @JvmStatic
    fun tap(context: Context, type: Int, x: Int, y: Int): Boolean {
        if (type != 2) return false
        val frame = reply ?: return false
        if (SystemClock.elapsedRealtime() - updatedAt > EXPIRE_MS) return false
        val atlas = "app.sugarwear.watchface.atlas".equals(context.packageName)
        val pixels = context.resources.displayMetrics.widthPixels
        val px = x * DIAL_SIZE / pixels
        val py = y * DIAL_SIZE / pixels
        val graph = if (atlas) atlasGraph else pulseGraph
        val trend = if (atlas) atlasTrend else pulseTrend
        val key = when {
            chartEnabled && graph.contains(px, py) -> "chartAction"
            trendEnabled && trend.contains(px, py) -> "trendAction"
            else -> return false
        }
        val action = frame.getParcelable(key, PendingIntent::class.java) ?: return false
        return try {
            action.send()
            true
        } catch (failure: PendingIntent.CanceledException) {
            Log.w(TAG, "SugarWear action was canceled", failure)
            false
        }
    }
}
