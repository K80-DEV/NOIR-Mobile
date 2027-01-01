package com.newoether.agora.ui.fold

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.newoether.agora.data.replaceWith
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PICTURE_SIDE = 768

/** The picture goes to the own NOIR server only, see NoirFaceFiles. It is neither exported nor sent to a model. */
internal fun faceFile(context: Context): File = File(context.filesDir, "voice_face.png")

/** The same for a picture that comes from the own NOIR server. It is written anew, so that only a picture can end up here. */
internal suspend fun keepFacePicture(context: Context, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
    try {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0) return@withContext false
        val sample = sampleFor(size.outWidth, size.outHeight)
        if (BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) == null) return@withContext false
        faceFile(context).replaceWith(bytes)
        true
    } catch (_: IOException) {
        false
    }
}

/** Keeps a small copy of [picture]. False if it cannot be read as one. */
internal suspend fun saveFacePicture(context: Context, picture: Uri): Boolean = withContext(Dispatchers.IO) {
    try {
        val small = decode(context, picture) ?: return@withContext false
        val next = File(context.filesDir, "voice_face.tmp")
        next.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        next.renameTo(faceFile(context))
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private fun decode(context: Context, picture: Uri): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, picture)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleFor(info.size.width, info.size.height))
        }
    }
    fun read(options: BitmapFactory.Options) = context.contentResolver.openInputStream(picture)?.use { BitmapFactory.decodeStream(it, null, options) }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    read(bounds)
    return if (bounds.outWidth <= 0) null else read(BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight) })
}

/** So that the shorter side does not get below [PICTURE_SIDE]. */
internal fun sampleFor(width: Int, height: Int): Int {
    var sample = 1
    while (minOf(width, height) / (sample * 2) >= PICTURE_SIDE) sample *= 2
    return sample
}

/** [savedAt] changes with every new picture. Null until it was read, or if there is none. */
@Composable
internal fun rememberFacePicture(savedAt: Long): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val picture by produceState<ImageBitmap?>(null, savedAt) {
        value = if (savedAt == 0L) null else withContext(Dispatchers.IO) { BitmapFactory.decodeFile(faceFile(context).path)?.asImageBitmap() }
    }
    return picture
}

/** A round picture in a ring that shows the voice. Dark while the microphone is muted. */
@Composable
internal fun PictureFace(picture: ImageBitmap, looks: () -> FaceLook, colors: FaceColors, time: State<Float>, modifier: Modifier) {
    Canvas(modifier.clearAndSetSemantics { }) {
        val look = looks()
        val loud = look.mouth.maxOrNull() ?: 0f
        val radius = minOf(size.width, size.height) / 2 * 0.82f
        val circle = Rect(center, radius)
        clipPath(Path().apply { addOval(circle) }) {
            val side = minOf(picture.width, picture.height)
            rotate(look.tilt) { scale(1.06f + 0.012f * sin(time.value * 4f * PI.toFloat())) { drawImage(
                picture, IntOffset((picture.width - side) / 2, (picture.height - side) / 2), IntSize(side, side),
                IntOffset(circle.left.toInt(), circle.top.toInt()), IntSize(circle.width.toInt(), circle.height.toInt()),
                alpha = if (look.muted) 0.45f else 1f,
            ) } }
        }
        val thick = radius * 0.035f
        val ring = radius * (1.05f + 0.1f * loud)
        val corner = Offset(center.x - ring, center.y - ring)
        val turn = time.value * 360f
        listOf(colors.main, colors.left, colors.right).forEachIndexed { i, color ->
            for ((width, alpha) in listOf(thick * 3 to 0.2f, thick to 1f)) {
                drawArc(color.copy(alpha = alpha), turn + i * 120f, 60f + 50f * loud, false, corner, Size(ring * 2, ring * 2), style = Stroke(width, cap = StrokeCap.Round))
            }
        }
    }
}
