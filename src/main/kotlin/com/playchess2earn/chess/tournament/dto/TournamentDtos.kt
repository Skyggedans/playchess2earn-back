package com.playchess2earn.chess.tournament.dto

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.TournamentPrizeModel
import com.playchess2earn.chess.tournament.TournamentRecordingMode
import com.playchess2earn.chess.tournament.TournamentRequirementKey
import com.playchess2earn.chess.tournament.TournamentSource
import com.playchess2earn.chess.tournament.TournamentStatus
import com.playchess2earn.chess.tournament.TournamentVisibility
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/**
 * One tournament as a row in the lobby schedule.
 *
 * Carries only what a row and its expanded detail panel render. Notably absent:
 * the invite token, the organizer's balance, and anything about other players —
 * the lobby is public, so everything here is safe for a guest to see.
 */
data class TournamentCardDto(
    val id: String,
    val name: String,
    val slug: String,
    val visibility: TournamentVisibility,
    val status: TournamentStatus,
    val source: TournamentSource,
    val variant: GameVariant,
    val speed: Speed,
    val timeLimit: GameTimeLimit,
    val timeBaseMs: Int,
    val timeIncrementMs: Int,
    val startsAt: Long,
    val endsAt: Long,
    val durationMins: Int,
    val playerCount: Long,
    val maxPlayers: Int,
    val prizeModel: TournamentPrizeModel,
    val entryFee: BigDecimal,
    /** Pool as it stands now: fund or entries so far, plus any sponsor boost. */
    val prizePool: BigDecimal,
    val prizes: List<BigDecimal>,
    val ratingMin: Int?,
    val ratingMax: Int?,
    val minReputation: Int,
    val recordingMode: TournamentRecordingMode,
    val rated: Boolean,
    /** An event for junior players (EG-602). */
    val youth: Boolean,
    /** [youth] and [rated] read as one chip: YOUTH, else RATED, else CASUAL. */
    val eventClass: EventClass,
    val sponsorName: String?,
    val sponsorAccent: String?,
    /** Set only for a registered brand, so the row can link to its page. */
    val sponsorSlug: String?,
    /** Whether the viewer is registered. Always false for a guest. */
    val joined: Boolean,
    /**
     * Whether the viewer asked to be reminded without entering. Always false
     * for a guest, and independent of [joined] -- an entrant is reminded either
     * way, so the two are not alternatives.
     */
    val reminded: Boolean = false,
    val serverNow: Long,
)

/** A page of schedule rows. */
data class TournamentPageDto(
    val items: List<TournamentCardDto>,
    val total: Long,
    val page: Int,
    val size: Int,
)

/** One `(speed, time control)` bucket inside a calendar day. */
data class TournamentDayBucketDto(
    val speed: Speed,
    val timeBaseMs: Int,
    val timeIncrementMs: Int,
    val count: Long,
)

/**
 * One day of the month calendar — also the week timeline's column head.
 * [date] is an ISO local date in UTC; the client re-buckets into its own
 * timezone, which is why the server never does timezone arithmetic.
 */
data class TournamentDayDto(
    val date: String,
    val total: Long,
    val bySpeed: List<TournamentDayBucketDto>,
    val joined: Boolean,
    val sponsored: Boolean,
)

/** The organizer, as the tournament page shows them. */
data class TournamentOrganizerDto(
    /** So the page can link the name to a profile rather than print it. */
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
)

/** One paying place in the prize ladder. */
data class TournamentPrizePlaceDto(
    val place: Int,
    val amount: BigDecimal,
    /** The sponsor's share of [amount], for the "boosted" strike-through. */
    val sponsorBoost: BigDecimal,
    /** Filled in only once the tournament has settled. */
    val winnerNickname: String?,
    /** Same, and for the same reason the organizer carries one. */
    val winnerUserId: Long?,
    val paid: Boolean,
)

