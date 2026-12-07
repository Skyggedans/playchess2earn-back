package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

/**
 * One open of a `/r/{tag}` link (EG-874), for the funnel's first stage.
 *
 * Deliberately nothing that names the visitor: no IP, no user agent, no
 * cookie — the country Cloudflare resolved, a device class and the referrer
 * are what the funnel needs, and the rest is personal data with no use here.
 * Like `referral_visits`, it is a display metric anyone can inflate by
 * scripting it; the payout never reads it.
 */
@Entity
@Table(
    name = "kickstarter_ref_clicks",
    indexes = [Index(name = "idx_kickstarter_ref_clicks_tag", columnList = "tag")],
)
class RefClick(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 64)
    val tag: String,
    /** ISO 3166-1 alpha-2, from `CF-IPCountry`; null when Cloudflare had none. */
    @Column(length = 2)
    val country: String? = null,
    @Column(name = "device_type", nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val deviceType: RefDeviceType,
    @Column(length = 500)
    val referrer: String? = null,
) : AbstractEntity()

/** What kind of device opened a link, read from its user agent. */
enum class RefDeviceType {
    DESKTOP,
    MOBILE,
    TABLET,
    BOT,
    UNKNOWN,
    ;

    companion object {
        private val BOTS = Regex("bot|crawl|spider|slurp|facebookexternalhit|preview|curl|wget", RegexOption.IGNORE_CASE)
        private val TABLETS = Regex("ipad|tablet|kindle|silk|playbook|android(?!.*mobile)", RegexOption.IGNORE_CASE)
        private val MOBILES = Regex("mobile|iphone|ipod|android|blackberry|opera mini|iemobile", RegexOption.IGNORE_CASE)

        fun of(userAgent: String?): RefDeviceType =
            when {
                userAgent.isNullOrBlank() -> UNKNOWN
                BOTS.containsMatchIn(userAgent) -> BOT
                TABLETS.containsMatchIn(userAgent) -> TABLET
                MOBILES.containsMatchIn(userAgent) -> MOBILE
                else -> DESKTOP
            }
    }
}

interface RefClickRepository : JpaRepository<RefClick, Long> {
    @Query("select new com.playchess2earn.chess.kickstarter.TagCount(c.tag, count(c)) from RefClick c group by c.tag")
    fun countGroupedByTag(): List<TagCount>
}
