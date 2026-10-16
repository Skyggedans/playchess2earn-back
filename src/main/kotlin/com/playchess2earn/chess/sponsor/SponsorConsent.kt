package com.playchess2earn.chess.sponsor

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
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * A record that one person agreed to one brand receiving one thing about them.
 *
 * This is the only place on the platform where a player's personal data is
 * handed to a third party, and, for the newsletter, the only one where they
 * are paid for agreeing. Everything unusual about this class follows from
 * that. A prize winner letting the brand name them (EG-604) is recorded the
 * same way and paid for by nobody.
 *
 * ### The wording is snapshotted, not referenced
 *
 * [textVersion] and [text] are what was on screen at the moment of granting.
 * A brand that edits its blurb afterwards must not retroactively change what
 * two thousand people agreed to — the same snapshot doctrine `SponsorFunding`
 * applies to a brand's mark, applied to something that matters more.
 *
 * ### What is shared is enumerated, not described
 *
 * [purpose] is a closed enum and [shares] names the exact fields that leave.
 * "Marketing" is not a purpose anybody can consent to, because nobody can tell
 * from it what they are agreeing to.
 *
 * ### Withdrawal is a column, not a delete
 *
 * [withdrawnAt] is set and the row stays. Deleting it would destroy the
 * evidence that consent was ever given, which is the thing a regulator asks
 * for — and would also lose the record that it was later taken back.
 *
 * The reward already paid stays paid. That is stated in the mission copy, and
 * it is the mitigation for the obvious objection to paying for consent at all:
 * if withdrawing cost a player money, their consent was never freely given.
 *
 * ### What this class does not settle
 *
 * Whether paying for consent leaves it "freely given" under the GDPR is a
 * question for a lawyer, not for this file. The machinery is here and the
 * feature ships behind `sponsor.consent-missions-enabled`, off by default,
 * so the answer can be no.
 */
@Entity
@Table(
    name = "sponsor_consents",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_sponsor_consents_purpose",
            columnNames = ["user_id", "sponsor_id", "purpose"],
        ),
    ],
    indexes = [Index(name = "idx_sponsor_consents_user", columnList = "user_id")],
)
class SponsorConsent(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    /**
     * A plain scalar with no FK, like [SponsorAuditEvent]'s: the record has to
     * outlive a CLOSED brand, because what somebody agreed to does not stop
     * having happened when the company goes away.
     */
    @Column(name = "sponsor_id", nullable = false)
    val sponsorId: Long,

    @Column(name = "campaign_id")
    val campaignId: Long? = null,

    @Column(name = "mission_id")
    val missionId: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val purpose: SponsorConsentPurpose,

    /** Exactly which fields leave, comma-separated. Never "marketing". */
    @Column(nullable = false, length = 200)
    val shares: String,

    /** The wording shown at the moment of granting, verbatim. */
    @Column(nullable = false, length = 2000)
    val text: String,

    @Column(name = "text_version", nullable = false, length = 40)
    val textVersion: String,

    @Column(name = "granted_at", nullable = false)
    val grantedAt: Date = Date(),

    /** Set when the player takes it back. The row stays either way. */
    @Column(name = "withdrawn_at")
    val withdrawnAt: Date? = null,

    /**
     * How the grant reached us — the surface and the client that sent it.
     * Not an IP: this proves a consent happened, it does not track anybody.
     */
    @Column(length = 200)
    val evidence: String? = null,
) : AbstractEntity() {
    val isActive: Boolean get() = withdrawnAt == null
}

fun SponsorConsent.copy(withdrawnAt: Date? = this.withdrawnAt): SponsorConsent = SponsorConsent(
    id = this.id,
    userId = this.userId,
    sponsorId = this.sponsorId,
    campaignId = this.campaignId,
    missionId = this.missionId,
    purpose = this.purpose,
    shares = this.shares,
    text = this.text,
    textVersion = this.textVersion,
    grantedAt = this.grantedAt,
    withdrawnAt = withdrawnAt,
    evidence = this.evidence,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}

/**
 * What a brand may ask for.
 *
 * A closed enum for the same reason [MissionTemplate] is one: a free-text
 * purpose is a purpose nobody can consent to, because nobody can tell from it
 * what they agreed to. Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_consents.purpose` CHECK constraint (V143 is the latest) — and a
 * look at whether the new one needs different copy.
 */
enum class SponsorConsentPurpose {
    /** The brand may e-mail the player about its own products. A paid mission. */
    NEWSLETTER,

    /**
     * A prize winner of the brand's event lets it show them on a winner badge
     * (EG-604). Not paid for, and not a mission.
     */
    WINNER_BADGE,

    /**
     * A prize winner of the brand's event lets it name them in its own posts
     * and press (EG-604). Not paid for, and not a mission.
     */
    NAME_IN_MEDIA,
    ;

    /** The fields that leave, named so the player can read them. */
    val shares: String get() = when (this) {
        NEWSLETTER -> "email,nickname"
        WINNER_BADGE -> "nickname,avatar,placing"
        NAME_IN_MEDIA -> "nickname,placing"
    }
}
