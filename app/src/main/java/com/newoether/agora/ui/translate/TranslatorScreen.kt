package com.newoether.agora.ui.translate

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.ScreenRotationAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.newoether.agora.R
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.data.TextToSpeechSettings
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.translate.Doing
import com.newoether.agora.translate.Interpreter
import com.newoether.agora.translate.Said
import com.newoether.agora.translate.Side
import com.newoether.agora.translate.Talk
import com.newoether.agora.translate.TextTranslator
import com.newoether.agora.translate.Translator
import com.newoether.agora.translate.TranslatorOptions
import com.newoether.agora.ui.components.NoirDropdownMenu
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import com.newoether.agora.ui.fold.LocalFoldState
import com.newoether.agora.ui.fold.rememberDeskFold
import kotlinx.coroutines.flow.StateFlow

/** What the screens need from the rest of the app. */
internal class TranslatorTools(
    val translator: Translator,
    val options: StateFlow<TranslatorOptions>,
    val change: ((TranslatorOptions) -> TranslatorOptions) -> Unit,
    val hearing: StateFlow<SpeechRecognitionSettings>,
    val voices: StateFlow<TextToSpeechSettings>,
    val ready: (SpeechRecognitionConfig) -> Boolean,
    val models: SettingsRepository,
    val microphone: (String) -> Unit,
    val speaker: (String) -> Unit,
    val moreEars: () -> Unit,
)

@Composable
internal fun TranslatorScreens(tools: TranslatorTools, onClose: () -> Unit, writer: TextTranslator, given: String? = null) {
    var writing by rememberSaveable { mutableStateOf(false) }
    if (given != null) return TranslateTextPage(tools, writer, given, onClose)
    if (writing) {
        BackHandler { writing = false }
        return TranslateTextPage(tools, writer, null) { writing = false }
    }
    var choosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = choosing) { choosing = false }
    if (choosing) TranslatorOptionsPage(tools) { choosing = false }
    else TranslatorTalk(tools, onOptions = { tools.translator.stop(); choosing = true }, onWrite = { tools.translator.stop(); writing = true }, onClose = onClose)
}

private val SMALL_HEIGHT = 480.dp
private val SMALL_WIDTH = 560.dp
private val WIDE = 700.dp

@Composable
private fun TranslatorTalk(tools: TranslatorTools, onOptions: () -> Unit, onWrite: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val talk by tools.translator.talk.collectAsState()
    val options by tools.options.collectAsState()
    val denied = stringResource(R.string.meeting_no_microphone)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given -> if (given) tools.translator.start() else tools.translator.problem(denied) }
    fun allowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val view = LocalView.current
    DisposableEffect(talk.open) { view.keepScreenOn = talk.open; onDispose { view.keepScreenOn = false } }

    val half: @Composable (Side, Modifier) -> Unit = { side, modifier ->
        Half(side, talk, options, modifier, onLanguage = { code -> tools.translator.forgetFound(); tools.change { if (side == Side.A) it.copy(a = code) else it.copy(b = code) } },
            onAgain = tools.translator::again, onDown = { if (allowed()) tools.translator.hold(side) else permission.launch(Manifest.permission.RECORD_AUDIO) }, onUp = tools.translator::release)
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Controls(talk, options, modifier, onClose, onOptions, onWrite,
            onGo = { if (talk.open) tools.translator.stop() else if (allowed()) tools.translator.start() else permission.launch(Manifest.permission.RECORD_AUDIO) },
            onTurn = { tools.change { it.copy(opposite = !it.opposite) } }, onAloud = { if (options.aloud) tools.translator.hush(); tools.change { it.copy(aloud = !it.aloud) } })
    }
    val hinge = LocalFoldState.current.hinge?.takeIf { it.vertical && (it.separating || LocalFoldState.current.bent) }
    val desk = rememberDeskFold()
    val above = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val turned = if (options.opposite) Modifier.rotate(180f) else Modifier
        when {
            maxHeight < SMALL_HEIGHT && maxWidth < SMALL_WIDTH -> SmallTalk(talk, controls, options, onDown = { side -> if (allowed()) tools.translator.hold(side) else permission.launch(Manifest.permission.RECORD_AUDIO) }, onUp = tools.translator::release)
            desk != null -> Column {
                half(Side.B, Modifier.fillMaxWidth().height(maxOf(0.dp, desk.top - above)).then(turned))
                Spacer(Modifier.height(desk.bottom - desk.top))
                controls(Modifier)
                half(Side.A, Modifier.fillMaxWidth().weight(1f))
            }
            hinge != null || maxWidth >= WIDE && maxWidth > maxHeight -> Column {
                controls(Modifier)
                Row(Modifier.weight(1f)) {
                    val density = LocalDensity.current
                    val left: Dp? = hinge?.let { with(density) { it.left.toDp() } }
                    half(Side.A, (if (left != null) Modifier.width(left) else Modifier.weight(1f)).fillMaxHeight())
                    if (hinge != null) Spacer(Modifier.width(with(density) { (hinge.right - hinge.left).toDp() }))
                    half(Side.B, Modifier.weight(1f).fillMaxHeight().then(turned))
                }
            }
            else -> Column {
                half(Side.B, Modifier.fillMaxWidth().weight(1f).then(turned))
                controls(Modifier)
                half(Side.A, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun Controls(talk: Talk, options: TranslatorOptions, modifier: Modifier, onClose: () -> Unit, onOptions: () -> Unit, onWrite: () -> Unit, onGo: () -> Unit, onTurn: () -> Unit, onAloud: () -> Unit) = Column(modifier) {
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        IconButton(onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.notebook_close)) }
        FilledTonalIconToggleButton(options.opposite, { onTurn() }) { Icon(Icons.Rounded.ScreenRotationAlt, stringResource(R.string.translator_turn)) }
        Button(onGo, Modifier.weight(1f, fill = false), enabled = options.a != options.b) {
            Icon(if (talk.open) Icons.Rounded.Stop else Icons.Rounded.Mic, null)
            Text(stringResource(if (talk.open) R.string.translator_stop else R.string.translator_start), Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FilledTonalIconToggleButton(options.aloud, { onAloud() }) { Icon(if (options.aloud) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, stringResource(R.string.translator_aloud)) }
        IconButton(onWrite) { Icon(Icons.Rounded.Keyboard, stringResource(R.string.translator_text)) }
        IconButton(onOptions) { Icon(Icons.Rounded.Tune, stringResource(R.string.translator_options)) }
    }
    if (talk.open || talk.held != null) LinearProgressIndicator({ talk.level }, Modifier.fillMaxWidth())
    val doing = when (talk.doing) {
        Doing.NOTHING -> null
        Doing.LISTENING -> R.string.translator_listening
        Doing.WRITING -> R.string.translator_writing
        Doing.TRANSLATING -> R.string.translator_translating
        Doing.SPEAKING -> R.string.translator_speaking
    }
    val same = if (options.a == options.b) stringResource(R.string.translator_same) else null
    (talk.problem ?: same)?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis) }
        ?: doing?.let { Text(stringResource(it), Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    HorizontalDivider()
}

@Composable
private fun Half(side: Side, talk: Talk, options: TranslatorOptions, modifier: Modifier, onLanguage: (String) -> Unit, onAgain: (Said) -> Unit, onDown: () -> Unit, onUp: () -> Unit) = Column(modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
    val bar: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            LanguageButton(side, if (side == Side.A) options.a else options.b, talk.found, onLanguage)
            HoldButton(talk.held == side, options.a != options.b, onDown, onUp)
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(talk.said.size) { if (talk.said.isNotEmpty()) list.animateScrollToItem(talk.said.size - 1) }
    if (side == Side.B) bar()
    LazyColumn(Modifier.weight(1f).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, list, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
        items(talk.said, key = { it.id }) { said -> Line(said, mine = said.from == side, onAgain) }
    }
    if (side == Side.A) bar()
}

@Composable
private fun Line(said: Said, mine: Boolean, onAgain: (Said) -> Unit) {
    fun style(base: TextStyle, language: String) = base.copy(textDirection = TextDirection.Content, localeList = language.takeIf { it.isNotEmpty() }?.let { LocaleList(it) })
    if (mine) Text(said.text, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = style(MaterialTheme.typography.bodyLarge, said.language))
    else Column(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.translator_again)) { onAgain(said) }) {
        Text(said.translation, style = style(MaterialTheme.typography.headlineSmall, said.to))
        Text(said.text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = style(MaterialTheme.typography.bodyMedium, said.language))
    }
}

