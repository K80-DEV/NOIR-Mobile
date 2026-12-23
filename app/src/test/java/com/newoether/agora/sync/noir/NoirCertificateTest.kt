package com.newoether.agora.sync.noir

import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app may look at an unknown certificate, but talks only to the server whose certificate was confirmed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirCertificateTest {
    // Test certificates for noir.home, so not for the address that this test uses.
    private val one = "MIIDmgIBAzCCA2AGCSqGSIb3DQEHAaCCA1EEggNNMIIDSTCCAj8GCSqGSIb3DQEHBqCCAjAwggIsAgEAMIICJQYJKoZIhvcNAQcBMBwGCiqGSI" +
        "b3DQEMAQYwDgQIuM8Ah15IXQECAggAgIIB+Kfw8DCD2AjI5mK/Pt7laQRYskf6B1REUpG7wfcWpPlS8C8x5ARCssz9RP9KNqpGfg1WgnGZ+87l" +
        "IJmR2BN4aRbWtjxPCl1c+PNjxyvwB1rhDuwe8f7Y2e/XVIYpx1/BWcD6Vm7kBus7xrxId7gJPmGhTy0jvPe+eYFewTDhT/PnVG7A6rTfZdvAkU" +
        "RtpwN97j+wuj8rQe9VsFvxjR27YGiq9dnE/90m9uOE2Ca8v8hq0WeAUWcKCfMlmNyTT9hul9IPA9en2vbpVjrN1uyl+olnSXYGEdWW+UK/1+Jq" +
        "++9c0WVpZ4QeZPUG0pcZoJ4m8gWHrKkl2wfyf/mb8/eYJFv7Ex9HU7GrAEBpAvOAsdO8+6u7vH39LtoDpUSg8bD6IjqWMZBe1NQqVx0Td6SBIP" +
        "QDTPPsedKo0cIq2+I8GpHNxoNKyWZZ8k69wXsT7DTosx3W4xCTbB6MGEmqr7ertV+yj6Z7NhCCdWF85trftgMFlhAGQGWYGlLWXfzx3TiI0cFG" +
        "vwF4BbQHhx6H9p1sU/oXbBjVeORFwu0u9RmOKF/1mZdnpi002p3qtZTX936wI8WYl6hEc7VUPovddgwdBiKdfB9KKHERyXmw12fKLDqeC5bBKI" +
        "BR3pNMjVVqa7yekvO2ZVYmr91aON8OV47Pf5p++MnO3LHKSDCCAQIGCSqGSIb3DQEHAaCB9ASB8TCB7jCB6wYLKoZIhvcNAQwKAQKggbQwgbEw" +
        "HAYKKoZIhvcNAQwBAzAOBAhU8vLfLpfNGwICCAAEgZBCGc8rmhkNZYCIzdo4h6c8eSKozMAQBK3zDB8mdEzfSc5wzvFO8Tl1lsAP8FvvwDOyjg" +
        "JgbY+g/mllR8CEzETnl87Y75B0YU0LLdhF314saACU0gQCxWSZbUVh6I0ynMbx5TTEG9rioShAQt6+PnXHhfKoErMjkGCzUP3u5dRTu8oc+gN6" +
        "KkyRQ5JBqgEQbNExJTAjBgkqhkiG9w0BCRUxFgQU3ZrZ22O2gXZDLoKlFuoUolo2MU0wMTAhMAkGBSsOAwIaBQAEFOm0zhZupbMir1mYkJfsq+" +
        "TjtFOZBAjolisVGFAvXwICCAA="
    private val two = "MIIDmgIBAzCCA2AGCSqGSIb3DQEHAaCCA1EEggNNMIIDSTCCAj8GCSqGSIb3DQEHBqCCAjAwggIsAgEAMIICJQYJKoZIhvcNAQcBMBwGCiqGSI" +
        "b3DQEMAQYwDgQIm/WSAELnL7YCAggAgIIB+JjEBwBA57qTw4XfrrHNyAAoU1xdPLcJBr0PZE2oBOeI5o4KXZFIf5tPD8HeFrOQ4iJNKOWh0YhK" +
        "rt1Qk8klmkeRT2X7OxyvUDR4GQhTcBFd5zIEc4eJgnfuNHgTdF9Hp8ZEUUFtXp/P9z+YMmb7MNRkrPauTExCZTNfB3ISVqdgUiruSl11OnLclU" +
        "Oh+90fF7cFczxCJMa0icR2E7c7EDCB1ndp92ThGIaD/yAlR0yrHGz+tZU811nfIy++zdAIJEf4J0MoPRi4wl039NslybRDj712xq+QmUP6rjy+" +
        "h2xZh0Jzbgu6gfyx+sHxjgQjdAWBDL2/Xjy8k25Wlb4byViYXUIguYx1Ksc8B9RiRC5r1I57fzanMMSis3MIoXidpX/rSXX092c4/ERqatE24R" +
        "ZW+TxV61VCpu/92tzn63W2D6lpyHDDuPf/U3q8M/J/MEI5B9jFrZDYTWpxeuGFI63xZsnucNIFboO1YfsiPTnBQSNIWYwSIenYmcqKW9XNg5zn" +
        "e3yHKKbO8ZWmkmxGvyPlS56nOouBpHV6yKjDGlOGUIxoYUeLiRhJdIiNqnE4ggBysEEqjJGsuhD4Mce8/aKMWR2h6olJnyD0VSiKff8vSaFUXy" +
        "+ga1dk4v3AQayGJqum1xXECkV9kihQIdPV4eucuVUct7VG1TCCAQIGCSqGSIb3DQEHAaCB9ASB8TCB7jCB6wYLKoZIhvcNAQwKAQKggbQwgbEw" +
        "HAYKKoZIhvcNAQwBAzAOBAg/26gNsoRLKgICCAAEgZBkVDpiPDXzhICWXtF13rjC7NoDn1qfk8xVejHYZMpRNMNu19PWYCw1K6ivOMAOHFR/A6" +
        "gQ79c6w6Yq2lGwqS0EL9iBfO7L/1xN9vLIENUFQeLFncV8Nm4kBl6SzTKZWBlJwLZIpe6FKtbeUIsy85WLZq/nRhwSpfNG71Mekp6Ug4cqcFGq" +
        "fwwGmlI0kNxHiCMxJTAjBgkqhkiG9w0BCRUxFgQUybddHXWmrWEm20srZErSvnM6YRwwMTAhMAkGBSsOAwIaBQAEFH1nCrPA1B37f1tMBGNz9q" +
        "WKHfI5BAhekjb6HnsRRwICCAA="
    private val named = "MIIDigIBAzCCA1AGCSqGSIb3DQEHAaCCA0EEggM9MIIDOTCCAi8GCSqGSIb3DQEHBqCCAiAwggIcAgEAMIICFQYJKoZIhvcNAQcBMBwGCiqGSI" +
        "b3DQEMAQYwDgQI3ol2ruyVduQCAggAgIIB6CyqWXMIugSqNsNYHcrc3iW8smlxAw7Dv8K/T0zlv8RXgk8ppJ3yw8Uy/XI7LlR8nk6AG/VKsTMN" +
        "BqyBcGY6r0Zt0nNGR0F/ayzyACFCNU14e14cNYxSSyKnhBtceT5Q2mjph4NgC8NBoerjS18edj28CQerNgAMz8aeFVNPrWSbQd0RZCO6zHYcuE" +
        "khDaxidGrVZSEiZxOLwb3FEzu93cQ0zz/sKbt3XJ8JCuXv2TKgM5JX3CCCRfYMD636rPVEv2zvlYmbNQe3GcqJyRjJmQNA8xXKysMw2q2rXiFe" +
        "chHpD7ZtHO+GHNGrRA233wRstKJIk7/jK5TcMVwdSDeWrCJuIWfRzJJq0Cdb7kjs1ZncXF0vqlw6r6XkVe4GXB7TfR1dNGIxtK+6/06pOrAUVs" +
        "1x1P9OKJIKymLGt8Avln8b7afHQlNOHzHNJ7oBdUY8A62e/psbljJX+lR2EKa+ijBGRKaEhsNg80fLXc5c6hRwXUI4b6hZo/cWtOTSNuaBQ3Os" +
        "eBE97EuxC1lpHd94GJgRux31PSkvSYSDM4yUaMMG0b8avxssKaYt6uyNrRx65yelEGzTdEGG3ES9u75pKAIW8LC8VndlXR31JZbRLf9kTp5jfd" +
        "RO7pOYHZyIJhsAYCeXpM+srSHSMIIBAgYJKoZIhvcNAQcBoIH0BIHxMIHuMIHrBgsqhkiG9w0BDAoBAqCBtDCBsTAcBgoqhkiG9w0BDAEDMA4E" +
        "CAjd+jBW3kcPAgIIAASBkMxY/X5bRztifDhpCqWSWsfa88pYs6dm43vYQw4njFDIlSb8UAG+5FpJlmZQjFO38QMd9ebh288w5P8x8pbrYs/PGo" +
        "frqDbAruUdDpmTGLtM7acwns0jnOQk2yjCE1FcDKM6GwGtfxD9IS4IukGrpLFeaGd//qwKhOM3xTT6oAe7ude8dM64JZnno9/sVL0yrDElMCMG" +
        "CSqGSIb3DQEJFTEWBBSWWiuIfokxIKPN6adN94EEB3lbLTAxMCEwCQYFKw4DAhoFAAQUMYGauv1K9ZCBtyCPMH9WO6e83g0ECEcVOG8Co3sbAg" +
        "IIAA=="
    private val servers = CopyOnWriteArrayList<SSLServerSocket>()
    private val received = CopyOnWriteArrayList<String>()

    @After fun tearDown() = servers.forEach { it.close() }

    private fun server(certificate: String): Pair<String, X509Certificate> {
        val keys = KeyStore.getInstance("PKCS12").apply { load(Base64.getDecoder().decode(certificate).inputStream(), "test".toCharArray()) }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "test".toCharArray()) }
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        val socket = tls.serverSocketFactory.createServerSocket(0, 10, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        servers += socket
        thread(isDaemon = true) {
            while (true) {
                val client = try { socket.accept() as SSLSocket } catch (_: java.io.IOException) { break }
                try {
                    client.use {
                        val first = it.inputStream.bufferedReader().readLine() ?: return@use
                        received += first
                        it.outputStream.write("HTTP/1.0 401 No\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
                    }
                } catch (_: java.io.IOException) {
                }
            }
        }
        return "127.0.0.1:${socket.localPort}" to keys.getCertificate(keys.aliases().nextElement()) as X509Certificate
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test fun lookingAtTheCertificateSendsNothing() = test {
        val (address, certificate) = server(one)
        val seen = NoirSyncApi.certificateOf(address)
        assertFalse(seen.trusted)
        assertEquals("https://$address/", seen.address)
        assertArrayEquals(certificate.encoded, seen.encoded)
        assertEquals("413D 6911 ECBB 2D12 AC06 134D 129F F74E 56A7 B936 DE59 BB1D CC15 3C80 3BCC 308D", NoirSyncApi.fingerprint(seen.encoded))
        assertTrue(received.toString(), received.isEmpty())
    }

    /** Trusts [certificate] like one of a public authority. */
    private fun trusting(certificate: X509Certificate): OkHttpClient {
        val roots = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("root", certificate) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).build()
    }

    @Test fun publicCertificateIsSecureOnlyForItsOwnAddress() = test {
        val (address, certificate) = server(named)
        val seen = NoirSyncApi.certificateOf(address, trusting(certificate))
        assertTrue(seen.trusted)
        assertArrayEquals(certificate.encoded, seen.encoded)
        received.clear()

        val (other, wrongName) = server(one)
        assertFalse(NoirSyncApi.certificateOf(other, trusting(wrongName)).trusted)
        assertTrue(received.toString(), received.isEmpty())
    }

    @Test fun confirmedCertificateWorksForAnyAddressOfTheServer() = test {
        val (address, certificate) = server(one)
        try {
            NoirSyncApi.connect(address, certificate.encoded).signIn("owner", "password")
            fail()
        } catch (answer: NoirHttpException) {
            assertEquals(401, answer.status)
        }
        assertEquals(1, received.size)
    }

    @Test fun passwordNeverReachesAnotherServer() = test {
        val (_, certificate) = server(one)
        val (other, _) = server(two)
        try {
            NoirSyncApi.connect(other, certificate.encoded).signIn("owner", "password")
            fail()
        } catch (_: SSLException) {
        }
        assertTrue(received.toString(), received.isEmpty())
    }
}
