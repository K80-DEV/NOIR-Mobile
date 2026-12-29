package com.newoether.agora.phone

import android.content.Intent
import com.newoether.agora.assistant.AppSender
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Finishes a message that NOIR itself just opened in another app: it checks that the text is in the
 * field, presses Send and checks that the field is empty again. It touches nothing else.
 */
internal class PhoneAppSender(
    private val done: () -> Unit = {},
    /** The background screen with the chat open on it, or null. The second one closes it again. */
    private val behind: suspend (Intent, String) -> Pair<PhoneDevice, () -> Unit>? = { _, _ -> null },
    /** Null while Phone Use is not set up, is in use by a chat, or may not touch that app. */
    private val device: suspend (packageName: String) -> PhoneDevice?,
) : AppSender {
    override suspend fun send(packageName: String, text: String, filled: Boolean): AppSender.Result {
        val phone = device(packageName) ?: return AppSender.Result.UNAVAILABLE
        return try {
            press(phone, packageName, text, filled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AppSender.Result.NOT_SENT
        } finally {
            done()
        }
    }

    override suspend fun hidden(intent: Intent, packageName: String, text: String, filled: Boolean): AppSender.Result {
        var close = {}
        return try {
            val (phone, end) = behind(intent, packageName) ?: return AppSender.Result.UNAVAILABLE
            close = end
            press(phone, packageName, text, filled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Nothing was pressed yet: [press] tells what happens after that.
            AppSender.Result.NOT_SENT
        } finally {
            close()
            done()
        }
    }

    private suspend fun press(phone: PhoneDevice, app: String, text: String, filled: Boolean): AppSender.Result {
        val wanted = squeeze(text)
        fun holds(elements: List<PhoneElement>) = elements.any { it.node.editable && squeeze(it.node.text) == wanted }
        if (!filled) {
            val field = wait(phone, app) { elements -> elements.filter { it.node.editable && it.node.enabled }.singleOrNull() } ?: return AppSender.Result.NOT_SENT
            phone.tap(field.box.centerX(), field.box.centerY(), 60)
            wait(phone, app) { elements -> elements.firstOrNull { it.node.editable && it.node.focused } } ?: return AppSender.Result.NOT_SENT
            phone.type(text)
        }
        val send = wait(phone, app) { elements -> if (holds(elements)) sendButton(elements) else null } ?: return AppSender.Result.NOT_SENT
        // From here on it may be out, and only a cleared field or a closed app shows it.
        return try {
            phone.tap(send.box.centerX(), send.box.centerY(), 60)
            if (wait(phone, app, 4_000, closes = true) { elements -> true.takeIf { !holds(elements) } } == true) AppSender.Result.SENT
            else AppSender.Result.UNCLEAR
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            AppSender.Result.UNCLEAR
        }
    }

    private suspend fun <T : Any> wait(phone: PhoneDevice, app: String, time: Long = 10_000, closes: Boolean = false, find: (List<PhoneElement>) -> T?): T? {
        var waited = 0L
        var away = 0
        while (waited < time) {
            val found = try {
                val view = phone.view()
                val (width, height) = phone.dimensions()
                if ((view.packageName ?: phone.foreground()) == app) {
                    away = 0
                    find(phoneElements(view, width, height))
                } else {
                    // A mail app closes its editor after sending. Twice, so that a passing window does not count.
                    if (closes && ++away >= 2) find(emptyList()) else null
                }
            } catch (error: PhoneFailure) {
                if (error.code.startsWith("permission_lost")) throw error
                null
            }
            if (found != null) return found
            delay(300)
            waited += 300
        }
        return null
    }

    internal companion object {
        private val WORDS = setOf("send", "send sms", "send message", "senden", "nachricht senden", "enviar", "enviar mensaje", "enviar mensagem",
            "envoyer", "отправить", "gửi", "送信", "보내기", "전송", "发送", "傳送", "发送信息", "إرسال")

        private fun squeeze(text: String) = text.filterNot { it.isWhitespace() || it.category == CharCategory.FORMAT }

        /** The one button called Send, by the app's own name for it or by its label. */
        fun sendButton(elements: List<PhoneElement>): PhoneElement? {
            val buttons = elements.filter { (it.node.clickable || it.role == "button") && it.node.enabled && !it.node.editable }
            return buttons.filter { it.id == "send" || it.id == "conversation send" || it.id == "send message" }.singleOrNull()
                ?: buttons.filter { it.label.lowercase() in WORDS }.singleOrNull()
        }
    }
}
