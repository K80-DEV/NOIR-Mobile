package com.newoether.agora.sync.noir

import com.newoether.agora.data.CompactMedia
import com.newoether.agora.data.MediaKind
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.diagnostics.DeveloperDiagnostics
import com.newoether.agora.viewmodel.work.SecondLook
import com.newoether.agora.viewmodel.work.WorkOptions
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How the AI works, as far as both sides have a setting for it. */
internal data class NoirHarness(
    val keepGoing: Boolean = true,
    val work: WorkOptions = WorkOptions(),
    val developer: Boolean = false,
    val notebook: NotebookSettings = NotebookSettings(),
    val media: CompactMedia = CompactMedia(),
    /** Null if the user never chose it. The two sides do not have the same usual value. */
    val summaryAt: Int? = null,
    /** Closed once is closed on both sides. */
    val supportCard: Boolean = true,
) {
    /**
     * Each setting is an entry of its own, so that a change of one here and of another one on the server do not get in each other's way.
     * What is as usual has no entry. The texts are the same as in `harness_sync.py` of the server, so both have to change together.
     */
    fun entries(): Map<String, String> = buildMap {
        if (!keepGoing) put("keep_going", "off")
        if (work.review != SecondLook.OWN) put("review", work.review.name.lowercase())
        if (work.rules.isNotEmpty()) put("rules", Json.encodeToString(work.rules))
        if (developer) put("dev", Json.encodeToString(work.off.sorted()))
        if (!notebook.on) put("notebook", "off")
        if (!notebook.early) put("notebook_early", "off")
        val usual = NotebookSettings()
        if (notebook.tools != usual.tools) put("notebook_tools", "${notebook.tools}")
        if (notebook.thinking != usual.thinking) put("notebook_thinking", "${notebook.thinking}")
        if (notebook.result != usual.result) put("result", "${notebook.result}")
        if (notebook.readAhead) put("read_ahead", "on")
        if (MEDIA.any { media.leavesOut(it) != it.leftOut }) put("media", MEDIA.filter(media::leavesOut).joinToString(",") { it.key }.ifEmpty { "none" })
        // The server takes 50 to 95 percent from the app. What it cannot do stays here.
        summaryAt?.takeIf { it in 50..95 }?.let { put("summary_at", "$it") }
        if (!supportCard) put("support_card", "off")
    }

    /** With the entry [name] from the server. Null is the usual. What this version does not understand changes nothing. */
    fun with(name: String, text: String?): NoirHarness {
        val usual = NotebookSettings()
        fun number(otherwise: Int) = if (text == null) otherwise else text.toIntOrNull()
        return when (name) {
            "keep_going" -> copy(keepGoing = text != "off")
            "review" -> SecondLook.entries.find { it.name.lowercase() == (text ?: "own") }?.let { copy(work = work.copy(review = it)) }
            "rules" -> WorkOptions.rules(text.orEmpty())?.let { copy(work = work.copy(rules = it)) }
            "dev" -> if (text == null) copy(developer = false, work = work.copy(off = emptySet())) else
                runCatching { Json.decodeFromString<Set<String>>(text) }.getOrNull()?.let { copy(developer = true, work = work.copy(off = it)) }
            "notebook" -> copy(notebook = notebook.copy(on = text != "off"))
            "notebook_early" -> copy(notebook = notebook.copy(early = text != "off"))
            "notebook_tools" -> number(usual.tools)?.let { copy(notebook = notebook.copy(tools = it).checked()) }
            "notebook_thinking" -> number(usual.thinking)?.let { copy(notebook = notebook.copy(thinking = it).checked()) }
            "result" -> number(usual.result)?.let { copy(notebook = notebook.copy(result = it).checked()) }
            "read_ahead" -> copy(notebook = notebook.copy(readAhead = text == "on"))
            "media" -> text?.split(',').let { left -> copy(media = MEDIA.fold(media) { all, kind -> all.with(kind, if (left == null) kind.leftOut else kind.key in left) }) }
            "summary_at" -> if (text == null) copy(summaryAt = null) else text.toIntOrNull()?.takeIf { it in 50..95 }?.let { copy(summaryAt = it) }
            "support_card" -> copy(supportCard = text != "off")
            else -> null
        } ?: this
    }

    companion object {
        /** What both sides can leave out of a summary. */
        private val MEDIA = listOf(MediaKind.PICTURES, MediaKind.VIDEOS, MediaKind.FILES)
    }
}

/** Where the settings are. */
internal interface NoirHarnessStore {
    suspend fun read(): NoirHarness
    suspend fun change(change: (NoirHarness) -> NoirHarness)
}

internal class NoirHarnessSettings(private val settings: SettingsManager) : NoirHarnessStore {
    override suspend fun read() = NoirHarness(
        settings.keepGoing.enabled.first(), settings.workChecks.options.first(), settings.developerOptionsEnabled.first(),
        settings.notebook.settings.first(), settings.compactMedia.settings.first(), settings.chosenCompactThreshold.first(),
        settings.supportCard.wanted.first(),
    )

    override suspend fun change(change: (NoirHarness) -> NoirHarness) {
        val before = read()
        val after = change(before)
        if (after.keepGoing != before.keepGoing) settings.keepGoing.save(after.keepGoing)
        if (after.supportCard != before.supportCard) settings.supportCard.save(after.supportCard)
        if (after.work != before.work) settings.workChecks.change { it.copy(review = after.work.review, rules = after.work.rules, off = after.work.off) }
        if (after.notebook != before.notebook) settings.notebook.change { after.notebook }
        if (after.media != before.media) settings.compactMedia.change { after.media }
        if (after.summaryAt != before.summaryAt) settings.chooseCompactThreshold(after.summaryAt)
        if (after.developer != before.developer) {
            // As if it was turned off on this phone.
            if (!after.developer) DeveloperDiagnostics.disableAndClear()
            settings.saveDeveloperOptionsEnabled(after.developer)
        }
    }
}
