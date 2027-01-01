package com.newoether.agora.ui.fold

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `character.json` in a character file. It says where the parts of the painted picture are, so that they can move.
 * All numbers are places on a square of 1024 with the origin at the top left. A point is `[x, y]`, a spot is
 * `[x, y, reach]`, rows are `[from, to]`, and a box is `[x, y, width, height]`. Only [format], [name] and [body] are needed.
 */
@Serializable
internal data class CharacterRig(
    val format: Int,
    val name: String,
    /** Box in which `body` lies. */
    val body: List<Float>,
    /** Spot that is shown when the face is small. */
    val close: List<Float> = listOf(512f, 512f, 484f),
    val neck: NeckRig? = null,
    val ears: List<List<Float>> = emptyList(),
    val eyes: List<EyeRig> = emptyList(),
    val brows: BrowRig? = null,
    val mouth: MouthRig? = null,
    /** Spots that blush. */
    val cheeks: List<List<Float>> = emptyList(),
    /** Where a tear starts. */
    val tear: List<Float>? = null,
    /** Rows that rise while breathing: they start, are full, begin to end, and end. */
    val chest: List<Float>? = null,
    val friend: FriendRig? = null,
)

/** The head turns around [pivot]. It moves fully above the first of [rows] and not at all below the second. */
@Serializable
internal data class NeckRig(val pivot: List<Float>, val rows: List<Float>)

/** [lens] is what the lid may cover. The edges of the eye go from [start] to [end], bent towards the rows [top] and [bottom]. */
@Serializable
internal data class EyeRig(
    val lens: List<List<Float>>, val start: List<Float>, val end: List<Float>, val top: Float, val bottom: Float,
    /** On the right side of the picture. This one winks. */
    val right: Boolean = false,
    /** From top to bottom. */
    val lid: List<String>, val line: String, val lash: String,
)

/** Spots of the brows. Nothing below [rows] moves with them. [arch] is the one that goes up when the character doubts. */
@Serializable
internal data class BrowRig(val inner: List<List<Float>>, val outer: List<List<Float>>, val rows: List<Float>, val arch: List<Float>? = null)

/** [lips] is the line between the lips, from the left to the right. [at] is its middle and [half] half its width. */
@Serializable
internal data class MouthRig(
    val at: List<Float>, val half: Float, val lips: List<List<Float>>, val chin: List<Float>,
    /** A tooth that stays visible while the mouth is open. */
    val fang: List<List<Float>> = emptyList(),
    val line: String = "#0C1A0E", val inside: String = "#3B0D1C", val tongue: String = "#A8405A", val tooth: String = "#F6DDF0",
)

/** A small second figure that sits on the shoulder. It has a picture and a life of its own, see [FriendAct]. */
@Serializable
internal data class FriendRig(
    /** Box in which `friend` lies. */
    val body: List<Float>,
    /** It leans around the first point and turns the head around the second. */
    val hip: List<Float>, val neck: List<Float>,
    val hipRows: List<Float>, val neckRows: List<Float>, val feetRows: List<Float>,
    val ears: List<List<Float>> = emptyList(),
    val eyes: List<List<List<Float>>> = emptyList(),
    val lid: String = "#7D8150", val lash: String = "#2A0A28",
    val mouth: List<Float>? = null,
    /** Where the lines on something to read begin, how far apart they are, and how long. */
    val page: List<Float>? = null,
    /** How high it jumps to get behind the shoulder, and how deep it hides there. */
    val jump: Float = 145f, val hidden: Float = 50f,
)

/** A character that was read and checked. [reduced] if its pictures were read in a quarter of their size, which is enough for a small face. */
internal class FaceCharacter(val rig: CharacterRig, val body: Bitmap, val back: ImageBitmap?, val friend: Bitmap?, val reduced: Boolean = false) {
    val name: String = characterName(rig.name)
}

