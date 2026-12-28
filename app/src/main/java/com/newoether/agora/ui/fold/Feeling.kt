package com.newoether.agora.ui.fold

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** How a face is bent, mostly from -1 to 1. The part after [tear] is for the friend on the shoulder, see [FriendRig]. */
internal data class Expression(
    val smile: Float = 0f,
    /** Stern if positive, worried if negative. */
    val brow: Float = 0f,
    val raised: Float = 0f,
    /** One brow only. */
    val arch: Float = 0f,
    /** In degrees. */
    val tilt: Float = 0f,
    /** How far the eyes are open, compared to usual. */
    val eyes: Float = 1f,
    val wink: Float = 0f,
    val blush: Float = 0f,
    val tear: Float = 0f,
    val hop: Float = 0f,
    val shake: Float = 0f,
    val nod: Float = 0f,
    val hide: Float = 0f,
    val lean: Float = 0f,
    val sleep: Float = 0f,
    /** He jumps behind her and looks out over the shoulder. */
    val behind: Float = 0f,
    /** See [glitch]. */
    val glitch: Float = 0f,
) {
    /** On the way to [other]. */
    fun toward(other: Expression, part: Float): Expression {
        fun mix(from: Float, to: Float) = from + (to - from) * part
        return Expression(
            mix(smile, other.smile), mix(brow, other.brow), mix(raised, other.raised), mix(arch, other.arch), mix(tilt, other.tilt),
            mix(eyes, other.eyes), mix(wink, other.wink), mix(blush, other.blush), mix(tear, other.tear), mix(hop, other.hop),
            mix(shake, other.shake), mix(nod, other.nod), mix(hide, other.hide), mix(lean, other.lean), mix(sleep, other.sleep),
            mix(behind, other.behind), mix(glitch, other.glitch),
        )
    }
}

/** A sign that floats beside the face, like in a comic. */
internal enum class FaceSign { HEARTS, SPARKS, CONFETTI, NOTES, IDEA, QUESTION, EXCLAIM, SWEAT, ANGER, SLEEP, DOTS }

