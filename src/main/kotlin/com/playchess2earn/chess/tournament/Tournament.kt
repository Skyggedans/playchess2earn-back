package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.security.SecureRandom
import java.time.Instant
import java.util.Date

/**
 * One arena tournament: a window of wall-clock time in which registered players
 * are paired continuously into real games and scored on the arena ladder.
 *
 * There is no round structure. The event is defined by [startsAt] + [endsAt];
 * a player who finishes a game goes straight back into the pool and is paired
 * again against whoever is nearest them in the standings. That is what the
 * lobby FAQ promises, and it is why late join is possible at all.
 *
 * Every term that decides money or eligibility is stored here rather than read
 * from configuration at settlement time — [entryFee], [rakeBps], [prizeFund],
 * [prizeSplitBps], [sponsorAmount], [pot]. A configuration change must never
 * retroactively alter what a running tournament pays, exactly as with a puzzle
 * session.
 *
 * [speed] and [durationMins] are denormalised copies of things derivable from
 * the time control and the window. They exist so the lobby's schedule filters
 * are index lookups rather than computed predicates over every candidate row.
 */
@Entity
@Table(name = "tournaments")
class Tournament(
    @Id
    @Column(length = 16)
    val id: String = TournamentIdGenerator.generateId(),
    @Column(nullable = false)
    val name: String,
    /** Short public code used by the `/t/{code}` invite link. */
    @Column(nullable = false, unique = true, length = 32)
    val slug: String,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
    /**
     * Secret required to join a [TournamentVisibility.PRIVATE] event. Null for a
     * public one; never leaves the server except to the organizer.
     */
    @Column(name = "invite_token", length = 32)
    val inviteToken: String? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: TournamentStatus = TournamentStatus.SCHEDULED,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val source: TournamentSource = TournamentSource.COMMUNITY,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organizer_id", referencedColumnName = "id", nullable = false)
    val organizer: User,
    /**
     * Restricts entry to the organizer's club. There is no `club` module yet, so
     * this ships as a stored term that nothing enforces — see
     * [TournamentEligibility].
     */
    @Column(name = "club_only", nullable = false)
    val clubOnly: Boolean = false,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val variant: GameVariant = GameVariant.CLASSIC,
    /** Denormalised from the time control at create time; drives the lobby filter. */
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val speed: Speed = Speed.BLITZ,
    @Column(name = "time_limit", nullable = false)
    @Enumerated(EnumType.STRING)
    val timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
    /** Base clock per side, in milliseconds — the unit `LobbyGame.time` uses. */
    @Column(name = "time_base_ms", nullable = false)
    val timeBaseMs: Int = 180_000,
    @Column(name = "time_increment_ms", nullable = false)
    val timeIncrementMs: Int = 0,
    @Column(name = "starts_at", nullable = false)
    val startsAt: Instant,
    @Column(name = "ends_at", nullable = false)
    val endsAt: Instant,
    /** Denormalised `endsAt - startsAt`; the lobby's Duration filter is a range on it. */
    @Column(name = "duration_mins", nullable = false)
    val durationMins: Int,
    @Column(name = "max_players", nullable = false)
    val maxPlayers: Int = 100,
    @Column(name = "min_players", nullable = false)
    val minPlayers: Int = 2,
    /**
     * Latest moment a player may still enter a running arena. Null means late
     * join stays open for the whole event.
     */
    @Column(name = "late_join_until")
    val lateJoinUntil: Instant? = null,
    @Column(name = "min_games_played", nullable = false)
    val minGamesPlayed: Int = 0,
    @Column(name = "min_reputation", nullable = false)
    val minReputation: Int = 0,
    @Column(name = "rating_min")
    val ratingMin: Int? = null,
    @Column(name = "rating_max")
    val ratingMax: Int? = null,
    @Column(name = "allow_voice", nullable = false)
    val allowVoice: Boolean = true,
    @Column(name = "recording_mode", nullable = false)
    @Enumerated(EnumType.STRING)
    val recordingMode: TournamentRecordingMode = TournamentRecordingMode.OFF,
    @Column(nullable = false)
    val rated: Boolean = true,
    /**
     * An event for junior players (EG-602), fixed at create: only a brand
     * carried for all ages may sponsor it, and no money mission may run on it.
     * Those are `sponsor`'s rules to apply; this module only records the flag
     * and reads it out as [eventClass].
     */
    @Column(nullable = false)
    val youth: Boolean = false,
    @Column(name = "prize_model", nullable = false)
    @Enumerated(EnumType.STRING)
    val prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
    @Column(name = "entry_fee", nullable = false, precision = 19, scale = 2)
    val entryFee: BigDecimal = BigDecimal.ZERO,
    /** House cut of the entries in basis points; 1200 = 12%. Never applied to sponsor money. */
    @Column(name = "rake_bps", nullable = false)
    val rakeBps: Int = 0,
    /** Total organizer-deposited guaranteed fund. Non-zero only for [TournamentPrizeModel.FUNDED]. */
    @Column(name = "prize_fund", nullable = false, precision = 19, scale = 2)
    val prizeFund: BigDecimal = BigDecimal.ZERO,
    /**
     * A funded tournament's per-place amounts, best first, as CSV — `"500,250,100"`.
     *
     * Absolute amounts rather than a percentage split because the organizer
     * advertised exact numbers: reconstructing 500/250/100 from basis points
     * loses cents to rounding and would pay out something the lobby never
     * promised. Percentages are how a *pooled* prize is divided ([prizeSplitBps]),
     * which is a different problem.
     */
    @Column(name = "prize_fund_split", length = 512)
    val prizeFundSplit: String? = null,
    /**
     * Prize split in basis points, best place first, as CSV — `"5000,3000,2000"`
     * is 50/30/20 across the top three. Used when the pool is not known up front
     * (paid entry). CSV rather than a join table because it is read as one unit
     * and never queried into.
     */
    @Column(name = "prize_split_bps", nullable = false, length = 255)
    val prizeSplitBps: String = DEFAULT_SPLIT_BPS,
    /**
     * The registered brand behind [sponsorName], when there is one.
     *
     * A plain scalar, not a `@ManyToOne`: `tournament` must not be able to walk
     * into `sponsor` state from a read path, and the module edge points the
     * other way. The name, logo and accent beside it stay as a snapshot taken at
     * create time — a brand that rebrands must not repaint an event that already
     * ran under the old mark.
     *
     * Null with a [sponsorName] set is the credit-only case: an organizer
     * thanking a brand that has no account here. It can never carry money.
     */
    @Column(name = "sponsor_id")
    val sponsorId: Long? = null,
    /** Snapshotted so the header can link to `/sponsor/{slug}` without a join. */
    @Column(name = "sponsor_slug", length = 64)
    val sponsorSlug: String? = null,
    /**
     * Whose balance the contribution was escrowed against, captured at create
     * time. Billing changes hands; the person actually charged must not.
     */
    @Column(name = "sponsor_funder_user_id")
    val sponsorFunderUserId: Long? = null,
    @Column(name = "sponsor_name")
    val sponsorName: String? = null,
    /** As wide as sponsors.logo_url, which the brand path copies here (EG-500). */
    @Column(name = "sponsor_logo_url", length = 512)
    val sponsorLogoUrl: String? = null,
    @Column(name = "sponsor_accent", length = 16)
    val sponsorAccent: String? = null,
    /** Sponsor contribution, added on top of the pool whatever the prize model. */
    @Column(name = "sponsor_amount", nullable = false, precision = 19, scale = 2)
    val sponsorAmount: BigDecimal = BigDecimal.ZERO,
    /** How the sponsor boost is spread over the places, best first, as CSV of absolute amounts. */
    @Column(name = "sponsor_split", length = 512)
    val sponsorSplit: String? = null,
    /**
     * When the "starts soon" reminder went out, or null if it has not.
     *
     * The reminder's only idempotency mechanism: the tick that sends it is
     * cluster-locked but still retried, and a seat reminder that arrives three
     * times is worse than the entry fee it is protecting.
     */
    @Column(name = "starting_notified_at")
    val startingNotifiedAt: Instant? = null,
    @Column(name = "started_at")
    val startedAt: Instant? = null,
    @Column(name = "finished_at")
    val finishedAt: Instant? = null,
    /** Set once prizes have moved; with MoneyService's escrow guard this makes settlement idempotent. */
    @Column(name = "settled_at")
    val settledAt: Instant? = null,
    @Column(name = "canceled_at")
    val canceledAt: Instant? = null,
    /** Gross prize pool recorded at start, before rake. */
    @Column(nullable = false, precision = 19, scale = 2)
    val pot: BigDecimal = BigDecimal.ZERO,
    /**
     * The most people ever watching this tournament's boards at once.
     *
     * A high-water mark, sampled while the arena runs. The sponsor's reach
     * panel wants the peak rather than the current count, because the peak is
     * what the placement was worth and the current number is whatever happens
     * to be true at the moment they look.
     */
    @Column(name = "peak_viewers", nullable = false)
    val peakViewers: Int = 0,
) : AbstractEntity() {
    /** The pooled split as a list of basis points, best place first. */
    val splitBps: List<Int>
        get() =
            prizeSplitBps
                .split(',')
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it > 0 }

    /** The guaranteed per-place amounts, best first; empty unless funded. */
    val fundAmounts: List<BigDecimal>
        get() = parseAmounts(prizeFundSplit)

    /** The sponsor boost per place, best first; empty when there is no sponsor. */
    val sponsorAmounts: List<BigDecimal>
        get() = parseAmounts(sponsorSplit)

    /**
     * What kind of event this is to a sponsor: [youth] first, then [rated].
     *
     * Derived, never stored, so it can never disagree with the two columns it
     * is read from. Youth wins because its limits are the ones a brand must
     * not slip past just because the games also count for rating.
     */
    val eventClass: EventClass
        get() =
            when {
                youth -> EventClass.YOUTH
                rated -> EventClass.RATED
                else -> EventClass.CASUAL
            }

    /** Whether a player joining now would still be admitted by the clock. */
    fun acceptsEntriesAt(now: Instant): Boolean {
        if (!status.acceptsEntries) return false
        if (status == TournamentStatus.SCHEDULED) return true

        return lateJoinUntil == null || now.isBefore(lateJoinUntil)
    }

    private fun parseAmounts(csv: String?): List<BigDecimal> =
        csv
            ?.split(',')
            ?.mapNotNull { it.trim().toBigDecimalOrNull() }
            ?: emptyList()

    companion object {
        /** 50 / 30 / 20 across the top three — the create wizard's default. */
        const val DEFAULT_SPLIT_BPS = "5000,3000,2000"
    }
}

