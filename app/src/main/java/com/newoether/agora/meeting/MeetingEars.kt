package com.newoether.agora.meeting

import android.util.Base64
import com.newoether.agora.api.HttpClient
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.speech.CloudSpeechProtocol
import com.newoether.agora.speech.LocalSpeechEngine
import com.newoether.agora.speech.SpeechCloudPresets
import com.newoether.agora.speech.SpeechHardware
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.speech.encodeWav
import com.newoether.agora.speech.floatSamplesToPcm16
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private fun SpeechRecognitionConfig.fingerprint() = listOf(type, protocol, baseUrl, presetId, model, language, vocabulary).joinToString("\u0000").hashCode().toString(16)

internal class LocalEar(private val engine: LocalSpeechEngine, private val config: SpeechRecognitionConfig) : Ear {
    private val model = engine.requireReady(config)
    override val id = "local ${config.fingerprint()}"
    override val name: String = model.displayName
    override val hearing = CloudHearing(Hearing.TEXT, 30_000)

    override suspend fun prepare(sample: FloatArray) {
        if (engine.shouldMeasure(model)) engine.measure(config, sample)
        SpeechHardware.processor(model.id, engine.candidates(model))
    }

    override suspend fun text(samples: FloatArray) = engine.transcribe(config, samples)
    override suspend fun timed(sound: File, expected: Int?): List<Heard>? = null
}

/** A refusal that trying again will not change. */
internal class RefusedException(val code: Int, message: String) : IOException(message)

internal class CloudEar(private val config: SpeechRecognitionConfig, private val client: OkHttpClient = DEFAULT, private val pause: suspend (Long) -> Unit = { delay(it) }) : Ear {
    init {
        if (config.type != SpeechEngineType.CLOUD) throw SpeechRecognitionException("This recognizer cannot read recordings")
    }

    private val preset = SpeechCloudPresets.byId(config.presetId)
    override val id = "cloud ${config.fingerprint()}"
    override val name: String = listOf(preset.displayName, config.model).filter { it.isNotBlank() }.joinToString(" ")
    /** Nobody knows what one's own server can do, so it is asked for times once. */
    override val hearing = cloudHearing(config).let { if (preset.custom && it.hearing == Hearing.TEXT) CloudHearing(Hearing.TIMES, 600_000) else it }
    override val parallel = if (preset.custom) 1 else 3

    override suspend fun text(samples: FloatArray): String {
        val wav = encodeWav(floatSamplesToPcm16(samples))
        return CloudSpeechProtocol.parseTranscript(config.protocol, send { CloudSpeechProtocol.buildRequest(config, wav, ::base64) })
    }

    override suspend fun timed(sound: File, expected: Int?): List<Heard>? = try {
        MeetingCloud.parse(config.protocol, send { MeetingCloud.request(config, sound, expected, ::base64) })
    } catch (refused: RefusedException) {
        // It does not know such requests. A wrong key or an empty account is something else.
        if (refused.code in setOf(400, 404, 415, 422, 501)) null else throw refused
    }

    private fun base64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    /** An hour of work should not be lost because of a moment without a connection. */
    private suspend fun send(build: () -> Request): String {
        var wait = 2_000L
        for (attempt in 1..TRIES) {
            val problem = try {
                val request = build()
                HttpClient.guardCleartextCredentials(request.url.toString(), request.headers.names().associateWith { request.header(it).orEmpty() })
                val (code, body) = execute(request)
                if (code in 200..299) return body
                val message = CloudSpeechProtocol.errorMessage(code, body)
                if (code != 408 && code != 429 && code < 500 || code == 501) throw RefusedException(code, message)
                SpeechRecognitionException(message)
            } catch (refused: RefusedException) {
                throw refused
            } catch (failure: IOException) {
                failure
            }
            if (attempt == TRIES) throw problem
            pause(wait)
            wait *= 3
        }
        error("unreachable")
    }

    private suspend fun execute(request: Request): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use { it.code to it.peekBody(LARGEST_ANSWER).string() } }
                if (!cont.isActive) return
                result.fold({ cont.resume(it) }, { cont.resumeWithException(it as? IOException ?: IOException(it)) })
            }
        })
    }

    private companion object {
        const val TRIES = 4
        /** Two hours with a time for every word. */
        const val LARGEST_ANSWER = 48L * 1024 * 1024
        val DEFAULT by lazy {
            HttpClient.client.newBuilder().callTimeout(45, TimeUnit.MINUTES).readTimeout(20, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES).build()
        }
    }
}
