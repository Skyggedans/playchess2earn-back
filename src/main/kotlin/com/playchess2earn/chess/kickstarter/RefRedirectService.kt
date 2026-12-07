package com.playchess2earn.chess.kickstarter

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** What `/r/{tag}` is told about the visitor — and all it keeps. */
data class RefRequest(
    val country: String? = null,
    val userAgent: String? = null,
    val referrer: String? = null,
)

/**
 * `/r/{tag}` (EG-874): logs the click, then says where to send the visitor.
 *
 * Before launch that is our own landing with the tag, so the visitor can ask to
 * be told at launch and the subscription keeps who sent them; once the
 * campaign is on Kickstarter it is the campaign URL with `?ref=`, which
 * Kickstarter attributes to the custom referral tag of the same name. An
 * unknown tag is sent on without a ref and logs nothing — a typo must not
 * mint a tag. A live campaign whose URL is not typed in yet still lands here.
 */
@Service
class RefRedirectService(
    private val tags: KickstarterRefTagRepository,
    private val clicks: RefClickRepository,
    private val campaign: KickstarterCampaignService,
) {
    @Transactional
    fun redirect(
        rawTag: String,
        request: RefRequest,
    ): String {
        val tag = rawTag.trim().lowercase()
        val known = tag.length <= MAX_TAG_LENGTH && tags.existsByTag(tag)

        if (known) {
            val _ =
                clicks.save(
                    RefClick(
                        tag = tag,
                        country = countryOf(request.country),
                        deviceType = RefDeviceType.of(request.userAgent),
                        referrer = request.referrer?.take(MAX_REFERRER_LENGTH)?.ifBlank { null },
                    ),
                )
        }

        return targetFor(if (known) tag else null)
    }

    /** Where a link with [tag] (null: no ref) goes right now. */
    @Transactional(readOnly = true)
    fun targetFor(tag: String?): String {
        val current = campaign.current()
        val url = current.kickstarterUrl

        if (!current.status.isOnKickstarter || url == null) {
            return if (tag == null) LANDING else "$LANDING?ref=${encode(tag)}"
        }

        if (tag == null) return url

        return url + (if ('?' in url) "&" else "?") + "ref=${encode(tag)}"
    }

    private fun countryOf(header: String?): String? =
        header
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 2 && it.all(Char::isLetter) && it != "XX" }

    private fun encode(tag: String): String = URLEncoder.encode(tag, StandardCharsets.UTF_8)

    private companion object {
        const val LANDING = "/kickstarter"
        const val MAX_TAG_LENGTH = 64
        const val MAX_REFERRER_LENGTH = 500
    }
}
