package app.sugarlicious.tools.maintenance.watchface

import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class UltraMetallicLightTest {
    @Test
    fun `original light composition retains the transparent diagonals and four highlights`() {
        val image =
            ImageIO.read(
                watchfaceRepositoryRoot()
                    .resolve("watchfaces/orbit/src/main/res/drawable-nodpi/$ULTRA_METALLIC_LIGHT.png")
                    .toFile(),
            )
        assertEquals(512, image.width)
        assertEquals(512, image.height)
        for ((x, y) in listOf(0 to 0, 115 to 115, 115 to 390, 390 to 115, 390 to 390)) {
            assertEquals(0, image.getRGB(x, y) ushr 24, "Light opacity at $x,$y")
        }
        for ((x, y, alpha) in listOf(Triple(255, 55, 11), Triple(455, 255, 12), Triple(255, 455, 11), Triple(55, 255, 12))) {
            assertEquals((alpha shl 24) or 0xFFFFFF, image.getRGB(x, y), "Light pixel at $x,$y")
        }
    }
}