/** One short line, or empty. */
internal fun characterName(text: String): String = text.filterNot(Char::isISOControl).trim().take(24).trim()

internal fun List<Float>.at() = Offset(this[0], this[1])
internal fun List<Float>.box() = Rect(this[0], this[1], this[0] + this[2], this[1] + this[3])
internal fun String.color() = Color(0xFF000000 or removePrefix("#").toLong(16))

/** Reads character files. They can come from anywhere, so nothing in them is trusted. */
internal object CharacterFile {
    private const val FORMAT = 1
    private const val LARGEST_FILE = 24 * 1024 * 1024
    private const val LARGEST_PART = 8 * 1024 * 1024
    private const val LARGEST_RIG = 64 * 1024
    private const val LARGEST_SIDE = 2048
    private const val MOST_ENTRIES = 32
    private const val MOST_POINTS = 64
    private val places = -1024f..2048f
    private val hex = Regex("#[0-9A-Fa-f]{6}")
    private val json = Json { ignoreUnknownKeys = true }

    /** What was read last. The same face is often on the screen many times. */
    @Volatile private var last: Pair<Long, FaceCharacter?>? = null

    /** They stay on this phone, like the own picture. Only the chosen one goes to the own NOIR server, see NoirFaceFiles. The name of a file is the moment when it was imported. */
    private fun folder(context: Context) = File(context.filesDir, "characters")
    internal fun of(context: Context, id: Long) = File(folder(context), "$id.noirface")

    /** All of them for a list, the oldest first, with small pictures. */
    suspend fun all(context: Context): List<Pair<Long, FaceCharacter>> = withContext(Dispatchers.IO) {
        folder(context).list().orEmpty().mapNotNull { it.removeSuffix(".noirface").toLongOrNull() }.sorted()
            .mapNotNull { id -> read(of(context, id), reduced = true)?.let { id to it } }
    }

    suspend fun delete(context: Context, id: Long) = withContext(Dispatchers.IO) {
        if (last?.first == id) last = null
        of(context, id).delete()
    }