/** The money side of a tournament. */
data class TournamentPrizeDto(
    val model: TournamentPrizeModel,
    val pool: BigDecimal,
    val entryFee: BigDecimal,
    val rakeBps: Int,
    val places: List<TournamentPrizePlaceDto>,
    val sponsorBoost: BigDecimal,
    /** Whether the money is still held rather than paid out. */
    val escrowed: Boolean,
    val paidOut: Boolean,
    /**
     * Set on a create response whose money model was not the one asked for.
     *
     * Paid tournaments are switched off by configuration, and a request for one
     * is downgraded to free rather than refused — a client reading
     * `GET /tournaments/config` never offers the option, and a stale tab must
     * not become an error page. But the organizer was still handed something
     * other than what they asked for, and until now nothing said so.
     */
    val downgradedFromPaid: Boolean = false,
)

/** The viewer's own standing, split out of the shared standings payload. */
data class TournamentMeDto(
    val joined: Boolean,
    val status: com.playchess2earn.chess.tournament.TournamentPlayerStatus?,
    /** Placement by rating before the first game is played. */
    val seed: Int?,
    val rank: Int?,
    val points: Int,
    val gamesPlayed: Int,
    val onFire: Boolean,
    val prize: BigDecimal,
    /**
     * Points still needed to reach the last paying place. Null when the
     * tournament pays nothing, or when the viewer is already in the zone.
     */
    val pointsToPrizeZone: Int?,
    /**
     * Places gained since the viewer's last finished game — positive is upward.
     * Null before the tournament starts and before the first game finishes,
     * when there is no previous position to have moved from.
     */
    val rankDelta: Int?,
    /**
     * Rough odds of finishing in the money, 0-100. An estimate, and labelled as
     * one in the interface — see [TournamentPrizeChance] for the model and for
     * what it knowingly ignores. Null when the event pays nothing, has not
     * started, or is over.
     */
    val prizeChance: Int?,
    /**
     * The same estimate with the next game already won.
     *
     * The design asks the question that way round — "win this one and you are
     * at N%" — because that is the number a player can act on. Same model,
     * same caveats, and null in exactly the same cases.
     */
    val prizeChanceIfWin: Int?,
)

/** Everything the tournament page needs for its header, timeline and CTA. */
data class TournamentDetailDto(
    val id: String,
    val name: String,
    val slug: String,
    val visibility: TournamentVisibility,
    val status: TournamentStatus,
    val source: TournamentSource,
    val organizer: TournamentOrganizerDto,
    val variant: GameVariant,
    val speed: Speed,
    val timeLimit: GameTimeLimit,
    val timeBaseMs: Int,
    val timeIncrementMs: Int,
    val startsAt: Long,
    val endsAt: Long,
    val durationMins: Int,
    val lateJoinUntil: Long?,
    val playerCount: Long,
    val maxPlayers: Int,
    val minPlayers: Int,
    val boardsLive: Long,
    val rated: Boolean,
    /** An event for junior players (EG-602). */
    val youth: Boolean,
    /** [youth] and [rated] read as one chip: YOUTH, else RATED, else CASUAL. */
    val eventClass: EventClass,
    val allowVoice: Boolean,
    val recordingMode: TournamentRecordingMode,
    val clubOnly: Boolean,
    val minGamesPlayed: Int,
    val minReputation: Int,
    val ratingMin: Int?,
    val ratingMax: Int?,
    val prize: TournamentPrizeDto,
    val sponsorName: String?,
    val sponsorLogoUrl: String?,
    val sponsorAccent: String?,
    /** Set only for a registered brand, so the header can link to its page. */
    val sponsorSlug: String?,
    /**
     * The brand's own words, read as they are today rather than snapshotted
     * with the kit. Null for a credit-only sponsor or a brand that wrote none.
     */
    val sponsorAbout: String?,
    /** Present only for the organizer, so they can share the private link. */
    val inviteToken: String?,
    val me: TournamentMeDto?,
    /**
     * How many people have the arena chat open. Carried on the first read as
     * well as on the live frame, so the header has a number before the socket
     * has said anything.
     */
    val chatOnline: Int,
    val serverNow: Long,
)