/** On the outer screen of a flip: only the last sentence, and the two buttons. */
@Composable
private fun SmallTalk(talk: Talk, controls: @Composable (Modifier) -> Unit, options: TranslatorOptions, onDown: (Side) -> Unit, onUp: () -> Unit) = Column(Modifier.fillMaxSize()) {
    controls(Modifier)
    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.Center) {
        talk.said.lastOrNull()?.let { said -> item { Line(said, mine = false) {} } }
    }
    FlowRow(Modifier.fillMaxWidth().padding(8.dp), Arrangement.SpaceEvenly) {
        for (side in Side.entries) {
            val code = if (side == Side.A) options.a else options.b.ifEmpty { talk.found }
            HoldButton(talk.held == side, options.a != options.b, { onDown(side) }, onUp, Interpreter.languages[code] ?: stringResource(R.string.translator_auto))
        }
    }
}

@Composable
private fun LanguageButton(side: Side, code: String, found: String, onChoose: (String) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val auto = stringResource(R.string.translator_auto)
    val shown = Interpreter.languages[code] ?: Interpreter.languages[found]?.let { "$auto: $it" } ?: auto
    val label = stringResource(if (side == Side.A) R.string.translator_mine else R.string.translator_theirs)
    TextButton({ open = true }) {
        Column { Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(shown, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        Icon(Icons.Rounded.ArrowDropDown, null)
    }
    NoirDropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp)) {
        if (side == Side.B) NoirDropdownMenuItem(text = { Text(auto) }, onClick = { open = false; onChoose("") })
        Interpreter.languages.forEach { (key, name) -> NoirDropdownMenuItem(text = { Text(name) }, onClick = { open = false; onChoose(key) }) }
    }
}

/** Held while one speaks. For a screen reader it starts with one tap and ends with the next. */
@Composable
private fun HoldButton(held: Boolean, enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit, name: String? = null) {
    val down by rememberUpdatedState(onDown)
    val up by rememberUpdatedState(onUp)
    val isHeld by rememberUpdatedState(held)
    val label = stringResource(R.string.translator_hold)
    Surface(
        color = if (held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer, shape = CircleShape,
        modifier = Modifier.heightIn(min = 48.dp).then(if (!enabled) Modifier else Modifier
            .semantics { onClick(label) { if (isHeld) up() else down(); true } }
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); down(); waitForUpOrCancellation(); up() } }),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Mic, null, Modifier.size(20.dp))
            Text(name ?: stringResource(if (held) R.string.translator_speak_now else R.string.translator_hold), Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
