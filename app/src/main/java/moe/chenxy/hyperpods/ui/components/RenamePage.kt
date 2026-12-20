package moe.chenxy.hyperpods.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.chenxy.hyperpods.R
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.icons.useful.Cancel
import top.yukonga.miuix.kmp.icon.icons.useful.Confirm

/**
 * Rename sheet. The host must place this outside any focusable Popup: opening a
 * second window from inside the popup makes the popup lose focus and disposes
 * the sheet together with its IME connection.
 */
@Composable
fun RenamePod(
    show: MutableState<Boolean>,
    onNameChange: (String) -> Unit,
    deviceName: String,
    pending: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    var text by remember { mutableStateOf(deviceName) }

    LaunchedEffect(show.value) {
        if (show.value) {
            text = deviceName
            delay(500)
            focusRequester.requestFocus()
        }
    }

    CustomSuperBottomSheet(
        show = show,
        onDismissRequest = {
            focusRequester.freeFocus()
            show.value = false
        },
        leftAction = {
            IconButton(
                onClick = {
                    focusRequester.freeFocus()
                    show.value = false
                },
            ) {
                Icon(
                    imageVector = MiuixIcons.Useful.Cancel,
                    contentDescription = stringResource(android.R.string.cancel)
                )
            }
        },
        rightAction = {
            IconButton(
                enabled = !pending && text.trim().isNotEmpty() && '\u0000' !in text && text.trim().toByteArray().size <= 255,
                onClick = {
                    val newName = text.trim()
                    focusRequester.freeFocus()
                    show.value = false
                    if (newName != deviceName) {
                        onNameChange(newName)
                    }
                },
            ) {
                Icon(
                    imageVector = MiuixIcons.Useful.Confirm,
                    contentDescription = stringResource(android.R.string.ok)
                )
            }
        },
        title = stringResource(R.string.rename_title)
    ) {
        TextField(
            value = text,
            label = deviceName,
            useLabelAsPlaceholder = true,
            singleLine = true,
            modifier = Modifier.padding(top = 10.dp, bottom = 40.dp)
                .focusRequester(focusRequester = focusRequester),
            onValueChange = {
                text = it
            },
        )
    }
}
