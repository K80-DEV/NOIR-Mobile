package com.newoether.agora.ears

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.newoether.agora.util.DebugLog
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** What the ears need from a camera. */
internal interface Eyes {
    /** One picture. The camera is only on for this moment. */
    suspend fun look(front: Boolean): Bitmap

    /** Video without sound. [begun] is called with the first picture, [ended] once the file is complete, also if it ends by itself. */
    suspend fun film(target: File, mostBytes: Long, begun: () -> Unit, ended: () -> Unit)
    fun pause(on: Boolean)
    suspend fun cut()
}

/** The phone's camera without a screen. All calls are made on the main thread. */
internal class EarsCamera(private val context: Context) : Eyes {
    private class Life : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        fun begin() { registry.currentState = Lifecycle.State.RESUMED }
        fun end() { registry.currentState = Lifecycle.State.DESTROYED }
    }

    private var film: Recording? = null
    private var life: Life? = null
    private var done: CompletableDeferred<Unit>? = null

    /** Takes pictures while a video runs. */
    private var beside: ImageCapture? = null

    private suspend fun provider() = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(context).get(10, TimeUnit.SECONDS) }

    private fun stills(rotation: Int) = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setTargetRotation(rotation)
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1600, 1200), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
        .build()

    override suspend fun look(front: Boolean): Bitmap = withContext(Dispatchers.Main) {
        beside?.let { return@withContext withTimeout(LOOK_MS) { take(it) } }
        if (film != null) throw IOException("The camera is busy with the recording")
        val cameras = provider()
        val capture = stills(upright())
        val life = Life()
        try {
            cameras.bindToLifecycle(life, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, capture)
            life.begin()
            withTimeout(LOOK_MS) { take(capture) }
        } finally {
            life.end()
            cameras.unbind(capture)
        }
    }

    private suspend fun take(capture: ImageCapture): Bitmap = suspendCancellableCoroutine { go ->
        capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val turned = runCatching { image.use { upright(it.toBitmap(), it.imageInfo.rotationDegrees) } }
                if (go.isActive) turned.fold(go::resume, go::resumeWithException)
            }

            override fun onError(failure: ImageCaptureException) { if (go.isActive) go.resumeWithException(failure) }
        })
    }

    private fun upright(picture: Bitmap, degrees: Int): Bitmap = if (degrees == 0) picture else
        Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)

    @SuppressLint("MissingPermission")
    override suspend fun film(target: File, mostBytes: Long, begun: () -> Unit, ended: () -> Unit) = withContext(Dispatchers.Main) {
        if (film != null) throw IOException("The camera is already recording")
        val cameras = provider()
        val rotation = upright()
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
            .setTargetVideoEncodingBitRate(BIT_RATE).build()
        val video = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()
        val stills = stills(rotation)
        val life = Life()
        // Not every phone can do both at once. The video matters more.
        beside = try {
            cameras.bindToLifecycle(life, CameraSelector.DEFAULT_BACK_CAMERA, video, stills)
            stills
        } catch (_: IllegalArgumentException) {
            cameras.bindToLifecycle(life, CameraSelector.DEFAULT_BACK_CAMERA, video)
            null
        }
        life.begin()
        this@EarsCamera.life = life
        val done = CompletableDeferred<Unit>().also { this@EarsCamera.done = it }
        var first = true
        film = recorder.prepareRecording(context, FileOutputOptions.Builder(target).setFileSizeLimit(mostBytes).build())
            .start(ContextCompat.getMainExecutor(context)) { event ->
                if (first && event is VideoRecordEvent.Status && event.recordingStats.numBytesRecorded > 0) { first = false; begun() }
                if (event is VideoRecordEvent.Finalize) {
                    if (event.hasError()) DebugLog.w("EarsCamera", "The video ended with ${event.error}", event.cause ?: IOException("no cause"))
                    film = null
                    beside = null
                    life.end()
                    cameras.unbind(video, stills)
                    done.complete(Unit)
                    ended()
                }
            }
    }

    override fun pause(on: Boolean) { film?.let { if (on) it.pause() else it.resume() } }

    override suspend fun cut() = withContext(Dispatchers.Main) {
        film?.stop()
        if (withTimeoutOrNull(FINISH_MS) { done?.await() } == null && film != null) DebugLog.w("EarsCamera", "The video did not finish in time")
        life?.end()
        life = null
    }

    /** How the phone is held or mounted. There is no screen that could tell, so gravity does. */
    private suspend fun upright(): Int {
        val sensors = context.getSystemService(SensorManager::class.java)
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return Surface.ROTATION_0
        val felt = CompletableDeferred<Int>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) { felt.complete(rotation(event.values[0], event.values[1])) }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        return try { withTimeoutOrNull(300) { felt.await() } ?: Surface.ROTATION_0 } finally { sensors.unregisterListener(listener) }
    }

    companion object {
        private const val LOOK_MS = 12_000L
        private const val FINISH_MS = 10_000L

        /** About two gigabytes in an hour. */
        private const val BIT_RATE = 4_000_000

        /** Which way up the phone is, from where gravity pulls. Lying flat counts as upright. */
        internal fun rotation(x: Float, y: Float): Int = when {
            abs(x) < 3 && abs(y) < 3 -> Surface.ROTATION_0
            abs(x) > abs(y) -> if (x > 0) Surface.ROTATION_90 else Surface.ROTATION_270
            else -> if (y >= 0) Surface.ROTATION_0 else Surface.ROTATION_180
        }
    }
}
