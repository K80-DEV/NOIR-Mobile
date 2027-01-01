package com.newoether.agora.data

import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * What NOIR does on foldables, flips, tablets and in windows. Each of them has a switch.
 * [key] is stored and exported, so it must not change.
 */
enum class FoldFeature(val key: String, val default: Boolean = true) {
    LIST("list"),
    /** The list of chats on the side where one stops reading. */
    OTHER_SIDE("other_side", false),
    SETTINGS("settings"),
    TASKS("tasks"),
    PANEL("panel"),
    /** The background screen of Phone Use beside the chat instead of in its floating window. */
    PHONE_SCREEN("phone_screen"),
    SECOND_CHAT("second_chat"),
    ASK_BOTH("ask_both"),
    SWAP("swap", false),
    HINGE("hinge"),
    FOLLOW("follow"),
    DROP("drop"),
    DRAG("drag"),
    PHONE("phone", false),

    DESK("desk"),
    DESK_TEXT("desk_text"),
    DESK_AWAKE("desk_awake"),
    DESK_VOICE("desk_voice", false),
    FACE("face"),
    TEXT_FACE("text_face"),
    /** A tab in the side panel that shows the face in place of the chats. */
    FACE_TAB("face_tab"),
    /** Tells the AI about its face, see `FEELINGS_NOTE`. */
    FEELINGS("feelings"),
    FLASH("flash"),
    NUDGE("nudge", false),
    CLOSE_VOICE("close_voice", false),
    CLOSE_LOCK("close_lock", false),

    COVER("cover"),
    COVER_TALL("cover_tall", false),
    COVER_PRIVATE("cover_private", false),
    WIDGET("widget"),

    WINDOW("window"),
    KEYS("keys"),
}

/** How the AI looks in a conversation. */
enum class FaceKind(val key: String) { EYES("eyes"), VISOR("visor"), ROBOT("robot"), CAT("cat"), CHARACTER("character"), PICTURE("picture") }
enum class FaceColor(val key: String) { NEON("neon"), THEME("theme"), ICE("ice"), TERMINAL("terminal") }

/** The order of the fields is the order in the text. */
@Serializable
private class SyncedFace(val face: String, val color: String, val small: Boolean, val size: Int)

/** [switches] holds only what differs from the default, so a default can still change for everyone else. */
@Immutable
@Serializable
data class FoldSettings(
    val switches: Map<String, Boolean> = emptyMap(),
    /** The part of the width that the chat keeps beside a second chat or the panel. */
    val share: Float = 0.5f,
    /** How far the phone has to be closed, in percent, until it counts as bent. 0 is flat, 100 is shut. */
    val bend: Int = 20,
    /** How tall the small face in text chats is, in dp. */
    @SerialName("text_face_size") val textFaceSize: Int = 32,
    @SerialName("face") val faceKey: String = FaceKind.EYES.key,
    @SerialName("face_color") val faceColorKey: String = FaceColor.NEON.key,
    /** When the own picture was chosen. 0 if there is none. */
    @SerialName("face_picture") val facePicture: Long = 0,
    /** The imported character that was chosen. 0 if there is none. */
    @SerialName("face_character") val faceCharacter: Long = 0,
    /** Names that the user gave to imported characters. The others keep the name from their file. */
    @SerialName("character_names") val characterNames: Map<Long, String> = emptyMap(),
) {
    fun on(feature: FoldFeature): Boolean = switches[feature.key] ?: feature.default

    /** A newer version may know more of them. */
    val face: FaceKind get() = FaceKind.entries.firstOrNull { it.key == faceKey } ?: FaceKind.EYES
    val faceColor: FaceColor get() = FaceColor.entries.firstOrNull { it.key == faceColorKey } ?: FaceColor.NEON

    fun with(feature: FoldFeature, on: Boolean): FoldSettings =
        copy(switches = if (on == feature.default) switches - feature.key else switches + (feature.key to on))

    /**
     * The face as the one text that the NOIR server writes for it, too. Null for the usual face. The files of an
     * own picture and of a character are synced by NoirFaceFiles.
     */
    internal fun faceText(): String? =
        Json.encodeToString(SyncedFace(face.key, faceColor.key, on(FoldFeature.TEXT_FACE), checked().textFaceSize)).takeIf { it != USUAL_FACE }

    /** With the face in [text]. Null is the usual face. What this version does not know stays as it is. */
    internal fun withFace(text: String?): FoldSettings {
        val new = runCatching { SYNCED.decodeFromString<SyncedFace>(text ?: USUAL_FACE) }.getOrNull() ?: return this
        return copy(
            faceKey = new.face.takeIf { key -> FaceKind.entries.any { it.key == key } } ?: faceKey,
            faceColorKey = new.color.takeIf { key -> FaceColor.entries.any { it.key == key } } ?: faceColorKey,
            textFaceSize = new.size,
        ).with(FoldFeature.TEXT_FACE, new.small).checked()
    }

    /** An imported file may contain anything. */
    fun checked(): FoldSettings = copy(
        share = if (share.isNaN()) 0.5f else share.coerceIn(SHARES),
        bend = bend.coerceIn(BENDS),
        textFaceSize = textFaceSize.coerceIn(TEXT_FACES),
    )

    companion object {
        val SHARES = 0.3f..0.7f
        val BENDS = 10..50
        val TEXT_FACES = 24..96
        private val SYNCED = Json { ignoreUnknownKeys = true }
        private val USUAL_FACE = Json.encodeToString(SyncedFace("eyes", "neon", true, 32))
    }
}

internal val FOLD_SETTINGS = stringPreferencesKey("fold_settings")

class FoldSettingsStore(private val store: DataStore<Preferences>) {
    val settings: Flow<FoldSettings> = store.data.map { read(it) }

    suspend fun change(change: (FoldSettings) -> FoldSettings) {
        store.edit { it[FOLD_SETTINGS] = json.encodeToString(change(read(it)).checked()) }
    }

    private fun read(stored: Preferences): FoldSettings =
        stored[FOLD_SETTINGS]?.let { runCatching { json.decodeFromString<FoldSettings>(it).checked() }.getOrNull() } ?: FoldSettings()

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
