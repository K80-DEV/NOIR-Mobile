package com.newoether.agora.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.newoether.agora.R

/** For a number that the slider next to it does not offer. */
@Composable
internal fun OwnNumberButton(title: String, value: Int?, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = modifier) { Text(stringResource(R.string.own_number)) }
    if (!open) return
    var typed by rememberSaveable { mutableStateOf(value?.toString().orEmpty()) }
    val number = typed.toIntOrNull()?.takeIf { it > 0 }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = typed, onValueChange = { text -> typed = text.filter(Char::isDigit).take(10) },
                isError = typed.isNotEmpty() && number == null, singleLine = true,
                supportingText = { Text(stringResource(R.string.own_number_tokens_desc)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(enabled = number != null, onClick = { open = false; onChange(checkNotNull(number)) }) {
                Text(stringResource(R.string.provider_save))
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.provider_cancel)) } },
    )
}
