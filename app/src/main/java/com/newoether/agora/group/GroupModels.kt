package com.newoether.agora.group

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class GroupPerson(
    val id: String,
    val name: String,
    val ai: String = "",
    /** "in", or "waits" until the host lets this person in. */
    val state: String = "in",
    @SerialName("ai_state") val aiState: String = "",
    val busy: Boolean = false,
    val here: Boolean = false,
)

@Serializable
internal data class GroupMessage(
    val seq: Long,
    val at: Double,
    val member: String,
    /** "person", "ai" or "note". */
    val kind: String,
    val name: String = "",
    @SerialName("ai_of") val aiOf: String = "",
    val text: String,
)

@Serializable
internal data class GroupNews(
    val messages: List<GroupMessage>,
    val people: List<GroupPerson>,
    val stamp: String = "",
    val state: String,
    val title: String,
    @SerialName("ai_limit") val aiLimit: Int = 0,
)

/** What one's own AI can use in a group. Everything it uses is asked about as well. */
internal enum class GroupKind { WEB, MEMORY, FILES, COMMANDS, SERVICES, PERSONAL, ALL }

@Serializable
internal data class GroupSettings(
    /** "mention", "people" or "all". */
    val answers: String = "mention",
    val prompt: Boolean = true,
    val about: String = "",
    val web: Boolean = false,
    val memory: Boolean = false,
    val files: Boolean = false,
    val commands: Boolean = false,
    val services: Boolean = false,
    /** Empty: the model that is selected in the app. */
    val model: String = "",
    val screenOn: Boolean = false,
) {
    fun has(kind: GroupKind) = when (kind) {
        GroupKind.WEB -> web
        GroupKind.MEMORY -> memory
        GroupKind.FILES -> files
        GroupKind.COMMANDS -> commands
        GroupKind.SERVICES -> services
        GroupKind.PERSONAL, GroupKind.ALL -> true
    }
}

/** One's own place in a group, as it is kept on the phone. */
@Serializable
internal data class SavedSeat(
    val id: String,
    val group: String,
    val title: String,
    val name: String,
    val ai: String,
    val addresses: List<String>,
    val fingerprint: String,
    val member: String,
    val secret: String,
    val settings: GroupSettings = GroupSettings(),
    val state: String = "in",
    val created: Long = 0,
)

internal enum class AiState { OFF, WAITS, ON }

internal data class GroupNotice(val kind: Kind, val detail: String = "") {
    enum class Kind { NO_CONNECTION, UNEXPECTED, JOINED, LIMIT, HOST, AI_FAILED, WENT_AWAY }
}

internal data class GroupGrant(val kind: GroupKind, val until: Long)

/** What the AI wants to do. [once]: it cannot be allowed for some time. */
internal data class GroupAsk(val id: String, val kind: GroupKind, val tool: String, val text: String, val once: Boolean, val until: Long)

internal enum class GroupStage { IDLE, THINKS, USES, WAITS_FOR_USER }

internal data class GroupView(
    val seat: SavedSeat,
    val people: List<GroupPerson> = emptyList(),
    val ai: AiState = AiState.OFF,
    val stage: GroupStage = GroupStage.IDLE,
    val tool: String = "",
    val aiLimit: Int = 0,
    val grants: List<GroupGrant> = emptyList(),
    val asks: List<GroupAsk> = emptyList(),
    val notice: GroupNotice? = null,
    /** While the user is away: when the AI goes off. */
    val offAt: Long? = null,
)
