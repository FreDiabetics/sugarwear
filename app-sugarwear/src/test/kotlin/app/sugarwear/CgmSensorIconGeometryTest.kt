package app.sugarwear

import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CgmSensorIconGeometryTest {
    @Test fun `sensor warning accent uses the low color without changing the white sensor`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val color = 0xFFDA4969.toInt()
        val resources = listOf(R.drawable.ic_status_sensor_error, R.drawable.ic_status_signal_loss, R.drawable.ic_status_no_active_sensor, R.drawable.ic_sensorend)
        for (resource in resources) {
            val drawable = checkNotNull(cgmNoticeIcon(context, resource, redAccent = color).drawable)
            val bitmap = android.graphics.Bitmap.createBitmap(264, 264, android.graphics.Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(android.graphics.Canvas(bitmap))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(context.resources.getResourceEntryName(resource), color in pixels)
            assertTrue(context.resources.getResourceEntryName(resource), android.graphics.Color.WHITE in pixels)
            bitmap.recycle()
        }
    }

    @Test fun `sensor status icons share the same visible size while keeping their proportions`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        fun bounds(bitmap: android.graphics.Bitmap): RectF {
            val bounds = RectF()
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 16) bounds.union(x.toFloat(), y.toFloat(), x + 1f, y + 1f)
                }
            }
            return bounds
        }
        val icons =
            listOf(
                R.drawable.ic_status_bluetooth,
                R.drawable.ic_status_paused,
                R.drawable.ic_status_sensor_error,
                R.drawable.ic_status_signal_loss,
                R.drawable.ic_status_no_active_sensor,
                R.drawable.ic_sensorend,
                R.drawable.ic_sensor_outline,
            )
        for (id in icons) {
            val original = context.getDrawable(id)!!
            val baseline = android.graphics.Bitmap.createBitmap(660, 660, android.graphics.Bitmap.Config.ARGB_8888)
            original.setBounds(0, 0, 660, 660)
            original.draw(android.graphics.Canvas(baseline))
            val view = cgmNoticeIcon(context, id)
            val width = CGM_NOTICE_ICON_SIZE_DP * 10
            val height = width
            view.measure(
                android.view.View.MeasureSpec
                    .makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec
                    .makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, width, height)
            val enlarged = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(enlarged))
            val before = bounds(baseline)
            val after = bounds(enlarged)
            org.junit.Assert.assertEquals(width - 2f, maxOf(after.width(), after.height()), 3f)
            org.junit.Assert.assertEquals(before.width() / before.height(), after.width() / after.height(), 0.02f)
            assertTrue(after.left >= 0 && after.top >= 0 && after.right <= width && after.bottom <= height)
            baseline.recycle()
            enlarged.recycle()
        }
    }
}