    /** Keeps the character in [source] if it can be shown. Null if not. */
    suspend fun save(context: Context, source: Uri): Long? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(source)?.use { it.upTo(LARGEST_FILE) }?.let { keep(context, it) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** The number of the one in [bytes]. One that is here already is not kept twice. Null if it cannot be shown. */
    suspend fun keep(context: Context, bytes: ByteArray): Long? = withContext(Dispatchers.IO) {
        folder(context).mkdirs()
        val next = File(folder(context), "next.tmp")
        try {
            folder(context).listFiles().orEmpty().firstOrNull { it.length() == bytes.size.toLong() && it.extension == "noirface" && it.readBytes().contentEquals(bytes) }
                ?.name?.removeSuffix(".noirface")?.toLongOrNull()?.let { return@withContext it }
            next.writeBytes(bytes)
            if (read(next) == null) return@withContext null
            var id = System.currentTimeMillis()
            while (of(context, id).exists()) id++
            if (next.renameTo(of(context, id))) id else null
        } catch (_: IOException) {
            null
        } finally {
            next.delete()
        }
    }

    fun loaded(id: Long): Pair<Long, FaceCharacter?>? = last?.takeIf { it.first == id }

    suspend fun load(context: Context, id: Long): Pair<Long, FaceCharacter?> = loaded(id) ?: withContext(Dispatchers.IO) {
        (id to if (id == 0L) null else read(of(context, id))).also { last = it }
    }

    /** Null if [file] is damaged, too large, from a newer version, or something else. */
    fun read(file: File, reduced: Boolean = false): FaceCharacter? = try {
        val parts = HashMap<String, ByteArray>()
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            for (count in 0..MOST_ENTRIES) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                when {
                    name == "character.json" -> parts["rig"] = zip.upTo(LARGEST_RIG) ?: return null
                    name.substringAfterLast('.') in setOf("webp", "png") && name.substringBeforeLast('.') in setOf("body", "back", "friend") ->
                        parts[name.substringBeforeLast('.')] = zip.upTo(LARGEST_PART) ?: return null
                }
            }
        }
        val rig = json.decodeFromString<CharacterRig>(parts["rig"]?.decodeToString().orEmpty())
        check(rig)
        val friend = if (rig.friend == null) null else picture(parts["friend"], reduced)
        FaceCharacter(rig, picture(parts["body"], reduced), parts["back"]?.let { picture(it, reduced).asImageBitmap() }, friend, reduced)
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun InputStream.upTo(limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val piece = ByteArray(16 * 1024)
        while (true) {
            val count = read(piece)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > limit) return null
            out.write(piece, 0, count)
        }
    }

    private fun picture(bytes: ByteArray?, reduced: Boolean): Bitmap {
        requireNotNull(bytes)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        require(size.outWidth in 16..LARGEST_SIDE && size.outHeight in 16..LARGEST_SIDE)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = if (reduced) 4 else 1 }))
    }

    private fun check(rig: CharacterRig) {
        require(rig.format == FORMAT && characterName(rig.name).isNotEmpty())
        box(rig.body)
        spots(listOf(rig.close) + rig.ears + rig.cheeks)
        rig.neck?.let { points(listOf(it.pivot)); rows(it.rows) }
        require(rig.eyes.size <= 4)
        rig.eyes.forEach { eye ->
            points(eye.lens + listOf(eye.start, eye.end, listOf(eye.top, eye.bottom)))
            require(eye.lens.size >= 3 && eye.lid.size == 3)
            colors(eye.lid + eye.line + eye.lash)
        }
        rig.brows?.let { spots(it.inner + it.outer + listOfNotNull(it.arch)); rows(it.rows) }
        rig.mouth?.let {
            points(it.lips + listOf(it.at) + it.fang)
            spots(listOf(it.chin))
            require(it.half in 4f..512f && it.lips.size >= 3 && (it.fang.isEmpty() || it.fang.size >= 3))
            colors(listOf(it.line, it.inside, it.tongue, it.tooth))
        }
        points(listOfNotNull(rig.tear))
        rig.chest?.let { rows(it, 4) }
        rig.friend?.let { friend ->
            box(friend.body)
            points(listOf(friend.hip, friend.neck) + listOfNotNull(friend.mouth))
            listOf(friend.hipRows, friend.neckRows, friend.feetRows).forEach(::rows)
            spots(friend.ears)
            require(friend.eyes.size <= 4 && friend.eyes.all { it.size >= 3 } && friend.page.let { it == null || it.size == 4 })
            friend.eyes.forEach(::points)
            numbers(friend.page.orEmpty() + friend.jump + friend.hidden)
            colors(listOf(friend.lid, friend.lash))
        }
    }

    private fun numbers(all: List<Float>) = require(all.all { it in places })
    private fun points(all: List<List<Float>>, size: Int = 2) {
        require(all.size <= MOST_POINTS && all.all { it.size == size })
        all.forEach(::numbers)
    }
    private fun spots(all: List<List<Float>>) { points(all, 3); require(all.size <= 8 && all.all { it[2] >= 1f }) }
    private fun box(all: List<Float>) { points(listOf(all), 4); require(all[2] >= 1f && all[3] >= 1f) }
    private fun rows(all: List<Float>) = rows(all, 2)
    private fun rows(all: List<Float>, size: Int) { points(listOf(all), size); require(all.zipWithNext().all { (a, b) -> b - a >= 1f }) }
    private fun colors(all: List<String>) = require(all.all(hex::matches))
}

/** Null until it was read. The second part is null if there is none, or if it cannot be shown. */
@Composable
internal fun rememberCharacter(id: Long): State<Pair<Long, FaceCharacter?>?> {
    val context = LocalContext.current.applicationContext
    return produceState(CharacterFile.loaded(id), id) { value = CharacterFile.load(context, id) }
}
