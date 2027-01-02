package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.FoldFeature
import java.text.Normalizer

/** What can be found on each page besides its title and description. The names are those shown on the page. */
internal val settingsOnPage: Map<String, List<Int>> = mapOf(
    "provider" to listOf(R.string.provider_api_keys, R.string.embedding_base_url_label, R.string.local_models_title, R.string.custom_provider_add_title),
    "profile" to listOf(R.string.agent_name, R.string.profile_pronouns, R.string.profile_personality, R.string.profile_people, R.string.sending_title, R.string.sending_sign, R.string.profile_style, R.string.profile_zone),
    "models" to listOf(R.string.featherless_browse, R.string.model_alias_label),
    "hardware" to listOf(R.string.hw_run_on, R.string.hw_test),
    "generation" to listOf(R.string.gen_thinking_enabled, R.string.replay_reasoning_in_history, R.string.openai_service_tier_title,
        R.string.gen_temperature, R.string.gen_max_tokens, R.string.gen_top_p, R.string.attachments_group_title, R.string.image_quality_title),
    "context" to listOf(R.string.context_window_default, R.string.model_limits),
    "harness" to listOf(R.string.keep_going, R.string.work_checks_look, R.string.work_checks_rules, R.string.context_compact_auto, R.string.context_compact_model, R.string.context_compact_prompt),
    "titlegen" to listOf(R.string.title_gen_model, R.string.title_gen_prompt),
    "transcription" to listOf(R.string.transcription_model, R.string.transcription_prompt),
    "imagegen" to listOf(R.string.image_gen_model, R.string.image_gen_size),
    "voice" to listOf(R.string.settings_stt_title, R.string.settings_tts_title, R.string.voice_call_settings_title),
    "assistant" to listOf(R.string.assistant_model, R.string.assistant_prompt, R.string.kind_keep, R.string.helper_title, R.string.helper_appointments, R.string.helper_replies, R.string.helper_quiet, R.string.assistant_behavior, R.string.assistant_messages, R.string.assistant_replies, R.string.assistant_calendar, R.string.ears_title, R.string.ears_teach),
    "websearch" to listOf(R.string.web_search_provider_label),
    "search" to listOf(R.string.memory_access_past, R.string.auto_cache, R.string.embedding_title, R.string.search_match_label, R.string.rag_threshold_label),
    "shell" to listOf(R.string.shell_confirm_setting, R.string.sandbox_title, R.string.shell_devices),
    "mcp" to listOf(R.string.mcp_servers),
    "connections" to listOf(R.string.connector_add, R.string.connector_may),
    "phoneuse" to listOf(R.string.phone_app_access, R.string.phone_permissions),
    "automation" to listOf(R.string.automation_ai_tools, R.string.automation_exact_execution, R.string.automation_wake_lock, R.string.automation_battery_optimization),
    "subagents" to listOf(R.string.subagents_limits_title),
    "interaction" to listOf(R.string.ask_user_enable, R.string.ask_user_timeout),
    "proxy" to listOf(R.string.proxy_bypass),
    "webui" to listOf(R.string.webui_https),
    "sync" to listOf(R.string.noir_server, R.string.noir_auto_sync, R.string.noir_command_allow_all, R.string.noir_command_background, R.string.noir_push_title),
    "memory" to listOf(R.string.memory_active_title, R.string.memory_saved_title),
    "datacontrol" to listOf(R.string.data_import_title, R.string.data_export_title, R.string.storage_title, R.string.auto_backup_title,
        R.string.gpt_import_title, R.string.claude_import_title, R.string.kai_import_title, R.string.kate_import_title,
        R.string.lock_title, R.string.backup_password_auto, R.string.cloud_title),
    "usage" to listOf(R.string.usage_chart_daily, R.string.usage_by_model, R.string.spending, R.string.spending_prices),
    "appearance" to listOf(R.string.theme_mode, R.string.amoled_mode, R.string.dynamic_color, R.string.color_scheme, R.string.agent_name,
        R.string.sidebar_width, R.string.reduce_motion, R.string.haptic_feedback, R.string.stick_to_bottom, R.string.blur_effects,
        R.string.auto_wrap_code_blocks, R.string.chat_font_size, R.string.code_block_font_size, R.string.font_title),
    "face" to faceFeatures.map { it.text.first },
    "fold" to (FoldFeature.entries - faceFeatures.toSet()).map { it.text.first } + R.string.fold_bend,
    "about" to listOf(R.string.about_version, R.string.about_check_updates, R.string.about_license, R.string.about_privacy_policy, R.string.show_documentation_links),
)

/** A page that matches the search. [settings] names what matched on it, if that was not its own title. */
internal data class SettingsFound(val category: SettingsCategory, val settings: List<String> = emptyList())

private val marks = Regex("\\p{Mn}+")
private fun plain(text: String) = marks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase()

/** Pages on which every word of [query] occurs. Those that match by their title come first. */
internal fun findSettings(groups: List<SettingsGroupData>, query: String, text: (Int) -> String): List<SettingsFound> {
    val words = plain(query).split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    return groups.flatMap { it.items }.mapNotNull { page ->
        val title = plain(text(page.titleRes))
        val names = settingsOnPage[page.key].orEmpty().map(text)
        val all = (listOf(title, plain(text(page.descriptionRes))) + names.map(::plain)).joinToString(" ")
        if (!words.all { it in all }) return@mapNotNull null
        SettingsFound(page, if (words.all { it in title }) emptyList() else names.filter { name -> words.any { it in plain(name) } })
    }.sortedBy { found -> if (words.all { it in plain(text(found.category.titleRes)) }) 0 else 1 }
}

/** The pages to show: grouped as usual, or in one list while something is searched. */
@Composable
internal fun rememberSettingsFound(groups: List<SettingsGroupData>, query: String): List<SettingsFound>? {
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales
    return remember(groups, query, language) {
        if (query.isBlank()) null else findSettings(groups, query, context::getString)
    }
}

@Composable
internal fun SettingsSearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.settings_search_hint)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { onQuery("") }) {
                Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.models_clear_search))
            }
        }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedBorderColor = Color.Transparent,
        ),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier.fillMaxWidth(),
    )
}