fun Tournament.copy(
    name: String = this.name,
    status: TournamentStatus = this.status,
    visibility: TournamentVisibility = this.visibility,
    startsAt: Instant = this.startsAt,
    endsAt: Instant = this.endsAt,
    durationMins: Int = this.durationMins,
    maxPlayers: Int = this.maxPlayers,
    minPlayers: Int = this.minPlayers,
    lateJoinUntil: Instant? = this.lateJoinUntil,
    prizeModel: TournamentPrizeModel = this.prizeModel,
    entryFee: BigDecimal = this.entryFee,
    rakeBps: Int = this.rakeBps,
    prizeFund: BigDecimal = this.prizeFund,
    prizeFundSplit: String? = this.prizeFundSplit,
    prizeSplitBps: String = this.prizeSplitBps,
    sponsorId: Long? = this.sponsorId,
    sponsorSlug: String? = this.sponsorSlug,
    sponsorFunderUserId: Long? = this.sponsorFunderUserId,
    sponsorName: String? = this.sponsorName,
    sponsorLogoUrl: String? = this.sponsorLogoUrl,
    sponsorAccent: String? = this.sponsorAccent,
    sponsorAmount: BigDecimal = this.sponsorAmount,
    sponsorSplit: String? = this.sponsorSplit,
    startingNotifiedAt: Instant? = this.startingNotifiedAt,
    startedAt: Instant? = this.startedAt,
    finishedAt: Instant? = this.finishedAt,
    settledAt: Instant? = this.settledAt,
    canceledAt: Instant? = this.canceledAt,
    pot: BigDecimal = this.pot,
    peakViewers: Int = this.peakViewers,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): Tournament =
    Tournament(
        id = this.id,
        name = name,
        slug = this.slug,
        visibility = visibility,
        inviteToken = this.inviteToken,
        status = status,
        source = this.source,
        organizer = this.organizer,
        clubOnly = this.clubOnly,
        variant = this.variant,
        speed = this.speed,
        timeLimit = this.timeLimit,
        timeBaseMs = this.timeBaseMs,
        timeIncrementMs = this.timeIncrementMs,
        startsAt = startsAt,
        endsAt = endsAt,
        durationMins = durationMins,
        maxPlayers = maxPlayers,
        minPlayers = minPlayers,
        lateJoinUntil = lateJoinUntil,
        minGamesPlayed = this.minGamesPlayed,
        minReputation = this.minReputation,
        ratingMin = this.ratingMin,
        ratingMax = this.ratingMax,
        allowVoice = this.allowVoice,
        recordingMode = this.recordingMode,
        rated = this.rated,
        youth = this.youth,
        prizeModel = prizeModel,
        entryFee = entryFee,
        rakeBps = rakeBps,
        prizeFund = prizeFund,
        prizeFundSplit = prizeFundSplit,
        prizeSplitBps = prizeSplitBps,
        sponsorId = sponsorId,
        sponsorSlug = sponsorSlug,
        sponsorFunderUserId = sponsorFunderUserId,
        sponsorName = sponsorName,
        sponsorLogoUrl = sponsorLogoUrl,
        sponsorAccent = sponsorAccent,
        sponsorAmount = sponsorAmount,
        sponsorSplit = sponsorSplit,
        startingNotifiedAt = startingNotifiedAt,
        startedAt = startedAt,
        finishedAt = finishedAt,
        settledAt = settledAt,
        canceledAt = canceledAt,
        pot = pot,
        peakViewers = peakViewers,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }

/**
 * Tournament ids and invite tokens are short, URL-safe and unguessable.
 * Deliberately a copy of the lobby's and puzzle's generators rather than an
 * import: reaching into another module for twelve characters would add a
 * dependency that means nothing.
 */
object TournamentIdGenerator {
    private const val ALLOWED_CHARACTERS =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    /** Lower-case + digits only, for the human-visible `/t/{slug}` link. */
    private const val SLUG_CHARACTERS = "23456789abcdefghijkmnpqrstuvwxyz"

    fun generateId(length: Int = 12): String = generate(ALLOWED_CHARACTERS, length)

    fun generateSlug(length: Int = 8): String = generate(SLUG_CHARACTERS, length)

    fun generateInviteToken(length: Int = 24): String = generate(ALLOWED_CHARACTERS, length)

    private fun generate(
        alphabet: String,
        length: Int,
    ): String {
        val rng = SecureRandom()

        return (0 until length)
            .map { alphabet[rng.nextInt(alphabet.length)] }
            .joinToString("")
    }
}
