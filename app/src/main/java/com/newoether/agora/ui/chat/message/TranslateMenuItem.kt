package com.newoether.agora.ui.chat.message

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.translate.TranslatorActivity
import com.newoether.agora.ui.components.NoirDropdownMenuItem

/** Shows the message in another language. The chat stays as it is. */
@Composable
internal fun TranslateMenuItem(text: String, onDone: () -> Unit) {
    val context = LocalContext.current
    NoirDropdownMenuItem(
        text = { Text(stringResource(R.string.translator_text_go)) },
        onClick = {
            onDone()
            TranslatorActivity.translate(context, text)
        },
        leadingIcon = { Icon(Icons.Rounded.Translate, null) },
    )
}
