package app.sugarwear

import android.graphics.RectF
import androidx.core.graphics.PathParser
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CgmLegacySensorIconGeometryTest {
    @Test fun `status vectors render at forty dp of visible height`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val failures = mutableListOf<String>()
        listOf(
            R.drawable.ic_alarm_signalverlust,
            R.drawable.ic_alarm_bluetooth,
            R.drawable.ic_sensor_paused,
            R.drawable.ic_alarm_sensorfehler,
        ).forEach { id ->
            val drawable = context.getDrawable(id)!!
            // Ten pixels per dp makes transparent margins and clipping measurable.
            val height = 400
            val width = (height * drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight).toInt()
            val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, width, height)
                drawable.draw(android.graphics.Canvas(bitmap))
                val visibleRows =
                    (0 until height).filter { y ->
                        (0 until width).any { x -> android.graphics.Color.alpha(bitmap.getPixel(x, y)) > 16 }
                    }
                val visibleHeight = visibleRows.last() - visibleRows.first() + 1
                if (kotlin.math.abs(height - visibleHeight) > 5) failures += "Visible height for ${context.resources.getResourceEntryName(id)}: $visibleHeight"
            } finally {
                bitmap.recycle()
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun `original status paths fit their viewport without distortion or clipping`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val failures = mutableListOf<String>()
        listOf(
            R.drawable.ic_alarm_signalverlust,
            R.drawable.ic_alarm_bluetooth,
            R.drawable.ic_sensor_paused,
            R.drawable.ic_alarm_sensorfehler,
        ).forEach { id ->
            val bounds = RectF()
            var viewportWidth = 0f
            var viewportHeight = 0f
            var translateX = 0f
            var translateY = 0f
            context.resources.getXml(id).use { xml ->
                val ns = "http://schemas.android.com/apk/res/android"
                while (xml.eventType != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG) {
                        when (xml.name) {
                            "vector" -> {
                                viewportWidth = xml.getAttributeValue(ns, "viewportWidth").toFloat()
                                viewportHeight = xml.getAttributeValue(ns, "viewportHeight").toFloat()
                            }
                            "group" -> {
                                translateX = xml.getAttributeValue(ns, "translateX")?.toFloat() ?: 0f
                                translateY = xml.getAttributeValue(ns, "translateY")?.toFloat() ?: 0f
                            }
                            "path" -> {
                                val pathBounds = RectF()
                                val points = PathParser.createPathFromPathData(xml.getAttributeValue(ns, "pathData")).approximate(.001f)
                                val xs = points.indices.filter { it % 3 == 1 }.map { points[it] }
                                val ys = points.indices.filter { it % 3 == 2 }.map { points[it] }
                                pathBounds.set(xs.min(), ys.min(), xs.max(), ys.max())
                                pathBounds.offset(translateX, translateY)
                                bounds.union(pathBounds)
                            }
                        }
                    }
                    xml.next()
                }
            }
            val name = context.resources.getResourceEntryName(id)
            println("$name bounds=$bounds viewport=$viewportWidth x $viewportHeight")
            if (bounds.left < -0.01f || bounds.top < -0.01f || bounds.right > viewportWidth + .01f || bounds.bottom > viewportHeight + .01f) {
                failures += "$name clipped: $bounds in $viewportWidth x $viewportHeight"
            }
            val drawable = context.getDrawable(id)!!
            val intrinsicRatio = drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight
            assertTrue("$name proportions", kotlin.math.abs(intrinsicRatio - viewportWidth / viewportHeight) < .02f)
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
