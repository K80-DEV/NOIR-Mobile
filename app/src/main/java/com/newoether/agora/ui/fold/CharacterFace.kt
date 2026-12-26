package com.newoether.agora.ui.fold

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

private const val PICTURE = 1024
private const val CELLS = 64
private const val FRIEND_CELLS = 24

/**
 * Moves the painted pictures of a [FaceCharacter] like a puppet: the picture lies on a net, and the net is pulled where
 * the head, the ears, the brows and the mouth are. The picture behind it stays still. All numbers are places on a
 * square of [PICTURE]. The friend on the shoulder is a picture of its own on top.
 */
internal class CharacterPuppet(private val character: FaceCharacter) {
    private val rig = character.rig
    private val body = rig.body.box()
    private val close = Rect(rig.close.at(), rig.close[2])
    /** Shrinking it well once is better than leaving out most of its points in every frame. */
    private val small by lazy { if (character.reduced) character.body else smaller(smaller(character.body)) }
    private val smallFriend by lazy { character.friend?.let { if (character.reduced) it else smaller(smaller(it)) } }
    private val net = FloatArray((CELLS + 1) * (CELLS + 1) * 2)
    private val friendNet = FloatArray((FRIEND_CELLS + 1) * (FRIEND_CELLS + 1) * 2)
    /** Rounds of the clock since this face is there. The friend does something else in every one. */
    private var round = 0
    private var lastTime = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** [close] shows the head only, for a small face. */
    fun draw(scope: DrawScope, look: FaceLook, time: Float, close: Boolean) = with(scope) {
        if (time < lastTime) round++
        lastTime = time
        val pose = Pose(rig, look, time, round)
        fill(net, CELLS, body, pose::move)
        rig.friend?.let { fill(friendNet, FRIEND_CELLS, it.body.box(), pose::friend) }
        val shown = if (close) this@CharacterPuppet.close else Rect(Offset(512f, 512f), 484f)
        val scale = minOf(size.width, size.height) / shown.width
        withTransform({
            translate(center.x, center.y)
            scale(scale, scale, Offset.Zero)
            translate(-shown.center.x, -shown.center.y)
        }) {
            clipPath(Path().apply { addOval(shown) }) {
                character.back?.let { drawImage(it, dstSize = IntSize(PICTURE, PICTURE), filterQuality = FilterQuality.Medium) }
                if (pose.friendBehind) friend(pose, time, close)
                drawIntoCanvas { it.nativeCanvas.drawBitmapMesh(if (close) small else character.body, CELLS, CELLS, net, 0, null, 0, paint) }
                rig.eyes.forEach { eye(pose, it) }
                mouth(pose)
                tears(pose, time)
                if (!pose.friendBehind) friend(pose, time, close)
            }
        }
    }

    private fun fill(net: FloatArray, cells: Int, box: Rect, move: (Float, Float) -> Offset) {
        var i = 0
        for (row in 0..cells) for (column in 0..cells) {
            val at = move(box.left + box.width * column / cells, box.top + box.height * row / cells)
            net[i++] = at.x
            net[i++] = at.y
        }
    }

    private fun smaller(picture: Bitmap) = Bitmap.createScaledBitmap(picture, (picture.width / 2).coerceAtLeast(1), (picture.height / 2).coerceAtLeast(1), true)

