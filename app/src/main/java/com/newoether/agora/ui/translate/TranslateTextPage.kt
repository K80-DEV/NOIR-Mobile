package com.newoether.agora.ui.translate

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.translate.Interpreter
import com.newoether.agora.translate.TextTranslator
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold

/** [given] is a message that is translated at once. */
@Composable
internal fun TranslateTextPage(tools: TranslatorTools, writer: TextTranslator, given: String?, onBack: () -> Unit) {
    val options by tools.options.collectAsState()
    val written by writer.written.collectAsState()
    var text by remember(given) { mutableStateOf(given.orEmpty()) }
    val into = options.into.ifEmpty { options.a }
    LaunchedEffect(given) { if (given != null) writer.translate(given, into) }
    CollapsingSettingsScaffold(title = stringResource(R.string.translator_text), onBack = onBack) {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 280.dp), label = { Text(stringResource(R.string.translator_text_hint)) }, minLines = 3,
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Into(into) { code ->
                tools.change { it.copy(into = code) }
                if (written.translation.isNotEmpty() || written.busy) writer.translate(text, code)
            }
            Button({ writer.translate(text, into) }, enabled = text.isNotBlank() && !written.busy) { Text(stringResource(R.string.translator_text_go)) }
        }
        if (written.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        written.problem?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        if (written.translation.isNotEmpty()) {
            SelectionContainer(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(written.translation, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content, localeList = LocaleList(written.to)))
            }
            if (!written.busy) Row(Modifier.padding(horizontal = 8.dp)) {
                @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
                IconButton({ clipboard.setText(AnnotatedString(written.translation)) }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy)) }
                IconButton({ tools.translator.read(written.translation, written.to) }) { Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.tts_speak)) }
            }
        }
    }
}

@Composable
private fun Into(code: String, onChoose: (String) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) {
        Text(stringResource(R.string.translator_into, Interpreter.languages[code] ?: code))
        Icon(Icons.Rounded.ArrowDropDown, null)
    }
    NoirDropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp)) {
        Interpreter.languages.forEach { (key, name) -> NoirDropdownMenuItem(text = { Text(name) }, onClick = { open = false; onChoose(key) }) }
    }
}