/** How the AI feels. The names are what it can choose from; [signs] are emojis that say the same. */
internal enum class Feeling(val expression: Expression, val sign: FaceSign? = null, private val signs: String = "") {
    CALM(Expression()),
    HAPPY(Expression(smile = 1f, raised = 0.3f, hop = 0.4f), signs = "😀😃😄😊🙂👍☺"),
    AMUSED(Expression(smile = 1f, raised = 0.5f, tilt = 5f, eyes = 0.35f, hop = 0.5f, shake = 0.3f), signs = "😂🤣😆😅😹"),
    EXCITED(Expression(smile = 1f, raised = 0.8f, hop = 1f), FaceSign.SPARKS, "🤩✨😁🙌"),
    CELEBRATING(Expression(smile = 1f, raised = 0.6f, tilt = -4f, hop = 1f, shake = 0.4f), FaceSign.CONFETTI, "🎉🥳🎊🏆"),
    PROUD(Expression(smile = 0.8f, brow = 0.3f, tilt = -5f, eyes = 0.8f, nod = 0.5f), FaceSign.SPARKS, "💪🚀🏅"),
    CONFIDENT(Expression(smile = 0.7f, brow = 0.5f, arch = 0.7f, tilt = -3f, eyes = 0.75f, nod = 0.4f), signs = "😎😏"),
    LOVING(Expression(smile = 1f, raised = 0.2f, tilt = 6f, eyes = 0.75f, blush = 1f, lean = -0.7f), FaceSign.HEARTS, "❤💜💙💚😍🥰😘💕"),
    GRATEFUL(Expression(smile = 0.8f, brow = -0.4f, tilt = 4f, eyes = 0.1f, blush = 0.5f, nod = 0.6f), signs = "🙏🤗"),
    PLAYFUL(Expression(smile = 1f, raised = 0.3f, tilt = 6f, wink = 1f, hop = 0.5f, lean = 0.6f), signs = "😉😜😝😋😛"),
    MISCHIEVOUS(Expression(smile = 1f, brow = 0.9f, tilt = 5f, eyes = 0.7f, lean = -0.8f, nod = 0.3f), signs = "😈👿"),
    MUSICAL(Expression(smile = 0.8f, tilt = 6f, eyes = 0.15f, hop = 0.4f, shake = 0.6f), FaceSign.NOTES, "🎵🎶🎧💃🕺"),
    HOPEFUL(Expression(smile = 0.6f, brow = -0.5f, raised = 0.6f, lean = 0.3f), FaceSign.SPARKS, "🤞🌈"),
    RELIEVED(Expression(smile = 0.6f, brow = -0.4f, eyes = 0.1f, nod = 0.2f), signs = "😌😮‍💨"),
    CURIOUS(Expression(smile = 0.2f, raised = 0.5f, arch = 0.4f, tilt = 7f, lean = 0.9f), FaceSign.QUESTION, "🧐👀🔍"),
    THOUGHTFUL(Expression(brow = 0.2f, arch = 0.8f, tilt = 5f, eyes = 0.65f, nod = 0.2f), FaceSign.DOTS, "🤔💭"),
    INSPIRED(Expression(smile = 0.8f, raised = 0.9f, hop = 0.7f), FaceSign.IDEA, "💡"),
    FOCUSED(Expression(smile = -0.1f, brow = 0.7f, eyes = 0.7f, nod = 0.3f), signs = "🎯🤓⚙"),
    DETERMINED(Expression(smile = 0.3f, brow = 1f, nod = 0.8f), signs = "🔥✊"),
    CONFUSED(Expression(smile = -0.3f, brow = -0.3f, arch = 1f, tilt = 7f, lean = -0.9f), FaceSign.QUESTION, "😕🤷❓😵"),
    SKEPTICAL(Expression(smile = -0.3f, brow = 0.4f, arch = 1f, tilt = -4f, eyes = 0.6f, lean = 0.5f), signs = "🤨🙄"),
    SURPRISED(Expression(raised = 1f, hop = 0.5f), FaceSign.EXCLAIM, "😮😲😯❗"),
    SHOCKED(Expression(smile = -0.6f, brow = -0.6f, raised = 1f, hide = 0.6f, glitch = 0.7f), FaceSign.EXCLAIM, "🤯😳🫨"),
    SHY(Expression(smile = 0.4f, brow = -0.6f, tilt = 7f, eyes = 0.65f, blush = 1f, hide = 0.3f), signs = "🥺👉👈"),
    EMBARRASSED(Expression(smile = -0.2f, brow = -0.8f, tilt = 4f, eyes = 0.5f, blush = 1f, hide = 0.5f), FaceSign.SWEAT, "🙈🤦🫣"),
    SYMPATHETIC(Expression(smile = 0.1f, brow = -1f, tilt = 6f, eyes = 0.8f, lean = -0.5f), signs = "🫂💛"),
    NERVOUS(Expression(smile = -0.5f, brow = -0.7f, raised = 0.2f, shake = 0.5f, hide = 0.3f), FaceSign.SWEAT, "😬😓"),
    WORRIED(Expression(smile = -0.6f, brow = -0.8f, tilt = 2f, lean = -0.4f), FaceSign.SWEAT, "😟😰⚠🙁"),
    SCARED(Expression(smile = -0.8f, brow = -1f, raised = 0.5f, shake = 0.8f, behind = 1f, glitch = 0.5f), FaceSign.EXCLAIM, "😱😨👻"),
    SAD(Expression(smile = -1f, brow = -1f, tilt = 5f, eyes = 0.75f, tear = 1f, nod = 0.2f, lean = -0.6f), signs = "😢😭💔😿"),
    DISAPPOINTED(Expression(smile = -0.8f, brow = -0.6f, tilt = 4f, eyes = 0.6f, shake = 0.3f), signs = "😞😔☹"),
    TIRED(Expression(smile = -0.2f, brow = -0.3f, tilt = 6f, eyes = 0.3f, sleep = 1f), FaceSign.SLEEP, "😴🥱😪💤"),
    BORED(Expression(smile = -0.3f, tilt = 7f, eyes = 0.5f, sleep = 0.6f), FaceSign.DOTS, "😑😐😒"),
    ANNOYED(Expression(smile = -0.7f, brow = 0.8f, eyes = 0.8f, shake = 0.6f, glitch = 0.5f), FaceSign.ANGER, "😤😠"),
    ANGRY(Expression(smile = -1f, brow = 1f, tilt = -2f, shake = 0.3f, behind = 1f, glitch = 1f), FaceSign.ANGER, "😡🤬"),
    ;

