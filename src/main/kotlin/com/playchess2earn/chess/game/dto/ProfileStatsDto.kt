package com.playchess2earn.chess.game.dto

/**
 * The profile's detailed statistics panel (mockup `PfStatsPanel`), for one
 * rating category or across all of them.
 *
 * Every figure is derived from finished games and the rating history — nothing
 * here is stored, and nothing here is estimated. A field that cannot be
 * answered is null rather than zero: "never rated" and "rated 1500" are
 * different facts, and only one of them is true of a new account.
 */
data class ProfileStatsDto(
    /** Current rating in this category, or null when it has never been rated. */
    val rating: Int? = null,
    /** Glicko-2 rating deviation — the mockup's "deviation". */
    val deviation: Int? = null,
    /**
     * Whether the rating is still settling.
     *
     * The Glicko-2 convention: an RD above [PROVISIONAL_RD] means too few (or
     * too old) results for the number to be trusted as a ranking.
     */
    val isProvisional: Boolean = false,
    /**
     * Rating gained or lost over the last 12 rated games, or null when there
     * have not been two.
     */
    val progressionLast12: Int? = null,
    val games: ProfileGamesDto = ProfileGamesDto(),
    val results: ProfileResultsDto = ProfileResultsDto(),
    val extremes: ProfileExtremesDto = ProfileExtremesDto(),
    /** Up to three, by rating gained. Empty when none was rated. */
    val bestVictories: List<ProfileStatGameDto> = emptyList(),
    /** Up to three, by rating lost. */
    val worstDefeats: List<ProfileStatGameDto> = emptyList(),
)

/**
 * How the games divide. The three buckets are disjoint and sum to [total], so
 * their percentages add to a hundred — a tournament game is rated, but it is
 * counted as a tournament game and not twice.
 */
data class ProfileGamesDto(
    val total: Int = 0,
    /** Staked games outside a tournament. */
    val rated: Int = 0,
    val tournament: Int = 0,
    val casual: Int = 0,
    /** Engaged play time, already capped per move — idle time never counts. */
    val timePlayedMs: Long = 0,
)

data class ProfileResultsDto(
    val wins: Int = 0,
    val draws: Int = 0,
    val losses: Int = 0,
    /**
     * Losses settled because THIS player's realtime session stayed down past
     * the grace window. A subset of [losses], not a fourth outcome.
     */
    val disconnects: Int = 0,
    /**
     * Mean opponent rating **as it was after each game**, taken from the
     * opponent's rating history — not from what they are rated today. Null when
     * none of the games was rated.
     */
    val averageOpponentRating: Int? = null,
)

data class ProfileExtremesDto(
    val highestRating: Int? = null,
    /**
     * When the peak was reached, or null when it predates the retained history.
     * The value comes from the authoritative running peak, the date from the
     * series — so a date can be missing while the figure is not.
     */
    val highestRatingAt: Long? = null,
    val lowestRating: Int? = null,
    val lowestRatingAt: Long? = null,
    val bestWinStreak: Int = 0,
    val currentWinStreak: Int = 0,
    val bestLossStreak: Int = 0,
    val currentLossStreak: Int = 0,
    /** Most games played inside one session, and how many the last one held. */
    val bestGamesInARow: Int = 0,
    val currentGamesInARow: Int = 0,
    val longestSessionMs: Long? = null,
    val averageSessionMs: Long? = null,
)

/** One game named in the best-victories / worst-defeats lists. */
data class ProfileStatGameDto(
    val gameId: String,
    val opponentNickname: String?,
    val ratingDelta: Int,
    val playedAt: Long,
)

/** Above this Glicko-2 deviation a rating is still provisional. */
const val PROVISIONAL_RD: Int = 110
