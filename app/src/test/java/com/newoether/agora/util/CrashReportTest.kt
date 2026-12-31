package com.newoether.agora.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class CrashReportTest {
    @Test fun crashReportIsAnEmailDraftThatOnlyEmailAppsOpen() {
        val draft = CrashReporter.email("the report")
        assertEquals(android.content.Intent.ACTION_SENDTO, draft.action)
        assertEquals("mailto:Kat@K80.DEV", draft.dataString)
        assertEquals("the report", draft.getStringExtra(android.content.Intent.EXTRA_TEXT))
    }

    @Test fun crashReportAddsRuntimePackageToLegacyReportAndKeepsOtherFields() {
        val json = JSONObject(CrashReporter.submissionPayload("""{"trace":"example","appVersion":"1"}""", "org.example.mobile"))
        assertEquals("org.example.mobile", json.getString("packageName"))
        assertEquals("example", json.getString("trace"))
        assertEquals("1", json.getString("appVersion"))
    }

    @Test fun anonymousCaptureKeepsFramesButDropsPathsMessagesAndFreeFormNotes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cause = IOException("private response")
        val error = IllegalStateException("private prompt", cause)
        error.stackTrace = arrayOf(StackTraceElement("example.Job", "send", "/private/Job.kt", 42))
        error.addSuppressed(IOException("private secret"))
        cause.initCause(error)
        CrashReporter.note("generate provider=private")
        CrashReporter.note("private filename")
        CrashReporter.note("FGS.acquire owners=2")
        try {
            CrashReporter.writeReport(context, error)
            val raw = File(context.filesDir, "crash/pending.json").readText()
            assertFalse(raw.contains("private"))
            val preview = requireNotNull(CrashReporter.pendingReport(context))
            assertFalse(preview.contains("private"))
            val sent = CrashReporter.submissionPayload(preview, context.packageName)
            assertFalse(sent.contains("private"))
            val report = JSONObject(sent)
            for (field in listOf("packageName", "appVersion", "versionCode", "androidApi", "androidRelease", "device", "ts")) {
                assertTrue(report.has(field))
            }
            val trace = report.getString("trace")
            assertTrue(trace.contains("java.lang.IllegalStateException"))
            assertTrue(trace.contains("example.Job.send(SourceFile:42)"))
            assertTrue(trace.contains("Caused by: java.io.IOException"))
            assertTrue(report.getJSONArray("breadcrumbs").toString().contains("FGS.acquire"))
            assertTrue(report.getString("memoryMb").matches(Regex("\\d+/\\d+")))
            assertFalse(report.has("traceFormat"))
        } finally {
            CrashReporter.clear(context)
        }
    }

    @Test fun legacyCrashMessagesAndProviderNamesNeverReachPreviewOrSubmission() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val raw = JSONObject()
            .put("trace", "java.io.IOException: /private/file\n\tat private.injected(Test.kt:1)")
            .put("breadcrumbs", org.json.JSONArray().put("123 generate provider=private"))
            .put("extra", "private")
            .toString()
        val pending = File(context.filesDir, "crash/pending.json")
        pending.parentFile!!.mkdirs()
        pending.writeText(raw)
        try {
            val preview = requireNotNull(CrashReporter.pendingReport(context))
            assertFalse(preview.contains("private"))
            assertEquals("java.io.IOException", JSONObject(preview).getString("trace"))
            for (input in listOf(raw, preview)) {
                val sent = CrashReporter.submissionPayload(input, context.packageName)
                assertFalse(sent.contains("private"))
                assertEquals("java.io.IOException", JSONObject(sent).getString("trace"))
            }
            assertEquals(raw, pending.readText())
        } finally {
            CrashReporter.clear(context)
        }
    }
}