    companion object {
        fun of(name: String): Feeling? = entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

        /** What models write although it is not on their list. */
        private val others: Map<String, Feeling> = listOf(
            "cheerful joyful joyous glad pleased delighted smiling smiles smile grinning grins upbeat friendly" to HAPPY,
            "laughing laughs giggling giggles chuckling chuckles" to AMUSED,
            "enthusiastic thrilled eager" to EXCITED,
            "warm affectionate tender caring" to LOVING,
            "thankful" to GRATEFUL,
            "teasing cheeky winking winks silly" to PLAYFUL,
            "smug smirking smirks sly" to MISCHIEVOUS,
            "satisfied accomplished" to PROUD,
            "optimistic encouraging" to HOPEFUL,
            "intrigued fascinated" to CURIOUS,
            "pensive contemplative reflective thinking considering" to THOUGHTFUL,
            "concentrated serious attentive" to FOCUSED,
            "puzzled perplexed" to CONFUSED,
            "doubtful suspicious sceptical" to SKEPTICAL,
            "amazed astonished impressed" to SURPRISED,
            "apologetic sheepish" to EMBARRASSED,
            "empathetic compassionate supportive understanding gentle" to SYMPATHETIC,
            "anxious uneasy" to NERVOUS,
            "concerned" to WORRIED,
            "afraid frightened" to SCARED,
            "heartbroken" to SAD,
            "sleepy exhausted" to TIRED,
            "frustrated irritated" to ANNOYED,
            "neutral relaxed peaceful serene" to CALM,
        ).flatMap { (words, feeling) -> words.split(' ').map { it to feeling } }.toMap()

        /** Every word that [meant] understands. */
        val names: List<String> = entries.map { it.name.lowercase() } + others.keys

        fun meant(word: String): Feeling? = of(word) ?: others[word.trim().lowercase()]

        private val emojis: List<Pair<String, Feeling>> = entries.flatMap { feeling ->
            feeling.signs.codePoints().toArray().filter { it != 0x200D && it != 0xFE0F }.map { String(Character.toChars(it)) to feeling }
        }

        /** For answers without an emoji. Only words that hardly ever mean something else. */
        private val words: List<Pair<Regex, Feeling>> = listOf(
            "congratulations|congrats|glückwunsch|felicidades|félicitations|parabéns" to CELEBRATING,
            "great news|awesome|glad to|gute nachricht|buenas noticias|bonne nouvelle|boa notícia" to HAPPY,
            "haha+|hehe+|lol|lmao" to AMUSED,
            "thank you|thanks|danke|gracias|merci|obrigad[oa]" to GRATEFUL,
            "you're welcome|gern geschehen|de nada|de rien" to HAPPY,
            "wow|whoa" to SURPRISED,
            "i have an idea|ich habe eine idee|tengo una idea|j'ai une idée|tenho uma ideia" to INSPIRED,
            "hmm+|let me think|let me check|let me look" to THOUGHTFUL,
            "interesting|interessant|interesante|intéressant|interessante" to CURIOUS,
            "i'm not sure|i am not sure|ich bin nicht sicher|no estoy segur[oa]|je ne suis pas sûre?" to CONFUSED,
            "i'm sorry to hear|tut mir leid, das zu hören|lamento escuchar" to SYMPATHETIC,
            "my mistake|i was wrong|i apologize|mein fehler|mi error|mon erreur|meu erro" to EMBARRASSED,
            "unfortunately|leider|lamentablemente|malheureusement|infelizmente" to DISAPPOINTED,
            "be careful|warning|vorsicht|cuidado|attention" to WORRIED,
        ).map { (words, feeling) -> Regex("(?<![\\p{L}])(?:$words)(?![\\p{L}])", RegexOption.IGNORE_CASE) to feeling }

        /** The last emoji decides, else the last telling word. A feeling fades when a lot has been written since. */
        fun shownIn(text: String): Feeling? {
            val now = text.takeLast(FADES_AFTER).replace('’', '\'')
            return emojis.map { (emoji, feeling) -> now.lastIndexOf(emoji) to feeling }.filter { it.first >= 0 }.maxByOrNull { it.first }?.second
                ?: words.mapNotNull { (word, feeling) -> word.findAll(now).lastOrNull()?.let { it.range.first to feeling } }.maxByOrNull { it.first }?.second
        }

        private const val FADES_AFTER = 1_200
    }
}

