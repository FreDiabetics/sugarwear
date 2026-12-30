package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

// Rendered from assets/json/ultra_analog_lighting_effect_still.json with Lottie-Web 5.12.2.
internal const val ULTRA_METALLIC_LIGHT = "sugarwear_ultra_metallic_light"
internal const val ULTRA_METALLIC_TILT = "[ACCELEROMETER_IS_SUPPORTED] ? [ACCELEROMETER_ANGLE_XY] * 4.0 / 3.0 : 0"

internal fun Element.addUltraMetallicLight(x: Int, y: Int, size: Int, alpha: Int): Element =
    add("PartImage", "name" to ULTRA_METALLIC_LIGHT, "x" to x, "y" to y, "width" to size, "height" to size, "alpha" to alpha).apply {
        set("pivotX" to "0.5", "pivotY" to "0.5")
        add("Image", "resource" to ULTRA_METALLIC_LIGHT)
        add("Gyro", "angle" to ULTRA_METALLIC_TILT)
        // Sweep into the live tilt angle during the device's ambient transition.
        add("Variant", "mode" to "AMBIENT", "target" to "angle", "value" to -90, "interpolation" to "EASE_OUT")
    }