    /** The lid comes down behind the glasses. */
    private fun DrawScope.eye(pose: Pose, eye: EyeRig) {
        val shut = if (eye.right) maxOf(pose.shut, pose.wink) else pose.shut
        if (shut < 0.04f) return
        val (from, to) = eye.start.at() to eye.end.at()
        val (top, bottom) = eye.top to eye.bottom
        val (dark, plain, light) = eye.lid.map(String::color)
        val lash = eye.lash.color()
        val middle = (from.x + to.x) / 2
        fun edge(control: Float) = curve(from, Offset(middle, control), to).map { pose.move(it.x, it.y) }
        // A closed eye rests a little above its lower edge.
        val edge = edge(top + (bottom - top) * shut * 0.86f)
        val crease = edge(top + (bottom - top) * (0.05f + 0.12f * shut))
        val out = if (eye.right) edge.lastIndex else 0
        val away = if (eye.right) 1f else -1f
        clipPath(outline(eye.lens.map { pose.move(it[0], it[1]) })) {
            // Nothing of the eye may show below a lid that is shut.
            val covered = ((shut - 0.7f) / 0.25f).coerceIn(0f, 1f)
            if (covered > 0f) drawPath(outline(edge + edge(bottom + 14f).reversed()), light.copy(alpha = covered))
            val lid = outline(edge(top - 34f) + edge.reversed())
            val low = edge.maxOf { it.y }
            val paint = Brush.verticalGradient(listOf(dark, plain, light), low - 62f, low)
            drawPath(lid, paint)
            drawPath(lid, paint, style = Stroke(5f, join = StrokeJoin.Round))
            drawPath(line(crease.subList(2, crease.size - 2)), eye.line.color(), style = Stroke(2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            // The line is thick in the middle and thin at its ends, like a brush would draw it.
            val brush = edge.mapIndexed { i, it -> it + Offset(0f, -9f * sin(PI.toFloat() * i / edge.lastIndex)) }
            drawPath(outline(edge + brush.reversed()), lash)
            drawPath(line(edge), lash, style = Stroke(3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            for (i in 0..2) {
                val from = edge[abs(out - 1 - i * 2)]
                drawLine(lash, from, from + Offset(away * (13f - i * 2f), 5f + i * 3f), 3.5f, StrokeCap.Round)
            }
        }
    }

    private fun DrawScope.tears(pose: Pose, time: Float) {
        if (pose.blush > 0f) for (cheek in rig.cheeks) {
            val at = pose.move(cheek[0], cheek[1])
            val reach = cheek[2]
            drawOval(Brush.radialGradient(listOf(BLUSH.copy(alpha = 0.34f * pose.blush), Color.Transparent), at, reach), at - Offset(reach * 1.05f, reach * 0.6f), Size(reach * 2.1f, reach * 1.2f))
        }
        val tear = rig.tear
        if (tear != null && pose.tear > 0f) {
            val way = time * 2 % 1f
            drop(pose.move(tear[0], tear[1] + 85f * way), 17f, TEAR.copy(alpha = pose.tear * (1f - way * way)))
        }
    }

    /** It blinks at another moment, has a mouth of its own, and the lines on its page run while it reads. */
    private fun DrawScope.friend(pose: Pose, time: Float, close: Boolean) {
        val friend = rig.friend ?: return
        val picture = (if (close) smallFriend else character.friend) ?: return
        drawIntoCanvas { it.nativeCanvas.drawBitmapMesh(picture, FRIEND_CELLS, FRIEND_CELLS, friendNet, 0, null, 0, paint) }
        if (pose.friendLids) for (lens in friend.eyes) {
            val spots = lens.map { pose.friend(it[0], it[1]) }
            drawPath(outline(spots), friend.lid.color())
            val low = spots.maxOf { it.y } - 6f
            val from = Offset(spots.minOf { it.x } + 3f, low - 4f)
            val to = Offset(spots.maxOf { it.x } - 3f, low - 4f)
            drawPath(line(curve(from, Offset((from.x + to.x) / 2, low + 5f), to)), friend.lash.color(), style = Stroke(3f, cap = StrokeCap.Round))
        }
        if (friend.mouth != null && pose.friendMouth > 0.1f) {
            val high = 13f * pose.friendMouth
            val at = pose.friend(friend.mouth[0], friend.mouth[1])
            drawOval(Color(0xFF3B0D1C), at - Offset(8f, high * 0.3f), Size(16f, high))
            drawOval(Color(0xFF0C1A0E), at - Offset(8f, high * 0.3f), Size(16f, high), style = Stroke(2.2f))
        }
        if (friend.page != null && pose.friendReads > 0.05f) for (row in 0..3) {
            val (x, y, apart, long) = friend.page
            val way = ((time * 6 + row * 0.23f) % 1f)
            val from = pose.friend(x, y + row * apart)
            val to = pose.friend(x + long * way, y + row * apart + 4f * way)
            drawLine(Color.White.copy(alpha = 0.9f * pose.friendReads * (1f - way * 0.6f)), from, to, 3f, StrokeCap.Round)
        }
    }

    private fun DrawScope.mouth(pose: Pose) {
        val mouth = rig.mouth ?: return
        if (pose.drop < 2f) return
        val upper = mouth.lips.map { pose.move(it[0], it[1]) }
        val lower = List(upper.size) { i ->
            val part = i / (upper.size - 1f)
            upper[i] + Offset(0f, pose.drop * (4 * part * (1 - part)).pow(0.75f))
        }
        val hole = outline(upper + lower.reversed())
        drawPath(hole, mouth.inside.color())
        clipPath(hole) {
            val tongue = lower[lower.size / 2]
            drawOval(mouth.tongue.color(), Offset(tongue.x - 27f, tongue.y - pose.drop * 0.36f), Size(54f, 30f))
        }
        val dark = mouth.line.color()
        drawPath(line(lower), dark, style = Stroke(3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(line(upper), dark, style = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (mouth.fang.isEmpty()) return
        val gum = mouth.fang.first()[1]
        val fang = outline(mouth.fang.map { pose.move(it[0], gum) + Offset(0f, it[1] - gum) })
        drawPath(fang, mouth.tooth.color())
        drawPath(fang, dark, style = Stroke(2f, join = StrokeJoin.Round))
    }

    /** Where every point of the picture is right now. */
    private class Pose(private val rig: CharacterRig, look: FaceLook, time: Float, round: Int) {
        private val wave = sin(time * 4f * PI.toFloat())
        private val slow = sin(time * 2f * PI.toFloat())
        private val turn = (look.tilt + slow * 0.8f) * PI.toFloat() / 180f
        private val turnCos = cos(turn)
        private val turnSin = sin(turn)
        private val nod = wave * 2.5f
        private val aside = look.look * 7f
        private val smile = look.smile
        private val brow = look.brow
        private val raised = look.raised
        private val arch = look.expression.arch
        val wink = look.expression.wink
        val blush = look.expression.blush
        val tear = look.expression.tear

        // The friend: small movements all the time, its own little acts, and larger movements with a feeling.
        private val mood = look.expression
        private val quick = time * 2f * PI.toFloat()
        /** While it sleeps, works or feels something strongly, it has no time for its acts. */
        private val free = (1f - maxOf(mood.sleep, mood.hide, mood.hop, maxOf(mood.shake, look.works, mood.behind, if (look.muted) 1f else 0f))).coerceIn(0f, 1f)
        val act = FriendAct.of(round).pose(time)
        /** On the way it jumps, and changes from the front to the back up there. */
        val friendBehind = mood.behind > 0.5f
        private val friendJump = (if (friendBehind) (1f - mood.behind) * 2f else mood.behind * 2f).let { sin(it * PI.toFloat() / 2) }
        private val jump = rig.friend?.jump ?: 0f
        private val hidden = rig.friend?.hidden ?: 0f
        private val peek = (0.5f + 0.5f * sin(quick * 2)) * 14f
        private val friendUp = (if (friendBehind) -hidden + peek + (jump + hidden - peek) * friendJump else jump * friendJump) + abs(sin(quick * 6)) * 18f * mood.hop + act.up * free
        private val friendDuck = mood.hide * 14f + mood.sleep * 4f + sin(wave * 1.5f + 1f) * 1.5f
        private val friendLean = (mood.lean * 5f + sin(quick * 9) * 2.5f * mood.shake + sin(quick) * 1.5f + act.lean * free) * PI.toFloat() / 180f
        private val friendTurn = (mood.lean * 5f + sin(quick * 9 + 0.6f) * 4f * mood.shake + sin(quick * 2 + 1f) * 2f + mood.sleep * 7f + act.turn * free) * PI.toFloat() / 180f
        private val friendNod = sin(quick * 5) * 4f * mood.nod + mood.sleep * (5f + 3f * sin(quick * 2)) + look.works * 3f + act.nod * free
        private val friendLegs = sin(quick * 3) * (2f + 4f * mood.hop + 3f * mood.shake) + act.legs * free
        private val friendEar = (if (time in 0.2f..0.26f) sin((time - 0.2f) / 0.06f * 2f * PI.toFloat()) * 7f else 0f) - mood.raised * 5f + mood.hide * 8f + act.ear * free
        val friendLids = mood.sleep > 0.4f || look.muted || act.lids * free > 0.5f || listOf(0.12f, 0.5f, 0.9f).any { time in it..(it + 0.022f) }
        val friendMouth = maxOf(act.mouth * free, ((mood.raised - 0.4f) / 0.6f).coerceIn(0f, 1f) * 0.8f)
        val friendReads = maxOf(look.works, act.reads * free)
        /** A short twitch once a round. */
        private val ear = (if (time in 0.55f..0.62f) sin((time - 0.55f) / 0.07f * 2f * PI.toFloat()) * 16f else 0f) - raised * 12f + look.smile.coerceAtMost(0f) * -22f
        val shut = ((0.85f - look.open) / 0.77f).coerceIn(0f, 1f).pow(1.4f)
        val drop = maxOf(if (look.mouth.isEmpty()) 0f else look.mouth.average().toFloat() * 22f, (raised - 0.6f) * 30f)

        fun move(x: Float, y: Float): Offset {
            var dx = 0f
            var dy = 0f
            // Features first, in the frame of the head.
            rig.mouth?.let { mouth ->
                val aside = abs(x - mouth.at[0])
                val lips = if (aside > mouth.half + 46f) 0f else exp(-((y - mouth.at[1]) / 24f).let { it * it }) * (1f - step(mouth.half + 4f, mouth.half + 46f, aside))
                if (lips > 0.001f) {
                    // The whole line of the mouth bends, not only its corners.
                    val along = ((x - mouth.at[0]) / mouth.half).coerceIn(-1.3f, 1.3f)
                    dy -= lips * smile * (if (smile < 0f) 28f else 3.5f) * (along * along - 0.35f)
                    dx += lips * smile.coerceAtLeast(0f) * 2f * along
                    // A gasp makes the mouth small and round.
                    if (smile < 0f) dx -= lips * raised.coerceAtLeast(0f) * 20f * along
                }
                dy += drop * 0.5f * near(x, y, mouth.chin)
            }
            rig.brows?.let { brows ->
                val part = 1f - step(brows.rows[0], brows.rows[1], y)
                if (part > 0f) {
                    for (spot in brows.inner) dy += part * (brow * 10f - raised * 9f) * near(x, y, spot)
                    for (spot in brows.outer) dy -= part * (brow * 7f + raised * 9f) * near(x, y, spot)
                    if (brows.arch != null) dy -= part * arch * 13f * near(x, y, brows.arch)
                }
            }
            for (spot in rig.ears) dy += ear * near(x, y, spot)
            rig.neck?.let { neck ->
                val head = 1f - step(neck.rows[0], neck.rows[1], y)
                if (head > 0f) {
                    val fromX = x - neck.pivot[0]
                    val fromY = y - neck.pivot[1]
                    dx += head * (fromX * turnCos - fromY * turnSin - fromX + aside)
                    dy += head * (fromX * turnSin + fromY * turnCos - fromY + nod)
                }
            }
            // Breathing lifts the shoulders.
            rig.chest?.let { dy -= (wave + 1f) * 2f * step(it[0], it[1], y) * (1f - step(it[2], it[3], y)) * (1f - step(250f, 330f, abs(x - 512f))) }
            return Offset(x + dx, y + dy)
        }

        /** The same for the friend. It sits: it bends at the hip, turns the head at the neck and lets the feet swing. */
        fun friend(x: Float, y: Float): Offset {
            val friend = rig.friend ?: return Offset(x, y)
            val body = 1f - step(friend.hipRows[0], friend.hipRows[1], y)
            val head = 1f - step(friend.neckRows[0], friend.neckRows[1], y)
            val feet = step(friend.feetRows[0], friend.feetRows[1], y)
            val lean = body * friendLean
            val turn = head * friendTurn
            val dx = (if (friendBehind) -26f + 50f * friendJump else 24f * friendJump) - (y - friend.hip[1]) * lean - (y - friend.neck[1]) * turn + feet * friendLegs
            var dy = (x - friend.hip[0]) * lean + (x - friend.neck[0]) * turn + body * friendDuck + head * friendNod - friendUp - (wave + 1f) * 2f
            for (spot in friend.ears) dy += friendEar * near(x, y, spot)
            return Offset(x + dx, y + dy)
        }
    }
}

private fun near(x: Float, y: Float, spot: List<Float>): Float = near(x, y, spot[0], spot[1], spot[2])

private fun near(x: Float, y: Float, atX: Float, atY: Float, reach: Float): Float {
    val far = ((x - atX) * (x - atX) + (y - atY) * (y - atY)) / (reach * reach)
    return if (far > 6f) 0f else exp(-far)
}

private fun step(from: Float, to: Float, value: Float): Float = ((value - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun curve(from: Offset, control: Offset, to: Offset): List<Offset> = (0..14).map {
    val t = it / 14f
    from * ((1 - t) * (1 - t)) + control * (2 * t * (1 - t)) + to * (t * t)
}

private fun line(points: List<Offset>) = Path().apply {
    points.forEachIndexed { i, it -> if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) }
}

private fun outline(points: List<Offset>) = line(points).apply { close() }