/** One row of the standings table. */
data class TournamentStandingDto(
    val rank: Int,
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
    val rating: Int,
    /** GM / IM / FM … taken from a proven link to lichess or chess.com. */
    val title: String?,
    val reputation: Int,
    val points: Int,
    val gamesPlayed: Int,
    val onFire: Boolean,
    /** Points scored per finished game, in play order. */
    val lastScores: List<Int>,
    val prize: BigDecimal,
    val place: Int?,
    val me: Boolean,
    /**
     * Whether the viewer already follows this player. Resolved for the whole
     * page in one query, because the alternative the client had to use was one
     * `/follows/{id}/status` round trip per row.
     */
    val following: Boolean,
)

data class TournamentStandingsPageDto(
    val items: List<TournamentStandingDto>,
    val total: Long,
    val page: Int,
    val size: Int,
    /** How many places pay, so the client can draw the prize-zone divider. */
    val paidPlaces: Int,
    val serverNow: Long,
)

/** One entry condition and the raw numbers behind it; the client owns the copy. */
data class TournamentRequirementDto(
    val key: TournamentRequirementKey,
    val met: Boolean,
    val current: Int?,
    val atLeast: Int?,
    val atMost: Int?,
)

data class TournamentEligibilityDto(
    val eligible: Boolean,
    val joined: Boolean,
    val lateJoinOpen: Boolean,
    val full: Boolean,
    val requirements: List<TournamentRequirementDto>,
)

/**
 * One board the arena has in play.
 *
 * Carries the position and both players so the tournament page can render the
 * boards without a round trip per game. Deliberately no bets and no odds: this
 * is a spectator view of a chess game, not a market.
 */
data class TournamentBoardDto(
    val gameId: String,
    val boardNumber: Int,
    val white: Player,
    val black: Player,
    val fen: String?,
    val startedAt: Long,
    val isFinished: Boolean,
    /**
     * Both clocks as they stood at [lastMoveAt], in milliseconds, plus whose
     * move it is.
     *
     * Deliberately not decremented to "now": by the time the response is read
     * the number is already wrong. The client knows [turn] and [lastMoveAt] and
     * ticks the side to move down itself, which is what a board does anyway.
     * Null [turn] means the clocks are not running — an unlimited game, or one
     * that has not seen its second move.
     */
    val whiteTimeMs: Int,
    val blackTimeMs: Int,
    val turn: GameSide?,
    val lastMoveAt: Long?,
    /** How many people are watching this board right now. */
    val watchers: Int,
) {
    data class Player(
        val userId: Long,
        val nickname: String,
        val avatarUrl: String?,
        val rating: Int,
        /** Where they stand in this tournament, which is why anyone is watching. */
        val rank: Int?,
        val points: Int,
        /**
         * GM / IM / FM … from a proven lichess or chess.com link, as the
         * standings carry it. Null for an untitled player — and on a server
         * older than EG-776, which a client reads the same way.
         */
        val title: String? = null,
        /**
         * The public 0–100 trust score the standings and the lobby draw as a
         * pill. Nullable on the wire only so an older server, which never sent
         * it, still parses.
         */
        val reputation: Int? = null,
    )
}

/** One row of the tournament leaderboard. */
data class TournamentLeaderRowDto(
    val rank: Int,
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
    /** GM / IM / FM … taken from a proven link to lichess or chess.com. */
    val title: String?,
    val rating: Int,
    /**
     * Rating movement over the last 30 days in the selected speed. Null with no
     * speed selected — the rating is then a cross-category best, and a change
     * in it would not answer "over what, in what".
     */
    val ratingDelta: Int?,
    val tournaments: Long,
    val points: Long,
    val wins: Long,
    val earned: BigDecimal,
)

/** One speed's slice of a player's own tournament record. */
data class TournamentSpeedRecordDto(
    val speed: Speed,
    val tournaments: Long,
    val points: Long,
    val wins: Long,
    val earned: BigDecimal,
    /**
     * Median points per event, and median placement as a percentage of the
     * field — 3rd of 100 is 3%, 10th of 1000 is 1%, so results compare across
     * events of very different size. Lower is better on the rank one.
     *
     * Medians rather than means: one 400-player arena you scraped into would
     * drag a mean around for the rest of the season. Null until the player has
     * a settled placement anywhere.
     */
    val pointsAvg: Double?,
    val rankAvgPct: Double?,
)

