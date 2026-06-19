package com.playchess2earn.chess.chat


/**
 * Stable identifiers for SYSTEM chat messages. [code] is the wire value and the
 * client's i18n key; the client renders the localized string from it. [defaultText]
 * is the server-rendered fallback stored in `content`, shown when a client doesn't
 * recognise the code (version skew). Parameters interpolate as `{name}` placeholders.
 */
enum class ChatSystemCode(val code: String, val defaultText: String) {
    WAITING_FOR_OPPONENT("waitingForOpponent", "Waiting for an opponent to join…");

    fun render(params: Map<String, String>): String =
        params.entries.fold(defaultText) { text, (key, value) -> text.replace("{$key}", value) }
}
