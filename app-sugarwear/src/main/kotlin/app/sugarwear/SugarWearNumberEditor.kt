package app.sugarwear

import android.app.Activity
import android.text.InputType
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView

internal object SugarWearNumberEditor {
    fun show(activity: Activity, title: String, current: Int, min: Int, max: Int, onValue: (Int) -> Unit) =
        showText(
            activity = activity,
            title = title,
            current = current.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED,
            validate = { raw -> if (raw.toIntOrNull()?.let { it in min..max } == true) null else "$min bis $max" },
            onValue = { onValue(it.toInt()) },
        )

    fun showText(
        activity: Activity,
        title: String,
        current: String,
        inputType: Int,
        validate: (String) -> String?,
        onValue: (String) -> Unit,
        onDismiss: () -> Unit = {},
        maxLength: Int? = null,
    ) {
        val dialog = ComponentDialog(activity, android.R.style.Theme_Material_NoActionBar)
        dialog.setContentView(
            ComposeView(dialog.context).apply {
                setContent {
                    SugarWearKeypad(
                        current = current,
                        placeholder = title,
                        allowDecimal = inputType and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0,
                        allowSigned = inputType and InputType.TYPE_NUMBER_FLAG_SIGNED != 0,
                        maxLength = maxLength ?: Int.MAX_VALUE,
                        canAccept = { it.isNotEmpty() || validate(it) == null },
                        onClose = dialog::dismiss,
                        onValue = { value ->
                            val error = validate(value)
                            if (error == null) {
                                onValue(value)
                                dialog.dismiss()
                            } else {
                                Toast.makeText(activity, error, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            },
        )
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
}
