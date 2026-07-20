package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.trophy.dto.TrophyDto
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Service
import java.time.Instant


/**
 * Read side for the profile Trophies tab.
 *
 * A read-through cache: progress rows are served as stored until they go stale,
 * and only then recomputed. Staleness has two sources — a finished game marks
 * rows explicitly (see [TrophyAdapter]), and [TrophyProperties.ttl] catches
 * everything with no event to hook, of which Clean Hands ("days since your last
 * penalty") is the reason the timer has to exist at all.
 *
 * The alternative — aggregating on every read — would run ~10 history-scanning
 * queries per profile view on an endpoint that is public and crawled.
 */
@Service
class TrophyQueryService(
    private val userRepository: UserRepository,
    private val trophyProgressRepository: TrophyProgressRepository,
    private val trophyService: TrophyService,
    private val props: TrophyProperties,
) {
    /** Every trophy for [userId], in catalog order — always all of them. */
    fun getTrophies(userId: Long): List<TrophyDto> {
        val user = userRepository.findById(userId).orElseThrow {
            IllegalArgumentException("No user with id $userId")
        }

        val stored = trophyProgressRepository.findAllByUserId(userId)

        val rows = if (isFresh(stored)) stored else trophyService.recompute(user)
        val byKey = rows.associateBy { it.key }

        return TrophyCatalog.ALL.map { definition ->
            val row = byKey[definition.key]

            TrophyDto(
                key = definition.key,
                category = definition.category,
                rarity = definition.rarity,
                tiers = definition.tiers,
                xp = definition.xp,
                single = definition.single,
                have = row?.have ?: 0,
                rival = row?.rival,
                // A catalog lock is a rule and outranks anything measured; the
                // stored one is this user's own (a non-moderator's Juror).
                lock = definition.lock ?: row?.lockReason,
            )
        }
    }

    /**
     * Rows are fresh only if the user has a full set and the oldest is inside
     * the TTL. A missing row is indistinguishable from a stale one, which is
     * what lets a never-viewed user materialise lazily instead of needing a
     * backfill; a null `computedAt` is an explicit stale mark.
     */
    private fun isFresh(rows: List<TrophyProgress>): Boolean {
        if (rows.size < TrophyCatalog.ALL.size) return false

        val oldest = rows.minOfOrNull { it.computedAt?.toInstant() ?: Instant.EPOCH }
            ?: return false

        return oldest.isAfter(Instant.now().minus(props.ttl))
    }
}
