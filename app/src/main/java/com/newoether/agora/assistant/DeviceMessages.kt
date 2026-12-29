package com.newoether.agora.assistant

import com.newoether.agora.profile.Outgoing
import com.newoether.agora.profile.Signer
import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.newoether.agora.R
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.tool.LinkHistory
import com.newoether.agora.tool.linkChain
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The mail addresses in the name of an account. */
internal fun addressesIn(name: String) = name.split(' ', '(', ')', '<', '>', ',').filter { "@" in it }

/** Presses Send in another app after NOIR opened the chat there. */
internal fun interface AppSender {
    enum class Result { SENT, NOT_SENT, UNCLEAR, UNAVAILABLE }

    /** [filled] is false if the app only opened the chat and [text] still has to go into its field. */
    suspend fun send(packageName: String, text: String, filled: Boolean): Result

    /** The same on the background screen, if there is one, so that nothing comes up in front of the user. */
    suspend fun hidden(intent: Intent, packageName: String, text: String, filled: Boolean): Result = Result.UNAVAILABLE
}

/**
 * Calls and messages. Choosing NOIR as the assistant is the permission for both, so they normally
 * go out without another question, and the answer says to whom.
 */
internal class DeviceMessages(
    private val context: Context,
    private val contacts: DeviceContacts,
    private val sender: AppSender,
    private val question: DeviceQuestion,
    private val mail: DeviceMail? = null,
    val replies: DeviceReplies? = null,
    private val signer: Signer? = null,
    private val opened: () -> Unit = AssistantPanelSession::makeRoom,
) {
    suspend fun run(name: String, input: JSONObject, ctx: GenerationContext): String =
        when (name.removePrefix(DeviceToolProvider.PREFIX)) {
            "call" -> call(input, ctx)
            "message" -> message(input, ctx)
            "new_messages" -> replies?.read(input)
            else -> replies?.reply(input, ctx)
        } ?: "Error: replies are not set up."

    private fun start(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        opened()
    }

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun locked() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private suspend fun call(input: JSONObject, ctx: GenerationContext): String {
        val target = input.getString("number")
        val to = when (val result = contacts.resolve(target, email = false)) {
            is DeviceContacts.Resolved.Address -> result
            is DeviceContacts.Resolved.Failed -> return result.message
        }
        if (locked()) return LOCKED
        val who = who(to)
        val number = Uri.fromParts("tel", to.value, null)
        // Codes such as *21# change how the phone line works, so those only go to the dialer.
        if (!granted(Manifest.permission.CALL_PHONE) || to.value.any { it in "*#" }) {
            start(Intent(Intent.ACTION_DIAL, number))
            return "The dialer is open with $who. The user still has to press call."
        }
        question.refusal(ctx, listOf(target, to.name), to.value, R.string.assistant_ask_call, arrayOf(who), R.string.assistant_call)?.let { return it }
        start(Intent(Intent.ACTION_CALL, number))
        return "Calling $who."
    }

    private suspend fun message(input: JSONObject, ctx: GenerationContext): String {
        val target = input.getString("to")
        val typed = input.getString("text")
        if (typed.isBlank()) return "Error: the message is empty."
        val via = input.optString("via").lowercase(Locale.ROOT).trim().ifEmpty { if ("@" in target) "email" else "sms" }
        if (via !in setOf("sms", "email", "whatsapp") + CHATS.keys) {
            return "Error: via is sms, whatsapp, signal, telegram or email. For other apps use phone_do, if you have it."
        }
        val to = when (val result = contacts.resolve(target, email = via == "email")) {
            is DeviceContacts.Resolved.Address -> result
            is DeviceContacts.Resolved.Failed -> return result.message
        }
        if (via == "email" != ("@" in to.value)) return "Error: ${to.value} does not fit $via."
        if (locked()) return LOCKED
        if (via == "email") byAccount(to, typed, input, ctx)?.let { return it }
        val text = signed(typed, input, Outgoing(via, names = listOf(to.name, to.value)))
        // Everything that can fail comes before the question.
        val whatsApp = WHATSAPP.firstOrNull(::installed)
        if (via == "whatsapp" && whatsApp == null) return "Error: WhatsApp is not installed."
        val international = if (via == "whatsapp") contacts.international(to.value)
            ?: return "Error: WhatsApp needs the number with + and the country code." else ""
        val entry = CHATS[via]?.let { (_, mimeType) ->
            contacts.appEntry(to.id, mimeType) ?: return "Error: $via has no chat for ${who(to)} in the contacts. Use phone_do, if you have it, or sms."
        }
        question.refusal(ctx, listOf(target, to.name), to.value, R.string.assistant_ask_send, arrayOf(who(to), text), R.string.assistant_send)
            ?.let { return it }
        if (via == "sms" && granted(Manifest.permission.SEND_SMS)) sendSms(to.value, text)?.let { failed ->
            return if (failed.isEmpty()) "Sent to ${who(to)} by SMS." else "Error: the SMS was not sent ($failed)."
        }
        return inApp(
            when (via) {
                "email" -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(to.value)))
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf(to.value))
                    .putExtra(Intent.EXTRA_SUBJECT, input.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, text)
                "whatsapp" -> Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${international.filter(Char::isDigit)}?text=${Uri.encode(text)}"))
                    .setPackage(whatsApp)
                "sms" -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", to.value, null)).putExtra("sms_body", text)
                else -> CHATS.getValue(via).let { (app, mimeType) -> Intent(Intent.ACTION_VIEW).setDataAndType(entry, mimeType).setPackage(app) }
            },
            to, text, filled = entry == null,
        )
    }

    /** Null if no connected account can send. Then a mail app does it. */
    private suspend fun byAccount(to: DeviceContacts.Resolved.Address, typed: String, input: JSONObject, ctx: GenerationContext): String? {
        val all = mail?.accounts("").orEmpty()
        if (all.isEmpty()) return null
        val found = mail!!.accounts(input.optString("from"))
        val account = found.singleOrNull()
            ?: return "Error: say in from which account sends. Ask the user if it is not clear: ${all.joinToString { it.name }}."
        val text = signed(typed, input, Outgoing("email", addressesIn(account.name), listOf(to.name, to.value)))
        val subject = input.optString("subject").ifBlank { typed.trim().lineSequence().first().take(60) }
        question.refusal(
            ctx, listOf(input.getString("to"), to.name), to.value, R.string.assistant_ask_send, arrayOf(who(to), "$subject\n\n$text"),
            R.string.assistant_send, always = account.asks,
        )?.let { return it }
        return mail.send(account, to.value, subject, text) ?: "Sent to ${who(to)} from ${account.name}."
    }

    private suspend fun inApp(intent: Intent, to: DeviceContacts.Resolved.Address, text: String, filled: Boolean): String {
        val app = intent.`package` ?: context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        // Android's own list of apps to choose from is not the app that sends.
        val known = app != null && app != "android"
        // Some apps refuse the background screen. Then the user sees it happen. After Send was pressed it must not happen twice.
        val quiet = if (known) sender.hidden(intent, app!!, text, filled) else AppSender.Result.UNAVAILABLE
        if (quiet == AppSender.Result.SENT) return "Sent to ${who(to)}."
        if (quiet == AppSender.Result.UNCLEAR) return "Send was pressed for ${who(to)}, but it is not clear whether the message went out. Look before you send it again."
        start(intent)
        val result = if (known) sender.send(app!!, text, filled) else AppSender.Result.UNAVAILABLE
        return when {
            result == AppSender.Result.SENT -> "Sent to ${who(to)}."
            result == AppSender.Result.NOT_SENT ->
                "The chat with ${who(to)} is open, but the message was not sent. Look with phone_look, if you have it, or tell the user to press send."
            result == AppSender.Result.UNCLEAR ->
                "Send was pressed for ${who(to)}, but it is not clear whether the message went out. Look before you send it again."
            filled -> "The message to ${who(to)} is filled in. It is not sent yet; the user has to press send."
            else -> "The chat with ${who(to)} is open. The text is not in it yet, because Phone Use is not set up."
        }
    }

    private fun installed(name: String) = runCatching { context.packageManager.getPackageInfo(name, 0) }.isSuccess

    private suspend fun signed(text: String, input: JSONObject, to: Outgoing) =
        signer?.sign(text, to, input.optString("signoff").ifBlank { null }) ?: text

    private fun who(to: DeviceContacts.Resolved.Address) = if (to.name.isEmpty()) to.value else "${to.name} (${to.value})"

    /** Empty once the network took it, a reason if it did not, or null if this phone cannot send by itself. */
    private suspend fun sendSms(number: String, text: String): String? {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return null
        // With two SIM cards and no default, only the messaging app can ask which one.
        if (SmsManager.getDefaultSmsSubscriptionId() == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        @Suppress("DEPRECATION")
        val sms = (if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()) ?: return null
        val parts = sms.divideMessage(text)
        val action = "${context.packageName}.SMS_SENT.${UUID.randomUUID()}"
        val results = ArrayList<Int>()
        val done = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                results += resultCode
                if (results.size >= parts.size) done.complete(Unit)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(parts.indices.map {
                PendingIntent.getBroadcast(context, it, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)
            })
            sms.sendMultipartTextMessage(number, null, parts, sent, null)
            withTimeoutOrNull(SMS_WAIT_MS) { done.await() } ?: return "the network has not confirmed it; it may still go out"
            return results.firstOrNull { it != Activity.RESULT_OK }?.let { "code $it" }.orEmpty()
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    internal companion object {
        private const val SMS_WAIT_MS = 25_000L
        const val LOCKED = "Error: the phone is locked. The user has to unlock it first."
        private val WHATSAPP = listOf("com.whatsapp", "com.whatsapp.w4b")

        /** Messengers that put an entry of their own on a contact: their app and the kind of entry. */
        private val CHATS = mapOf(
            "signal" to ("org.thoughtcrime.securesms" to "vnd.android.cursor.item/vnd.org.thoughtcrime.securesms.contact"),
            "telegram" to ("org.telegram.messenger" to "vnd.android.cursor.item/vnd.org.telegram.messenger.android.profile"),
        )
    }
}

/**
 * Asks before something goes to another person, but only if the user wants that, or if it may not
 * have been their idea: a web page or a mail in the chat can tell the model to write to a stranger.
 */
internal class DeviceQuestion(
    private val conversations: ConversationRepository?,
    private val askUser: AskUserController,
    private val everyTime: () -> Boolean,
    private val text: (Int, Array<out Any>) -> String,
) {
    /** What to tell the model instead of doing it, or null to go on. */
    suspend fun refusal(
        ctx: GenerationContext, names: List<String>, address: String, message: Int, arguments: Array<out Any>, yes: Int, always: Boolean = false,
    ): String? {
        if (!always && !everyTime() && userNamed(ctx, names, address)) return null
        val allow = text(yes, emptyArray())
        val request = askUser.open(
            conversationId = ctx.conversationId,
            question = text(message, arguments),
            options = listOf(allow, text(R.string.assistant_do_not, emptyArray())),
            allowMultiple = false,
            blocking = true,
            runId = ctx.toolEffectIdentity?.runId,
            confirm = true,
        )
        val answer = try {
            askUser.awaitAnswers(listOf(request), QUESTION_MS).first()
        } finally {
            askUser.abandon(request.id)
        }
        if (answer.choices.singleOrNull() == allow) return null
        val typed = answer.text?.takeIf { it.isNotBlank() }?.let { " They said: $it" }.orEmpty()
        return (if (answer.answered) "Not done: the user did not want that." else "Not done: the user did not answer.") + typed
    }

    private suspend fun userNamed(ctx: GenerationContext, names: List<String>, address: String): Boolean {
        val store = conversations ?: return true
        val id = ctx.conversationId ?: return true
        val history = try {
            LinkHistory().apply { linkChain(store, id).forEach { (messages, child) -> add(messages, child) } }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        return !history.outside || named(history.typed.toString(), names, address)
    }

    internal companion object {
        const val QUESTION_MS = 300_000L

        /** Whether [typed] mentions this person by a part of their name, or their number or address. */
        fun named(typed: String, names: List<String>, address: String): Boolean {
            fun words(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length >= 2 }
            val said = words(typed).toSet()
            val digits = address.filter(Char::isDigit).takeLast(9)
            return names.filterNot { name -> name.any { it.isDigit() } || "@" in name }.any { name -> words(name).any { it in said } } ||
                "@" in address && address.lowercase(Locale.ROOT) in typed.lowercase(Locale.ROOT) ||
                digits.length >= 6 && digits in typed.filter(Char::isDigit)
        }
    }
}
