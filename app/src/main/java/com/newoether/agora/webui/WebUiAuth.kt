package com.newoether.agora.webui

import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Outcome of one WebUI login attempt. */
internal sealed interface WebUiLoginResult {
    /** [device] is a mark for this browser: it then has a count of its own. */
    data class Success(val sessionToken: String, val device: String) : WebUiLoginResult
    /** [attemptsLeft] failures remain before the lockout starts. */
    data class WrongPassword(val attemptsLeft: Int) : WebUiLoginResult
    /** Every attempt is refused until [untilMillis], including a correct password. */
    data class LockedOut(val untilMillis: Long) : WebUiLoginResult
    /** No password is set, so the WebUI cannot be entered at all. */
    data object NotConfigured : WebUiLoginResult
}

/**
 * Password check, global lockout and device-local durable sessions for the WebUI.
 *
 * The count of failures is not per address: the WebUI has one user, and a per-address counter
 * would let an attacker rotate addresses. After [maxFailures] consecutive failures every attempt
 * is refused for [lockoutMillis]; the counter then starts again. A success resets it.
 *
 * A browser that signed in before has its own count, so that nobody else can lock its user out.
 * It proves that with a mark which only a sign-in with the present password gives.
 *
 * Session digests share the password's DataStore transaction. Service and process restarts
 * preserve sessions; logout and password replacement revoke them durably.
 */
internal class WebUiAuth(
    private val store: WebUiSettingsStore,
    private val hasher: WebUiPasswordHasher = WebUiPasswordHasher(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val maxFailures: Int = DEFAULT_MAX_FAILURES,
    private val lockoutMillis: Long = DEFAULT_LOCKOUT_MILLIS,
) {
    private val lock = Mutex()
    private class Count(var failures: Int = 0, var lockedUntil: Long = 0L)
    private val strangers = Count()
    private val devices = LinkedHashMap<String, Count>()

    suspend fun login(password: String, device: String? = null): WebUiLoginResult {
        val stored = store.passwordHash.first() ?: return WebUiLoginResult.NotConfigured
        val known = device?.takeIf { isDevice(it, stored) }
        val count = lock.withLock {
            if (known == null) strangers else devices.getOrPut(known) { Count() }.also {
                if (devices.size > MOST_DEVICES) devices.remove(devices.keys.first())
            }
        }
        lock.withLock {
            if (clock() < count.lockedUntil) return WebUiLoginResult.LockedOut(count.lockedUntil)
        }
        // Hash outside the lock: PBKDF2 is slow and must not block session checks.
        val matches = hasher.verify(password, stored)
        lock.withLock {
            // Another attempt may have started the lockout while this one was hashing.
            if (clock() < count.lockedUntil) return WebUiLoginResult.LockedOut(count.lockedUntil)
            if (store.passwordHash.first() != stored) return WebUiLoginResult.NotConfigured
            if (matches) {
                val token = newToken()
                if (!store.addSession(stored, digest(token))) return WebUiLoginResult.NotConfigured
                count.failures = 0
                return WebUiLoginResult.Success(token, known ?: newToken().let { "$it.${proof(it, stored)}" })
            }
            count.failures += 1
            if (count.failures >= maxFailures) {
                count.failures = 0
                count.lockedUntil = clock() + lockoutMillis
                return WebUiLoginResult.LockedOut(count.lockedUntil)
            }
            return WebUiLoginResult.WrongPassword(maxFailures - count.failures)
        }
    }

    suspend fun isValidSession(token: String?): Boolean = token != null && digest(token) in store.sessionDigests.first()

    suspend fun logout(token: String?) {
        if (token == null) return
        store.removeSession(digest(token))
    }

    suspend fun revokeAllSessions() = store.clearSessions()

    /** Returns once [token] is no longer a valid session (logout, revocation or never valid). */
    suspend fun awaitSessionEnd(token: String) {
        store.sessionDigests.first { digest(token) !in it }
    }

    /** After a new password on the phone, everybody starts from zero. */
    suspend fun forgetFailures() = lock.withLock {
        strangers.failures = 0
        strangers.lockedUntil = 0L
        devices.clear()
    }

    private fun isDevice(mark: String, stored: String): Boolean {
        val name = mark.substringBefore('.')
        return mark.length < 200 && MessageDigest.isEqual("$name.${proof(name, stored)}".toByteArray(), mark.toByteArray())
    }

    private fun proof(name: String, stored: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(stored.toByteArray(), "HmacSHA256")) }
            .doFinal("NOIR web device $name".toByteArray()),
    )

    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun digest(token: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)),
    )

    companion object {
        const val DEFAULT_MAX_FAILURES = 10
        const val DEFAULT_LOCKOUT_MILLIS = 5 * 60 * 1000L
        private const val TOKEN_BYTES = 32
        private const val MOST_DEVICES = 200
    }
}
