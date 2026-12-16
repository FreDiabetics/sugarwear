package app.sugarwear

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.RectF
import android.view.View
import android.widget.ImageView
import androidx.annotation.DrawableRes

internal const val CGM_NOTICE_ICON_SIZE_DP = 36

/** Visible bounds of the source vector, measured in its viewport units. */
internal data class CgmStatusIconLayout(
    val ink: RectF,
    val viewportSide: Float = 66f,
) {
    fun matrix(width: Int, height: Int, intrinsicWidth: Int, intrinsicHeight: Int): Matrix =
        Matrix().apply {
            val scale = minOf((width - 2f) / ink.width(), (height - 2f) / ink.height())
            setScale(viewportSide * scale / intrinsicWidth, viewportSide * scale / intrinsicHeight)
            postTranslate(width / 2f - ink.centerX() * scale, height / 2f - ink.centerY() * scale)
        }
}

internal fun cgmStatusIconLayout(resource: Int): CgmStatusIconLayout? =
    when (resource) {
        R.drawable.ic_status_bluetooth -> CgmStatusIconLayout(RectF(23.47047f, 14.2437f, 44.84f, 50.25f))
        R.drawable.ic_status_paused -> CgmStatusIconLayout(RectF(15.59f, 16.5f, 46.59f, 49.52f))
        R.drawable.ic_status_sensor_error -> CgmStatusIconLayout(RectF(20.03f, 16.49f, 45.98f, 49.51206f))
        R.drawable.ic_status_signal_loss -> CgmStatusIconLayout(RectF(15.03f, 16.5f, 47.17f, 49.52f))
        R.drawable.ic_status_no_active_sensor -> CgmStatusIconLayout(RectF(5.10f, 0f, 45.99f, 48f), viewportSide = 48f)
        R.drawable.ic_sensor_outline -> CgmStatusIconLayout(RectF(5.91f, 2.19f, 64.09f, 67.74f), viewportSide = 70f)
        R.drawable.ic_sensorend -> CgmStatusIconLayout(RectF(5.10f, 0f, 46.07f, 48f), viewportSide = 48f)
        app.sugarlicious.uishared.R.drawable.ic_alert -> CgmStatusIconLayout(RectF(16.51f, 17.98f, 49.50f, 48.02f))
        else -> null
    }

internal fun cgmNoticeIcon(
    context: Context,
    @DrawableRes resource: Int,
    tint: Int? = null,
): ImageView {
    val geometry = cgmStatusIconLayout(resource)
    return object : ImageView(context) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val image = drawable ?: return
            if (geometry != null && w > 2 && h > 2) {
                imageMatrix = geometry.matrix(w, h, image.intrinsicWidth, image.intrinsicHeight)
            }
        }
    }.apply {
        setImageResource(resource)
        scaleType = if (geometry == null) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.MATRIX
        imageTintList = tint?.let(ColorStateList::valueOf)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