/** A player's tournament record, per speed and in total. */
data class TournamentRecordDto(
    val nickname: String,
    val tournaments: Long,
    val points: Long,
    val wins: Long,
    val earned: BigDecimal,
    /** The same two medians as [TournamentSpeedRecordDto], across every speed. */
    val pointsAvg: Double?,
    val rankAvgPct: Double?,
    val bySpeed: List<TournamentSpeedRecordDto>,
)

/**
 * The terms the create wizard must not guess.
 *
 * Every number here is server-owned. The rake and the split are configuration,
 * not fields on the create payload, and [paidEnabled] is the same switch
 * `create` uses to silently downgrade a money model to FREE — so a client that
 * reads this can stop offering a prize fund it is about to lose, instead of
 * finding out afterwards.
 */
data class TournamentConfigDto(
    /** Whether a paid or funded tournament can be created at all right now. */
    val paidEnabled: Boolean,
    /** House cut of the entries, in basis points. 1200 = 12%. */
    val rakeBps: Int,
    /** Prize split, best place first, in basis points. */
    val splitBps: List<Int>,
    val minEntryFee: BigDecimal,
    val maxEntryFee: BigDecimal,
    val maxPrizeFund: BigDecimal,
    val minDurationMins: Int,
    val maxDurationMins: Int,
    val minPlayers: Int,
    val maxPlayers: Int,
    /** The rating window a field may be gated by. */
    val ratingMin: Int,
    val ratingMax: Int,
    /** The reputation levels a field may be gated by, lowest first. */
    val reputationLevels: List<Int>,
)

/**
 * What a sponsor's placement on this tournament is reaching.
 *
 * Public on purpose — the mockup marks the panel "Public", and these are the
 * same numbers everybody watching the arena can already see for themselves.
 * Nothing here identifies a person: they are all headcounts and sums.
 */
data class TournamentReachDto(
    /** Distinct visitors to this tournament's page today. */
    val pageViewsToday: Long,
    /**
     * The most boards ever open at once across its games. One person watching
     * three boards counts three times — this is attention on the arena, not a
     * headcount of humans, and the mockup's "viewers" reads the same way.
     */
    val peakViewers: Int,
    /** Boards open on it right now, counted the same way as [peakViewers]. */
    val viewersNow: Int,
    /** With the arena chat open right now. */
    val chatOnline: Int,
    val playerCount: Long,
    val boardsLive: Long,
    /**
     * The prize pool as it currently stands. Not `Tournament.pot`, which is
     * only written at settlement and so reads zero for the whole of the event
     * a sponsor is actually watching.
     */
    val moneyInPlay: BigDecimal,
)

/** Resolution of a `/t/{slug}` invite link. */
data class TournamentByCodeDto(
    val id: String,
)

/**
 * The create wizard's payload.
 *
 * The client sends its intent; the server derives everything that must not be
 * client-decided — the speed bucket, the end time, the pot and whether a money
 * model is available at all.
 */
