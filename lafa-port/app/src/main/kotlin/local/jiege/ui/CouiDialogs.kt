package local.jiege.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.TextFieldValue
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.CouiDialogActionStyle
import com.itos.coui.dialog.CouiDialogDefaults
import com.itos.coui.dialog.CouiDialogMaterial
import com.itos.coui.dialog.Dialog
import com.itos.coui.dialog.InputDialog
import com.itos.coui.menu.rememberCouiWindowBackdrop
import com.itos.coui.theme.CouiTheme

/** The glass material behind a COUI dialog, when this device can draw it. */
@Composable
internal fun rememberOmniDialogMaterial(
    dark: Boolean = CouiTheme.isDark,
): Pair<CouiDialogMaterial?, CouiBackdrop?> {
    val backdrop = rememberCouiWindowBackdrop()
    val material = if (CouiDialogDefaults.isMaterialSupported() && backdrop != null) {
        CouiDialogDefaults.material(dark)
    } else {
        null
    }
    return material to backdrop
}

/** A COUI dialog with two buttons: [dismissText] closes it, [confirmText] (primary) runs [onConfirm]. */
@Composable
internal fun CouiConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissText: String = "取消",
    destructive: Boolean = false,
) {
    val dark = CouiTheme.isDark
    val scheme = CouiTheme.colorScheme
    val (material, backdrop) = rememberOmniDialogMaterial(dark)
    val colors = CouiDialogDefaults.colors(dark)
    val confirmColor = if (destructive) colors.destructive else scheme.accent
    Dialog(
        onDismissRequest = onDismiss,
        title = title,
        message = message,
        dark = dark,
        material = material,
        backdrop = backdrop,
        visible = true,
        dismissAction = CouiDialogAction(text = dismissText, onClick = onDismiss),
        confirmAction = CouiDialogAction(
            text = confirmText,
            style = CouiDialogActionStyle.Primary,
            colors = CouiDialogDefaults.primaryActionColors(confirmColor),
            onClick = onConfirm,
        ),
    )
}

/** A COUI input dialog: one text field with a counter, cancel and confirm actions. */
@Composable
internal fun CouiTextInputDialog(
    title: String,
    message: String?,
    placeholder: String,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    counter: String? = null,
    counterIsError: Boolean = false,
    dismissText: String = "取消",
) {
    val dark = CouiTheme.isDark
    val scheme = CouiTheme.colorScheme
    val (material, backdrop) = rememberOmniDialogMaterial(dark)
    InputDialog(
        value = value,
        onValueChange = onValueChange,
        onDismissRequest = onDismiss,
        title = title,
        message = message ?: "",
        placeholder = placeholder,
        clearContentDescription = "清空",
        counter = counter,
        counterIsError = counterIsError,
        dark = dark,
        accent = scheme.accent,
        material = material,
        backdrop = backdrop,
        visible = true,
        confirmAction = CouiDialogAction(
            text = confirmText,
            enabled = confirmEnabled,
            style = CouiDialogActionStyle.Primary,
            colors = CouiDialogDefaults.primaryActionColors(scheme.accent),
            onClick = onConfirm,
        ),
        dismissAction = CouiDialogAction(text = dismissText, onClick = onDismiss),
    )
}
