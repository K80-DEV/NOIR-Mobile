package com.newoether.agora.ui.settings

import android.content.res.AssetManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.newoether.agora.R
import com.newoether.agora.ui.chat.message.LazyMarkdownTextContent
import com.newoether.agora.ui.chat.message.rememberChatMarkdownAssets
import java.io.IOException
import java.util.Locale

private const val PAGE_LINK = "https://manual.invalid/"

/** The folder that holds the manual in this language. */
internal fun manualFolder(locale: Locale): String = when (val language = locale.language) {
    "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh"
    "es", "fr", "de", "ru", "ja", "ko", "ar", "vi" -> language
    "pt" -> "pt-BR"
    else -> "en"
}

/** Reads a page. One that has no translation is shown in English. */
internal fun readManualPage(assets: AssetManager, folder: String, page: String): String {
    fun read(from: String) = assets.open("manual/$from/$page").bufferedReader().use { it.readText() }
    return manualMarkdown(try { read(folder) } catch (_: IOException) { read("en") })
}

private val FRONT_MATTER = Regex("""\A---\n.*?\n---\n""", RegexOption.DOT_MATCHES_ALL)
private val DIV = Regex("""(?m)^</?div\b.*\n?""")
private val ATTRIBUTES = Regex("""[ \t]*\{ ?[#.][^}\n]*\}""")
private val SITE_ICON = Regex(""" ?:(?:agora|material)-[a-z-]+: ?""")
private val PAGE_TARGET = Regex("""\]\(([a-z-]+\.md)(?:#[^)]*)?\)""")
private val NOTE = Regex("""(?m)^!!! \w+(?: "([^"\n]*)")?\n((?:(?: {4}.*)?\n?)+)""")

/** Turns a page written for the manual's website into plain Markdown. */
internal fun manualMarkdown(source: String): String = source.replace("\r\n", "\n")
    .replace(FRONT_MATTER, "")
    .replace(DIV, "")
    .replace(ATTRIBUTES, "")
    .replace(SITE_ICON, "")
    .replace(NOTE) { note ->
        val lines = note.groupValues[2].trimEnd().lines().map { it.removePrefix("    ") }
        val title = note.groupValues[1].takeIf { it.isNotEmpty() }?.let { listOf("**$it**", "") }.orEmpty()
        (title + lines).joinToString("\n", postfix = "\n\n") { "> $it" }
    }
    .replace(PAGE_TARGET) { "](" + PAGE_LINK + it.groupValues[1] + ")" }
    .trim()

/** The manual, read inside the app. Links between pages stay here, other links open as usual. */
@Composable
internal fun ManualDialog(startPage: String, onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val folder = manualFolder(LocalConfiguration.current.locales[0])
    var pages by rememberSaveable { mutableStateOf(listOf(startPage)) }
    val back = { if (pages.size > 1) pages = pages.dropLast(1) else onDismiss() }
    val outside = LocalUriHandler.current
    val links = remember(outside) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith(PAGE_LINK)) pages = pages + uri.removePrefix(PAGE_LINK) else outside.openUri(uri)
            }
        }
    }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = back)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                    }
                    Text(stringResource(R.string.documentation), style = MaterialTheme.typography.titleLarge)
                }
                CompositionLocalProvider(LocalUriHandler provides links) {
                    val page = pages.last()
                    key(page, pages.size) {
                        val text = remember(folder) { readManualPage(assets, folder, page) }
                        ManualText(text, rememberLazyListState(), Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ManualText(text: String, list: LazyListState, modifier: Modifier) {
    LazyMarkdownTextContent(
        text = text,
        renderContext = rememberChatMarkdownAssets(MaterialTheme.colorScheme.onSurface).renderContext,
        listState = list,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 24.dp, top = 8.dp, end = 24.dp, bottom = 24.dp),
    )
}
