package com.newoether.agora.assistant

import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.ShellActionDetail
import com.newoether.agora.viewmodel.ShellConfirmationController
import java.text.Normalizer
import java.util.Locale

/** Something the chat waits for, shown in the panel with one button per option. */
internal data class AssistantQuestion(
    val id: Long,
    val kind: Kind,
    val text: String,
    val options: List<String>,
    val several: Boolean = false,
) {
    enum class Kind {
        /** May the chat use other apps? Allow, always, or no. */
        PHONE,

        /** May this command run? Only a tap answers it: a misheard word must not. */
        COMMAND,

        /** NOIR's own yes or no question. The first option is yes and the last one no. */
        CONFIRM,

        /** A question of the model. Any answer will do. */
        OPEN,
    }

    /** What is read out. */
    val spoken: String get() = when {
        kind == Kind.COMMAND -> text.lineSequence().first()
        kind == Kind.OPEN && options.isNotEmpty() -> text.trim() + "\n" + options.joinToString(", ") + "?"
        else -> text
    }
}

internal data class AssistantAnswer(val choices: List<Int> = emptyList(), val text: String? = null)

/** The oldest open question of this chat, if there is one. */
internal fun openQuestion(
    conversationId: String?,
    command: ShellConfirmationController.PendingShellCommand?,
    requests: List<AskUserController.Request>,
    phoneOptions: List<String>,
): AssistantQuestion? {
    if (conversationId == null) return null
    if (command != null && command.conversationId == conversationId) {
        if (command.phone) return AssistantQuestion(command.id, AssistantQuestion.Kind.PHONE, command.summary, phoneOptions)
        val content = when (val detail = command.detail) {
            is ShellActionDetail.Write -> detail.content
            is ShellActionDetail.Edit -> detail.edits.joinToString("\n\n") { edit -> "− ${edit.oldString}\n+ ${edit.newString}" }
            null -> ""
        }
        val text = listOf(command.description, command.server, command.summary, content).filter { it.isNotBlank() }.joinToString("\n\n")
        return AssistantQuestion(command.id, AssistantQuestion.Kind.COMMAND, text, listOf(phoneOptions.first(), phoneOptions.last()))
    }
    return requests.firstOrNull { it.conversationId == conversationId }?.let {
        AssistantQuestion(
            it.id, if (it.confirm) AssistantQuestion.Kind.CONFIRM else AssistantQuestion.Kind.OPEN,
            it.question, it.options, it.allowMultiple,
        )
    }
}

private val YES = setOf(
    "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "allow", "send", "call", "confirm",
    "ja", "jawohl", "klar", "gerne", "erlauben", "senden", "schicken", "anrufen",
    "sí", "si", "claro", "vale", "permitir", "enviar", "llamar", "oui", "accord", "autoriser", "envoyer", "appeler",
    "sim", "pode", "ligar", "да", "ок", "конечно", "разрешить", "отправить", "отправь", "позвонить", "có", "vâng", "ừ", "được", "gửi", "gọi",
    "はい", "うん", "いいよ", "お願いします", "許可", "送信", "送って", "네", "예", "응", "그래", "좋아", "허용", "보내", "보내줘",
    "是", "是的", "好", "好的", "可以", "行", "允许", "允許", "发送", "傳送", "نعم", "أجل", "حسنا", "اسمح", "أرسل",
)
private val NO = setOf(
    "no", "nope", "don", "dont", "not", "never", "cancel", "stop", "wait", "nein", "nicht", "nee", "abbrechen", "stopp", "warte",
    "cancelar", "espera", "non", "annuler", "arrête", "não", "nao", "нет", "не", "отмена", "стоп", "không", "đừng", "hủy",
    "いいえ", "いや", "だめ", "ダメ", "やめて", "キャンセル", "아니", "아니요", "안돼", "취소", "하지마",
    "不", "不是", "不要", "不行", "不用", "取消", "لا", "إلغاء", "توقف",
)

/** Words around a yes or no that change nothing about it. */
private val AROUND = setOf("please", "it", "that", "do", "go", "ahead", "t", "s", "the", "thanks", "thank", "you", "bitte", "danke", "das", "es",
    "por", "favor", "gracias", "obrigado", "d", "il", "te", "plaît", "vous", "merci", "пожалуйста", "спасибо")

/** What [said] means as an answer, or null if it is something new to talk about. */
internal fun spokenAnswer(question: AssistantQuestion, said: String): AssistantAnswer? {
    if (question.kind == AssistantQuestion.Kind.COMMAND) return null
    fun words(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
    val words = words(said)
    if (words.isEmpty()) return null
    question.options.indexOfFirst { words(it) == words }.takeIf { it >= 0 }?.let { return AssistantAnswer(listOf(it)) }
    if (question.kind == AssistantQuestion.Kind.OPEN) return AssistantAnswer(text = said.trim())
    val clear = words.all { it in YES || it in NO || it in AROUND }
    return when {
        clear && words.any { it in NO } -> AssistantAnswer(listOf(question.options.lastIndex))
        clear && (words.any { it in YES } || words.containsAll(listOf("go", "ahead"))) -> AssistantAnswer(listOf(0))
        // Another wish than using the phone is a new turn. Elsewhere it says what should be different.
        question.kind == AssistantQuestion.Kind.PHONE -> null
        else -> AssistantAnswer(text = said.trim())
    }
}
