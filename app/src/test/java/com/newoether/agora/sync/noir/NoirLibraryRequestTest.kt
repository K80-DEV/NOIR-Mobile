package com.newoether.agora.sync.noir

import com.newoether.agora.data.FaceKind
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real addresses: what the app may ask a server for depends on them. */
class NoirLibraryRequestTest {
    private val asked = mutableListOf<HttpUrl>()
    private var answer = "{}"
    private val api = NoirSyncApi::class.java.getDeclaredConstructor(HttpUrl::class.java, OkHttpClient::class.java)
        .apply { isAccessible = true }
        .newInstance(
            "https://noir.example/home/".toHttpUrl(),
            OkHttpClient.Builder().addInterceptor { chain ->
                asked += chain.request().url
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(answer.toResponseBody("application/json".toMediaType())).build()
            }.build(),
        )

    @Test fun theAppAsksForSkillsAndFace() = runBlocking {
        answer = """{"revision":"r","entries":{},"skills":true,"skill_bytes":262144,"face":true}"""
        assertTrue(api.library().run { skills && face && skillBytes == 262144 })
        // An older server does not name what it does not know.
        answer = """{"revision":"r","entries":{}}"""
        assertTrue(api.library().run { !skills && !face && skillBytes == 65536 })
        assertEquals("https://noir.example/home/api/mobile-sync/v1/library?skills=1&face=1&harness=1", asked.first().toString())
    }

    @Test fun aPictureHasAnAddressOfItsOwn() = runBlocking {
        answer = """{"sha256":"ab"}"""
        assertEquals("ab", api.faceFile(FaceKind.PICTURE).sha256)
        api.sendFaceFile(FaceKind.PICTURE, byteArrayOf(1), "cd")
        api.removeFaceFile(FaceKind.PICTURE)
        assertEquals(answer, api.fetchFaceFile(FaceKind.PICTURE).decodeToString())
        assertEquals(listOf(null, null, "gone=1", "file=1"), asked.map { it.query })
        assertEquals(setOf("/home/api/mobile-sync/v1/face/picture"), asked.map { it.encodedPath }.toSet())
    }

    @Test fun aPatchNamesOnlyWhatTheServerKnows() = runBlocking {
        val patch = NoirLibraryPatch("r", emptyMap())
        for ((skills, face) in listOf(false to false, true to false, false to true, true to true)) api.patchLibrary(patch, skills, face)
        assertEquals(listOf(null, "skills=1", "face=1", "skills=1&face=1"), asked.map { it.query })
        assertEquals(setOf("/home/api/mobile-sync/v1/library"), asked.map { it.encodedPath }.toSet())
    }
}
