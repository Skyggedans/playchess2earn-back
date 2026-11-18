package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate

/**
 * Where on the platform a brand was shown, as the client names it on the wire.
 *
 * A closed set: an id the server does not know is dropped, not stored, so a
 * client cannot grow the table with placements nobody sells.
 */
enum class SponsorBeaconPlacement(
    val wire: String,
) {
    /** The brand band that opens a sponsored event's header. */
    TOURNAMENT_HERO("tournamentHero"),

    /** The brand's own card in the tournament rail, beside the boards. */
    TOURNAMENT_CARD("tournamentCard"),

    /** The brand's band over its sponsored group in the lobby schedule. */
    LOBBY_ROW("lobbyRow"),

    /** A sponsor's winner badge on a champion's profile. */
    WINNER_BADGE("winnerBadge"),

    /** The brand's public page. */
    SPONSOR_PAGE("sponsorPage"),
    ;

    companion object {
        fun fromWire(id: String): SponsorBeaconPlacement? = entries.firstOrNull { it.wire == id }
    }
}

/** What happened to a placement: it was drawn, or somebody followed it. */
enum class SponsorBeaconKind(
    val wire: String,
) {
    IMPRESSION("impression"),
    CLICK("click"),
    ;

    companion object {
        fun fromWire(id: String): SponsorBeaconKind? = entries.firstOrNull { it.wire == id }
    }
}

/**
 * One day's count of one kind of beacon on one placement of one brand.
 *
 * An aggregate, not a log: nothing about the viewer is stored, not even the
 * hashed key the repeat filter uses — that lives in Redis for its window and
 * expires there. A row is opened by the first beacon of the day and bumped in
 * place by every later one (`SponsorPlacementStatRepository.increment`).
 *
 * Nothing gates money on this. Like the page opens it is inflatable by anybody
 * willing to script it, which is the accepted trade for a display metric.
 */
@Entity
@Table(
    name = "sponsor_placement_stats",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_sponsor_placement_stats",
            columnNames = ["sponsor_id", "placement", "kind", "day"],
        ),
    ],
)
class SponsorPlacementStat(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "sponsor_id", nullable = false)
    val sponsorId: Long,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    val placement: SponsorBeaconPlacement,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val kind: SponsorBeaconKind,
    @Column(nullable = false)
    val day: LocalDate,
    @Column(nullable = false)
    val total: Long = 0,
) : AbstractEntity()
