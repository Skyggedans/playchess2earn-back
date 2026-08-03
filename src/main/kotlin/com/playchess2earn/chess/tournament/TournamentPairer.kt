package com.playchess2earn.chess.tournament

/** One player as the pairer sees them: an id, a place in the queue, and history. */
data class TournamentCandidate(
    val userId: Long,
    /** Games played as white — the colour balancer picks the lower of the two. */
    val whiteCount: Int,
    /** Total games played, used only to break an otherwise exact colour tie. */
    val gamesPlayed: Int,
)

/** Two players the arena decided to put on a board. */
data class TournamentPair(
    val whiteUserId: Long,
    val blackUserId: Long,
)

/**
 * Who plays whom next.
 *
 * The pool arrives in standings order and is walked top down, pairing each
 * player with the nearest one below them. That is the whole of arena pairing:
 * the leaders meet the leaders, and a player who finishes quickly gets a new
 * game immediately rather than waiting for a round to close.
 *
 * Two refinements, both bounded so the walk stays linear:
 *
 * - **Rematch avoidance.** A candidate is skipped if the two just played each
 *   other, looking no further than [LOOKAHEAD] places down. Beyond that the
 *   pairing would be so far off in rating that the rematch is the better game.
 * - **Colour balance.** White goes to whoever has had it less often. Ties break
 *   on games played and then on the id, so the decision is deterministic —
 *   two nodes reaching the same tick must not disagree about who is white.
 *
 * Pure by design: no repositories, no clock, no Redis. Every pairing rule is
 * provable in a unit test, which matters because a bad pairing is a game
 * somebody played for money.
 */
object TournamentPairer {
    /** How far down the standings the walk will look to dodge a rematch. */
    const val LOOKAHEAD = 3

    /**
     * Pairs as much of [pool] as it can.
     *
     * [recentOpponents] maps a player to the opponents they must not be given
     * again — the caller decides how far back that memory goes. Whoever is left
     * over stays in the pool for the next tick; an odd field always has exactly
     * one such player, and it is never the same one twice in a row because the
     * standings move under them.
     */
    fun pair(
        pool: List<TournamentCandidate>,
        recentOpponents: Map<Long, Set<Long>> = emptyMap(),
    ): List<TournamentPair> {
        val paired = mutableSetOf<Long>()
        val pairs = mutableListOf<TournamentPair>()

        pool.forEachIndexed { index, candidate ->
            if (candidate.userId in paired) return@forEachIndexed

            val opponent = findOpponent(pool, index, paired, candidate, recentOpponents)

            if (opponent != null) {
                paired += candidate.userId
                paired += opponent.userId
                pairs += assignColours(candidate, opponent)
            }
        }

        return pairs
    }

    /**
     * The nearest unpaired player below [index] who is not a rematch, or — if
     * every one of them is — the nearest unpaired player at all.
     *
     * Falling back rather than leaving both idle is deliberate: in a small field
     * everyone has played everyone, and refusing to pair would stop the arena.
     */
    private fun findOpponent(
        pool: List<TournamentCandidate>,
        index: Int,
        paired: Set<Long>,
        candidate: TournamentCandidate,
        recentOpponents: Map<Long, Set<Long>>,
    ): TournamentCandidate? {
        val avoid = recentOpponents[candidate.userId].orEmpty()
        val below = pool.drop(index + 1).filter { it.userId !in paired }

        return below.take(LOOKAHEAD).firstOrNull { it.userId !in avoid }
            ?: below.firstOrNull()
    }

    /**
     * White to whoever has played it less. Every tie-break is a total order on
     * values both nodes can see, so the result never depends on who ran it.
     */
    private fun assignColours(
        a: TournamentCandidate,
        b: TournamentCandidate,
    ): TournamentPair {
        val isAWhite =
            when {
                a.whiteCount != b.whiteCount -> a.whiteCount < b.whiteCount
                a.gamesPlayed != b.gamesPlayed -> a.gamesPlayed < b.gamesPlayed
                else -> a.userId < b.userId
            }

        return if (isAWhite) {
            TournamentPair(whiteUserId = a.userId, blackUserId = b.userId)
        } else {
            TournamentPair(whiteUserId = b.userId, blackUserId = a.userId)
        }
    }
}
