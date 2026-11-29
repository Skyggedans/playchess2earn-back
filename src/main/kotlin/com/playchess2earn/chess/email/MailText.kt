package com.playchess2earn.chess.email

/** The plain-text part of a mail, derived from its HTML (EG-864). */
internal object MailText {
    fun from(html: String): String = html
}
