package com.newoether.agora.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

private val INLINE = Regex("""\*\*(.+?)\*\*|`([^`\n]+)`|\[([^\]\n]+)]\((https?://[^)\s]+)\)""")
private val HEADING = Regex("""(?m)^#{1,6}\s+(.+)$""")
private val BULLET = Regex("""(?m)^(\s*)[-*]\s+""")
private val FENCE = Regex("""(?m)^```.*\n?""")

/**
 * Bold, code, lists and web links for the small panel. The chat's full renderer opens dialogs, and
 * those need an app window that the panel does not have.
 */
internal fun plainMarkdown(source: String, linkColor: Color, onLink: (String) -> Unit): AnnotatedString {
    val text = source.replace(FENCE, "").replace(HEADING, "**$1**").replace(BULLET, "$1• ").trim()
    return buildAnnotatedString {
        var end = 0
        for (match in INLINE.findAll(text)) {
            append(text, end, match.range.first)
            end = match.range.last + 1
            val (bold, code, label, address) = match.destructured
            when {
                bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
                code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
                else -> withLink(
                    LinkAnnotation.Clickable(address, TextLinkStyles(SpanStyle(linkColor))) { onLink(address) },
                ) { append(label) }
            }
        }
        append(text, end, text.length)
    }
}