private val PINK = Color(0xFFFF4D8D)
private val GOLD = Color(0xFFFFD54A)
private val WATER = Color(0xFF7FD8FF)

/** Draws [sign] at the upper right of a face that is [side] wide. */
internal fun DrawScope.sign(sign: FaceSign, time: Float, side: Float, colors: FaceColors, size: Float = 1f) {
    // Pieces that fly all over the face get smaller where they are, the others grow from their middle.
    val unit = side * 0.09f * size.coerceAtLeast(0.01f)
    val at = Offset(center.x + side * 0.33f, center.y - side * 0.31f)
    val beat = sin(time * 12f * PI.toFloat())
    fun word(text: String, where: Offset, high: Float, color: Color, turn: Float = 0f) = drawIntoCanvas {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb(); textSize = high; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
            setShadowLayer((high * 0.25f).coerceAtLeast(0.1f), 0f, 0f, color.copy(alpha = 0.7f).toArgb())
        }
        it.nativeCanvas.save()
        it.nativeCanvas.rotate(turn, where.x, where.y)
        it.nativeCanvas.drawText(text, where.x, where.y + high * 0.35f, paint)
        it.nativeCanvas.restore()
    }

    /** [count] things that rise one after the other and fade. */
    fun rising(count: Int, rounds: Int, draw: (Int, Offset, Float) -> Unit) = repeat(count) { i ->
        val way = (time * rounds + i / count.toFloat()) % 1f
        draw(i, at + Offset(sin(way * 6f + i * 2f) * unit * 0.6f, unit * (1.6f - 2.6f * way)), sin(way * PI.toFloat()))
    }
    when (sign) {
        FaceSign.HEARTS -> rising(3, 3) { i, where, shown -> heart(where, unit * (0.7f + 0.2f * i), PINK.copy(alpha = shown)) }
        FaceSign.NOTES -> rising(3, 3) { i, where, shown -> word(if (i % 2 == 0) "♪" else "♫", where, unit * 1.7f, colors.left.copy(alpha = shown), 12f * beat) }
        FaceSign.SLEEP -> rising(3, 2) { i, where, shown -> word("Z", where + Offset(unit * 0.5f * i, 0f), unit * (0.9f + 0.45f * i), colors.left.copy(alpha = shown), -10f) }
        FaceSign.SPARKS -> for ((i, spot) in listOf(Offset(0f, 0f), Offset(1.3f, 1.4f), Offset(-1.5f, -0.9f)).withIndex()) {
            val bright = abs(sin(time * 6f * PI.toFloat() + i * 1.1f))
            spark(at + spot * unit, unit * (0.35f + 0.75f * bright), GOLD.copy(alpha = 0.35f + 0.65f * bright))
        }
        FaceSign.CONFETTI -> repeat(22) { i ->
            val way = (time * 3 + i * 0.137f) % 1f
            val x = center.x + side * (((i * 0.618f) % 1f) - 0.5f) * 0.86f + sin(way * 8f + i) * unit * 0.4f
            drawRect(listOf(PINK, GOLD, colors.left, colors.main)[i % 4].copy(alpha = sin(way * PI.toFloat())),
                Offset(x, center.y - side * 0.48f + side * 0.8f * way), Size(unit * 0.32f, unit * (0.12f + 0.3f * abs(sin(way * 14f + i)))))
        }
        FaceSign.QUESTION -> word("?", at + Offset(0f, beat * unit * 0.12f), unit * 2.4f, colors.left, 12f + 6f * beat)
        FaceSign.EXCLAIM -> word("!", at + Offset(0f, -abs(beat) * unit * 0.2f), unit * 2.6f, GOLD, 10f)
        FaceSign.DOTS -> repeat(3) { i ->
            val lift = sin(time * 12f * PI.toFloat() - i * 0.9f).coerceAtLeast(0f)
            drawCircle(colors.left, unit * 0.26f, at + Offset((i - 1) * unit * 0.85f, -lift * unit * 0.5f))
        }
        FaceSign.IDEA -> {
            drawCircle(GOLD.copy(alpha = 0.2f + 0.1f * beat), unit * 1.5f, at)
            drawCircle(GOLD, unit * 0.75f, at)
            drawRoundRect(Color(0xFFB9C0CC), at + Offset(-unit * 0.35f, unit * 0.65f), Size(unit * 0.7f, unit * 0.45f), androidx.compose.ui.geometry.CornerRadius(unit * 0.12f))
            for (i in 0..4) ray(at, (-180f + i * 45f) * PI.toFloat() / 180f, unit * 1.1f, unit * (1.45f + 0.15f * beat), GOLD, unit * 0.14f)
        }
        FaceSign.SWEAT -> {
            val way = time * 3 % 1f
            drop(at + Offset(-unit * 0.6f, unit * (0.4f + 1.4f * way)), unit * 0.75f, WATER.copy(alpha = 1f - way * way))
        }
        FaceSign.ANGER -> {
            val mark = unit * (1f + 0.12f * beat)
            for (i in 0..3) {
                val turn = i * PI.toFloat() / 2
                fun spot(x: Float, y: Float) = at + Offset(x * cos(turn) - y * sin(turn), x * sin(turn) + y * cos(turn)) * mark
                val path = Path().apply { spot(0.25f, 0.95f).let { moveTo(it.x, it.y) }; val c = spot(0.3f, 0.3f); val e = spot(0.95f, 0.25f); quadraticTo(c.x, c.y, e.x, e.y) }
                drawPath(path, Color(0xFFFF3B3B), style = Stroke(mark * 0.24f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private fun DrawScope.ray(from: Offset, turn: Float, start: Float, end: Float, color: Color, width: Float) =
    drawLine(color, from + Offset(cos(turn), sin(turn)) * start, from + Offset(cos(turn), sin(turn)) * end, width, StrokeCap.Round)

private fun DrawScope.heart(at: Offset, size: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y + size * 0.8f)
    cubicTo(at.x - size * 1.5f, at.y - size * 0.2f, at.x - size * 0.6f, at.y - size, at.x, at.y - size * 0.3f)
    cubicTo(at.x + size * 0.6f, at.y - size, at.x + size * 1.5f, at.y - size * 0.2f, at.x, at.y + size * 0.8f)
    close()
}, color)

private fun DrawScope.spark(at: Offset, size: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y - size)
    quadraticTo(at.x, at.y, at.x + size, at.y)
    quadraticTo(at.x, at.y, at.x, at.y + size)
    quadraticTo(at.x, at.y, at.x - size, at.y)
    quadraticTo(at.x, at.y, at.x, at.y - size)
    close()
}, color)

internal fun DrawScope.drop(at: Offset, size: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y - size)
    cubicTo(at.x + size * 0.2f, at.y - size * 0.4f, at.x + size * 0.6f, at.y, at.x + size * 0.6f, at.y + size * 0.3f)
    cubicTo(at.x + size * 0.6f, at.y + size * 1.05f, at.x - size * 0.6f, at.y + size * 1.05f, at.x - size * 0.6f, at.y + size * 0.3f)
    cubicTo(at.x - size * 0.6f, at.y, at.x - size * 0.2f, at.y - size * 0.4f, at.x, at.y - size)
    close()
}, color)

internal val TEAR = WATER
internal val BLUSH = PINK
