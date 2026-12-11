package app.sugarwear

import android.media.AudioManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

// Coordinates and idle fill from the supplied keypad.svg viewBox.
private const val ARTBOARD = 512f
private const val KEY_DIAMETER = 94.44f
private const val CENTER_KEY_X = 215.16f
private const val CENTER_KEY_Y = 252.63f
private const val KEY_COLUMN_STEP = 102.4f
private const val KEY_ROW_STEP = 97.28f
private const val ACTION_KEY_X = 420.64f
private const val KEYPAD_BACKDROP_ALPHA = .32f
private val keypadKeyColor = Color(0xFF515151)

internal fun typeFingerstickKey(value: String, key: String, replace: Boolean): String {
    val base = if (replace) "" else value.replace(',', '.')
    return when {
        key == "⌫" -> base.dropLast(1)
        key == "." && '.' in base -> base
        key == "." && base.isEmpty() -> "0."
        else -> base + key
    }
}

@Composable
internal fun FingerstickKeypad(current: String, unit: String, onClose: () -> Unit, onValue: (String) -> Unit) {
    SugarWearKeypad(
        current = current,
        placeholder = stringResource(R.string.fingerstick_keypad_placeholder),
        suffix = unit,
        allowDecimal = true,
        maxLength = 8,
        canAccept = { parseFingerstickValue(it) != null },
        onClose = onClose,
        onValue = onValue,
    )
}

@Composable
internal fun SugarWearKeypad(
    current: String,
    placeholder: String,
    suffix: String = "",
    allowDecimal: Boolean = false,
    allowSigned: Boolean = false,
    maxLength: Int = Int.MAX_VALUE,
    canAccept: (String) -> Boolean,
    onClose: () -> Unit,
    onValue: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(current) }
    var replace by rememberSaveable { mutableStateOf(current.isNotEmpty()) }
    val context = LocalContext.current
    val view = LocalView.current

    fun feedback() {
        val audio = context.getSystemService(AudioManager::class.java)
        when (audio?.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            AudioManager.RINGER_MODE_VIBRATE -> view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    fun type(key: String) {
        feedback()
        val edited =
            when (key) {
                "-" -> if (value.startsWith("-")) value.drop(1) else "-$value"
                else -> typeFingerstickKey(value, key, replace)
            }
        if (edited.length <= maxLength) value = edited
        replace = false
    }

    BackHandler(onBack = onClose)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = KEYPAD_BACKDROP_ALPHA)),
        contentAlignment = Alignment.Center,
    ) {
        val side = minOf(maxWidth, maxHeight)
        val accept = stringResource(R.string.fingerstick_keypad_accept)
        val erase = stringResource(R.string.fingerstick_keypad_delete)
        val decimal = stringResource(R.string.fingerstick_keypad_decimal)
        val interaction = remember { MutableInteractionSource() }
        Box(
            Modifier
                .size(side)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, onClick = {}),
        ) {
            Box(Modifier.align(Alignment.TopCenter).offset(y = side * (52f / ARTBOARD))) {
                BasicText(
                    if (value.isEmpty()) {
                        placeholder
                    } else if (suffix.isEmpty()) {
                        value
                    } else {
                        "$value $suffix"
                    },
                    style =
                        TextStyle(
                            color = if (value.isEmpty()) Color(0xFF777777) else Color.White,
                            fontSize = (side.value * if (value.isEmpty()) .066f else .097f).sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
            }
            for (index in 0..8) {
                val digit = (index + 1).toString()
                val x = CENTER_KEY_X + KEY_COLUMN_STEP * (index % 3 - 1)
                val y = CENTER_KEY_Y + KEY_ROW_STEP * (index / 3 - 1)
                KeypadKey(side, x, y, digit) { type(digit) }
            }
            if (allowSigned) {
                KeypadKey(side, CENTER_KEY_X - KEY_COLUMN_STEP, CENTER_KEY_Y + 2 * KEY_ROW_STEP, "-") { type("-") }
            }
            KeypadKey(side, ACTION_KEY_X, 158.235f, "", R.drawable.fingerstick_keypad_delete, erase) { type("⌫") }
            KeypadKey(
                side,
                CENTER_KEY_X,
                CENTER_KEY_Y + 2 * KEY_ROW_STEP,
                "0",
                onLongClickLabel = if (allowDecimal) decimal else null,
                onLongClick = if (allowDecimal) ({ type(".") }) else null,
            ) { type("0") }
            KeypadKey(
                side,
                ACTION_KEY_X,
                256.62f,
                "",
                R.drawable.fingerstick_keypad_accept,
                accept,
                enabled = canAccept(value),
            ) {
                feedback()
                onValue(value)
            }
        }
    }
}

@Composable
private fun KeypadKey(
    side: Dp,
    x: Float,
    y: Float,
    label: String,
    icon: Int? = null,
    description: String? = null,
    enabled: Boolean = true,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lift by animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = .66f, stiffness = 650f), label = "key lift")
    val diameter = side * (KEY_DIAMETER / ARTBOARD)
    Box(
        Modifier
            .offset(side * (x / ARTBOARD) - diameter / 2, side * (y / ARTBOARD) - diameter / 2)
            .size(diameter)
            .zIndex(if (lift > 0f) 1f else 0f)
            .semantics { if (icon == null && description != null) contentDescription = description }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                hapticFeedbackEnabled = false,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1f + .18f * lift
                    scaleY = scaleX
                    val towardCenter = if (icon == null) side.toPx() / ARTBOARD * .10f else 0f
                    translationX = (CENTER_KEY_X - x) * towardCenter * lift
                    translationY = ((CENTER_KEY_Y - y) * towardCenter - 12f * density) * lift
                    alpha = if (enabled) 1f else .38f
                }.clip(CircleShape)
                .background(if (icon == null) keypadKeyColor.copy(alpha = .7f - .22f * lift.coerceIn(0f, 1f)) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Image(painterResource(icon), description, Modifier.fillMaxSize())
            } else {
                BasicText(label, style = TextStyle(color = Color.White, fontSize = (side.value * .111f).sp, fontWeight = FontWeight.Bold))
            }
        }
    }
}
