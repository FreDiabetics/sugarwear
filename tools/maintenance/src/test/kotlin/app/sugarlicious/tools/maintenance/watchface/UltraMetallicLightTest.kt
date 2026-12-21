package app.sugarlicious.tools.maintenance.watchface

import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class UltraMetallicLightTest {
    @Test
    fun `the exported original light preserves its size and sampled opacity`() {
        val image =
            ImageIO.read(
                watchfaceRepositoryRoot()
                    .resolve("watchfaces/orbit/src/main/res/drawable-nodpi/$ULTRA_METALLIC_LIGHT.png")
                    .toFile(),
            )
        assertEquals(480, image.width)
        assertEquals(480, image.height)
        val samples = listOf(Triple(0, 0, 0), Triple(240, 52, 47), Triple(427, 240, 61), Triple(240, 427, 47), Triple(52, 240, 62))
        for ((x, y, alpha) in samples) {
            assertEquals(alpha, image.getRGB(x, y) ushr 24, "Light opacity at $x,$y")
        }
    }
}