data class TournamentCreateDto(
    @field:NotBlank @field:Size(min = 3, max = 80) val name: String,
    val visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
    val variant: GameVariant = GameVariant.CLASSIC,
    val timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
    @field:Min(0) @field:Max(10_800_000) val timeBaseMs: Int = 180_000,
    @field:Min(0) @field:Max(180_000) val timeIncrementMs: Int = 0,
    /** Absolute epoch millis; the client owns the timezone, the server never guesses. */
    @field:Min(0) val startsAt: Long,
    @field:Min(1) val durationMins: Int,
    @field:Min(2) val maxPlayers: Int = 100,
    @field:Min(2) val minPlayers: Int = 2,
    /** Minutes after the start during which late join stays open; null = the whole event. */
    @field:Min(0) val lateJoinMins: Int? = null,
    @field:Min(0) val minGamesPlayed: Int = 0,
    @field:Min(0) @field:Max(100) val minReputation: Int = 0,
    @field:Min(0) val ratingMin: Int? = null,
    @field:Min(0) val ratingMax: Int? = null,
    val clubOnly: Boolean = false,
    val allowVoice: Boolean = true,
    val recordingMode: TournamentRecordingMode = TournamentRecordingMode.OFF,
    /**
     * An event for junior players (EG-602). Fixed once created; a body that
     * leaves it out makes an ordinary event.
     */
    val youth: Boolean = false,
    val prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
    @field:DecimalMin("0.0") val entryFee: BigDecimal = BigDecimal.ZERO,
    /** Guaranteed prize fund, best place first. Only for [TournamentPrizeModel.FUNDED]. */
    val prizeFund: List<BigDecimal> = emptyList(),
    /**
     * The registered brand funding this event.
     *
     * With it set, [sponsorName], [sponsorLogoUrl] and [sponsorAccent] sent by
     * the client are **ignored** — the brand kit is taken from the brand — and
     * [sponsorAmount] is escrowed against the brand's billing member.
     *
     * Without it, a [sponsorName] is credit-only: the header and the badge still
     * appear, but [sponsorAmount] must be zero. Prize money needs somebody to
     * charge, and a free-text string is not somebody.
     */
    val sponsorId: Long? = null,

    /**
     * The brand's campaign this event is funded from, when the brand runs one.
     *
     * Only meaningful with [sponsorId] set. A campaign that is not that brand's,
     * or is not running, refuses the whole request rather than being ignored:
     * silently funding outside a campaign would put money against a plan the
     * brand believes it is reconciling.
     */
    val campaignId: Long? = null,
    /** The credit-only sponsor, held to its column's width (EG-500). */
    @field:Size(max = 255, message = "length")
    val sponsorName: String? = null,
    /** As wide as the brand's own logo column, which the brand path copies (EG-500). */
    @field:Size(max = 512, message = "length")
    val sponsorLogoUrl: String? = null,
    /**
     * `#rrggbb`, lowercased on save — the same rule as the brand kit, so a
     * credit-only event and a brand-funded one never differ by case. Only read
     * without [sponsorId]; with a brand the kit's colour wins, even when the
     * kit has none.
     */
    @field:Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "must be a #rrggbb colour")
    val sponsorAccent: String? = null,
    @field:DecimalMin("0.0") val sponsorAmount: BigDecimal = BigDecimal.ZERO,
)

/** Join payload; the token is required only for a private tournament. */
data class TournamentJoinDto(
    val inviteToken: String? = null,
)

/**
 * The live scoreboard, as it travels on `/topic/tournament/{id}`.
 *
 * Public data only. The topic is watchable by a guest, so nothing here may be
 * one player's business — no prize, no entry fee, no pairing. The viewer's own
 * row rides [TournamentUserStompDto] instead, which is why the two exist.
 *
 * [version] is monotonic per tournament so a client can drop a frame that
 * arrives out of order rather than rendering a standing that has been undone.
 */
data class TournamentStandingsStompDto(
    val id: String,
    val status: TournamentStatus,
    val serverNow: Long,
    val startsAt: Long,
    val endsAt: Long,
    val playerCount: Long,
    val boardsLive: Long,
    /**
     * How many people have the arena chat open, guests included. A headcount,
     * not a roster — nothing here identifies anyone.
     */
    val chatOnline: Int,
    val version: Long,
    val standings: List<Row>,
) {
    data class Row(
        val rank: Int,
        val userId: Long,
        val nickname: String,
        val avatarUrl: String?,
        val rating: Int,
        val points: Int,
        val gamesPlayed: Int,
        val onFire: Boolean,
        val lastScores: List<Int>,
    )
}

/** What one player is told about their own arena, on `/topic/user/{id}/tournament`. */
data class TournamentUserStompDto(
    val tournamentId: String,
    val kind: Kind,
    val serverNow: Long,
    val gameId: String? = null,
    val boardNumber: Int? = null,
    val colour: String? = null,
    val rank: Int? = null,
    val points: Int? = null,
    val onFire: Boolean? = null,
    val prize: BigDecimal? = null,
) {
    enum class Kind {
        /** A board is open and waiting. */
        PAIRED,

        /** The player's standing moved. */
        RANK,

        /** The tournament paid out. */
        SETTLED,
    }
}
