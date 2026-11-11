package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Keeps the tournaments page filled with the platform's own arenas (EG-737).
 *
 * Asks [PlatformArenaPlan] what starts between now and the horizon and creates
 * what is not there yet. An arena is its name and its start, so a second run —
 * a minute later, or on another replica — finds them and adds only what is
 * new; the job that calls this also holds a cluster lock.
 *
 * The arenas are free: no entry fee and no prize fund. Who would fund a money
 * arena on the house schedule is a decision this does not take.
 */
@Service
class PlatformArenaService(
    private val tournamentRepository: TournamentRepository,
    private val userRepository: UserRepository,
    private val properties: PlatformArenaProperties,
    private val tournamentProperties: TournamentProperties,
) {
    /** Creates the arenas missing from the hours ahead of [now]; answers how many. */
    @Transactional
    fun ensureSchedule(now: Instant): Int {
        if (!properties.enabled) return 0

        val missing =
            PlatformArenaPlan
                // From the minimum lead on: an arena that would start in a
                // moment is one nobody has had the time to find.
                .arenasStartingIn(now.plus(tournamentProperties.minLeadTime), now.plus(properties.horizon))
                .filterNot { tournamentRepository.existsBySourceAndNameAndStartsAt(TournamentSource.PLATFORM, it.name, it.startsAt) }

        if (missing.isEmpty()) return 0

        val organizer = organizer()

        missing.forEach { arena -> tournamentRepository.save(tournamentOf(arena, organizer)) }

        log.info("Platform schedule: created {} arena(s), the first at {}", missing.size, missing.first().startsAt)

        return missing.size
    }

    private fun tournamentOf(
        arena: PlatformArena,
        organizer: User,
    ) = Tournament(
        name = arena.name,
        slug = uniqueSlug(),
        visibility = TournamentVisibility.PUBLIC,
        source = TournamentSource.PLATFORM,
        organizer = organizer,
        variant = arena.variant,
        speed = SpeedClassifier.classify(GameTimeLimit.LIMITED, arena.timeBaseMs, arena.timeIncrementMs),
        timeLimit = GameTimeLimit.LIMITED,
        timeBaseMs = arena.timeBaseMs,
        timeIncrementMs = arena.timeIncrementMs,
        startsAt = arena.startsAt,
        endsAt = arena.endsAt,
        durationMins = arena.durationMins,
        maxPlayers = properties.maxPlayers,
        minPlayers = tournamentProperties.minPlayers,
        prizeModel = TournamentPrizeModel.FREE,
        entryFee = BigDecimal.ZERO,
        rakeBps = 0,
        prizeSplitBps = tournamentProperties.defaultSplitBps,
    )

    /**
     * The account the house arenas are organised under, made the first time.
     *
     * A [UserRole.SERVICE] account: kept out of the public lists, and with no
     * password and no provider there is no way to sign in as it — it exists so
     * that an arena has an organiser to name, not to be anybody.
     */
    private fun organizer(): User =
        userRepository.findByEmailIgnoringCase(properties.organizerEmail)
            ?: userRepository.save(
                User(
                    email = properties.organizerEmail,
                    nickname = properties.organizerNickname,
                    roles = listOf(UserRole.USER, UserRole.SERVICE),
                    enabled = true,
                    emailConfirmedAt = Date(),
                    onboardingCompletedAt = Date(),
                ),
            )

    private fun uniqueSlug(): String {
        repeat(SLUG_ATTEMPTS) {
            val candidate = TournamentIdGenerator.generateSlug()

            if (tournamentRepository.findBySlug(candidate) == null) return candidate
        }

        return TournamentIdGenerator.generateSlug(length = 14)
    }

    private companion object {
        val log = LoggerFactory.getLogger(PlatformArenaService::class.java)

        const val SLUG_ATTEMPTS = 5
    }
}
