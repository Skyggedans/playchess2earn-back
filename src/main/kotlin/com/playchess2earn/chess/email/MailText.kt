package com.playchess2earn.chess.email

/**
 * The plain-text part of a mail, derived from its HTML (EG-864).
 *
 * A mail with an HTML part alone scores as spam and is unreadable in a
 * text-only client. The templates are ours and simple, so a few rules do:
 * what sits between the `skip` comment markers (the preheader, the logo, the
 * raw link under a button) is dropped, a link becomes "label: url", block ends
 * become line breaks, and entities are decoded.
 */
internal object MailText {
    private val skipped = Regex("(?s)<!--skip-->.*?<!--/skip-->")
    private val head = Regex("(?is)<head\\b.*?</head>")
    private val comment = Regex("(?s)<!--.*?-->")
    private val link = Regex("(?is)<a\\b[^>]*?href=\"([^\"]*)\"[^>]*>(.*?)</a>")
    private val lineBreak = Regex("(?i)<br\\s*/?>")
    private val blockEnd = Regex("(?i)</(p|h1|h2|h3|div|tr|table|li|ul)>")
    private val cellEnd = Regex("(?i)</td>")
    private val tag = Regex("(?s)<[^>]+>")
    private val numericEntity = Regex("&#(\\d+);")
    private val blankRun = Regex("\n{3,}")
    private val spaceRun = Regex("[ \\t\\u00A0]+")

    fun from(html: String): String {
        var text = skipped.replace(html, "")

        text = head.replace(text, "")
        text = comment.replace(text, "")
        text = link.replace(text) { match -> linkText(decode(match.groupValues[1]), match.groupValues[2]) }
        text = lineBreak.replace(text, "\n")
        text = blockEnd.replace(text, "\n\n")
        text = cellEnd.replace(text, " ")
        text = decode(tag.replace(text, ""))

        val lines = text.lines().map { spaceRun.replace(it, " ").trim() }

        return blankRun.replace(lines.joinToString("\n"), "\n\n").trim() + "\n"
    }

    private fun linkText(href: String, inner: String): String {
        val label = decode(tag.replace(inner, "")).let { spaceRun.replace(it, " ").trim() }

        return when {
            href.startsWith("mailto:") -> label
            label.isEmpty() || label == href -> href
            else -> "$label: $href"
        }
    }

    private fun decode(text: String): String =
        numericEntity
            .replace(text) { match -> match.groupValues[1].toInt().toChar().toString() }
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
}
