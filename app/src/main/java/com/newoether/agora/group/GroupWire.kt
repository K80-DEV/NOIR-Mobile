package com.newoether.agora.group

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

/**
 * The encryption inside the TLS connection of a group chat: X25519 and ML-KEM-768 together, bound to
 * the secret of the invite or of the member, then AES-256-GCM. The NOIR server does exactly the same
 * (`_gr_hello`, `_gr_welcome`, `_gr_seal`), so a change here is a new protocol version.
 */
internal val groupJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
internal val groupRandom = SecureRandom()

internal fun randomBytes(size: Int) = ByteArray(size).also(groupRandom::nextBytes)
internal fun ByteArray.toBase64(): String = Base64.getEncoder().encodeToString(this)
internal fun String.fromBase64(): ByteArray = Base64.getDecoder().decode(this)
internal fun ByteArray.toHexText() = joinToString("") { "%02x".format(it) }
internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/** What the user may read about a group that did not work. */
internal class GroupException(message: String) : Exception(message)

@Serializable internal class Envelope(val h: String, val m: String)
@Serializable internal class Hello(val v: Int, val id: String, val x: String, val k: String, val t: Long)
@Serializable internal class Welcome(val r: String, val m: String)
@Serializable internal class Reply(val s: String, val x: String, val c: String)

internal class GroupKeys(val up: ByteArray, val down: ByteArray, val proof: ByteArray)

internal object GroupWire {
    private const val LABEL = "noir group 1|"
    val UP = "up..".toByteArray()
    val DOWN = "down".toByteArray()

    /** Remembered by the client until the host has answered. */
    class Kept(val hello: ByteArray, val x: X25519PrivateKeyParameters, val k: MLKEMPrivateKeyParameters)

    fun hello(who: String, secret: ByteArray, seconds: Long): Pair<ByteArray, Kept> {
        val x = X25519PrivateKeyParameters(groupRandom)
        val pair = MLKEMKeyPairGenerator().apply { init(MLKEMKeyGenerationParameters(groupRandom, MLKEMParameters.ml_kem_768)) }.generateKeyPair()
        val hello = groupJson.encodeToString(
            Hello(1, who, x.generatePublicKey().encoded.toBase64(), (pair.public as MLKEMPublicKeyParameters).encoded.toBase64(), seconds),
        ).toByteArray()
        val body = groupJson.encodeToString(Envelope(hello.toBase64(), mac(secret, "hello", hello).toBase64())).toByteArray()
        return body to Kept(hello, x, pair.private as MLKEMPrivateKeyParameters)
    }

    /** The client reads the answer of the host. Returns the session and its keys. */
    fun answered(secret: ByteArray, kept: Kept, data: ByteArray): Pair<ByteArray, GroupKeys> {
        val answer = groupJson.decodeFromString<Welcome>(data.decodeToString())
        val raw = answer.r.fromBase64()
        val reply = groupJson.decodeFromString<Reply>(raw.decodeToString())
        val shared = agree(kept.x, reply.x.fromBase64()) + MLKEMExtractor(kept.k).extractSecret(reply.c.fromBase64())
        val keys = keys(secret, shared, kept.hello + raw)
        if (!MessageDigest.isEqual(mac(keys.proof, "host", ByteArray(0)), answer.m.fromBase64())) throw GroupException("This is not the host of the group.")
        val session = reply.s.fromBase64()
        require(session.size == 16)
        return session to keys
    }

    /** The host answers a [hello] whose mac it has already checked. */
    fun welcome(secret: ByteArray, hello: ByteArray, ask: Hello, session: ByteArray): Pair<ByteArray, GroupKeys> {
        val x = X25519PrivateKeyParameters(groupRandom)
        val kem = MLKEMGenerator(groupRandom).generateEncapsulated(MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, ask.k.fromBase64()))
        val raw = groupJson.encodeToString(Reply(session.toBase64(), x.generatePublicKey().encoded.toBase64(), kem.encapsulation.toBase64())).toByteArray()
        val keys = keys(secret, agree(x, ask.x.fromBase64()) + kem.secret, hello + raw)
        return groupJson.encodeToString(Welcome(raw.toBase64(), mac(keys.proof, "host", ByteArray(0)).toBase64())).toByteArray() to keys
    }

    private fun agree(mine: X25519PrivateKeyParameters, other: ByteArray) =
        ByteArray(32).also { mine.generateSecret(X25519PublicKeyParameters(other, 0), it, 0) }

    private fun keys(secret: ByteArray, shared: ByteArray, transcript: ByteArray): GroupKeys {
        val raw = ByteArray(96)
        HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(shared, secret, LABEL.toByteArray() + sha256(transcript))) }.generateBytes(raw, 0, raw.size)
        return GroupKeys(raw.copyOfRange(0, 32), raw.copyOfRange(32, 64), raw.copyOfRange(64, 96))
    }

    fun mac(secret: ByteArray, what: String, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(secret, "HmacSHA256"))
        update((LABEL + what + "|").toByteArray())
        doFinal(data)
    }

    fun seal(key: ByteArray, way: ByteArray, number: Long, session: ByteArray, data: ByteArray) = gcm(Cipher.ENCRYPT_MODE, key, way, number, session, data)

    /** Throws if anything was changed on the way. */
    fun open(key: ByteArray, way: ByteArray, number: Long, session: ByteArray, data: ByteArray) = gcm(Cipher.DECRYPT_MODE, key, way, number, session, data)

    private fun gcm(mode: Int, key: ByteArray, way: ByteArray, number: Long, session: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, way + numberBytes(number)))
            updateAAD(session)
            doFinal(data)
        }

    fun numberBytes(number: Long) = ByteArray(8) { (number shr (56 - 8 * it)).toByte() }
}

/** What an invite link carries. */
@Serializable
internal data class GroupInvite(val v: Int = 1, val a: List<String>, val f: String, val i: String, val s: String, val t: String) {
    fun link(): String = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(groupJson.encodeToString(this).toByteArray())

    companion object {
        const val PREFIX = "noir://group/"

        fun read(link: String): GroupInvite? = runCatching {
            val text = link.filterNot(Char::isWhitespace)
            require(text.startsWith(PREFIX) && text.length < 8000)
            groupJson.decodeFromString<GroupInvite>(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX).trimEnd('=')).decodeToString()).also {
                require(it.v == 1 && it.f.matches(HEX64) && it.i.matches(HEX32) && it.s.fromBase64().size == 32 && it.a.size in 1..8)
                it.a.forEach { address -> requireNotNull(groupAddress(address)) }
            }
        }.getOrNull()

        private val HEX64 = Regex("[0-9a-f]{64}")
        private val HEX32 = Regex("[0-9a-f]{32}")
    }
}

private val ADDRESS = Regex("(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.-]{1,253}):(\\d{1,5})")

/** Host and port, or null if [text] is something else. */
internal fun groupAddress(text: String): Pair<String, Int>? = ADDRESS.matchEntire(text)?.let {
    val port = it.groupValues[2].toInt()
    if (port in 1..65535) it.groupValues[1].trim('[', ']') to port else null
}
