package com.playchess2earn.chess.shared.i18n

import java.util.Locale

/**
 * The languages the site is offered in, the one list the server reads a
 * caller's language tag against (EG-803).
 *
 * The post-game recap is written once per round and language and kept, and
 * the coach answers in the language asked for: both are model calls a public
 * query string decides, so only these ten are ever written and anything else
 * reads as English. A new site language is one entry here.
 */
object SiteLanguages {
    const val DEFAULT = "en"

    /** In the order the client's language menu lists them. */
    val SUPPORTED: List<String> = listOf("en", "zh", "es", "ar", "pt", "id", "fr", "ja", "ru", "de")

    /**
     * The site language a tag belongs to: its primary subtag, so `pt-BR` is
     * `pt` and `zh-Hans` or `zh_CN` is `zh`, case and blanks aside. A tag the
     * site is not offered in, junk and nothing at all are [DEFAULT].
     */
    fun of(tag: String?): String {
        val primary =
            tag
                ?.trim()
                ?.substringBefore('-')
                ?.substringBefore('_')
                ?.lowercase(Locale.ROOT)

        return primary?.takeIf { it in SUPPORTED } ?: DEFAULT
    }
}
