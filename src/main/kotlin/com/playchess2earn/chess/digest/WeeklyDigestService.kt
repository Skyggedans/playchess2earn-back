package com.playchess2earn.chess.digest

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.game.GamePerformanceService
import com.playchess2earn.chess.game.GamePeriodSummary
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.tournament.UpcomingTournament
import com.playchess2earn.chess.tournament.UpcomingTournamentService
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.isService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** What [WeeklyDigestService.sendTo] did for one player. */
enum class WeeklyDigestOutcome {
    SENT,

    /** This week, or a later one, already went out to the player. */
    ALREADY_SENT,

    /** No games in the week and no event coming up: an empty digest is spam. */
    NOTHING_TO_SAY,

    /** Gone, closed, unconfirmed, a made-up or platform address, or no longer opted in. */
    NOT_ELIGIBLE,
}

/** One "coming up" row of the digest, as the template prints it. */
data class WeeklyDigestTournamentLine(
    val name: String,
    val startsAt: String,
    val prizeFund: String?,
    val url: String,
)

/**
 * The weekly digest e-mail (EG-765): a player's last ISO week — games,
 * record, rating change, net winnings — and the events they are entered in
 * that start in the coming seven days, with a way back to the site.
 *
 * Weeks are UTC calendar weeks from Monday, the windows the performance panel
 * uses, so the digest and the panel agree about what "last week" held.
 *
 * Each player is one transaction ([sendTo]), so the schedule can isolate one
 * player's failure from the rest. The week is claimed in that transaction and
 * the mail is published in it too, to go out once it commits: a rollback sends
 * nothing and leaves the week unclaimed for the next run. A mail that then
 * fails in the SMTP hand-off is lost for that week rather than sent twice.
 */
@Service
class WeeklyDigestService(
    private val userSettingsRepository: UserSettingsRepository,
    private val userRepository: UserRepository,
    private val gamePerformanceService: GamePerformanceService,
    private val upcomingTournamentService: UpcomingTournamentService,
    private val deliveryRepository: WeeklyDigestDeliveryRepository,
    private val properties: WeeklyDigestProperties,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
) {
    /** Everyone who turned the digest on; [sendTo] decides the rest per player. */
    @Transactional(readOnly = true)
    fun recipientIds(): List<Long> = userSettingsRepository.findWeeklyDigestUserIds()

    /**
     * Sends [userId] the digest of the week that began on [week] (a Monday,
     * UTC), unless they should not have it or already have.
     */
    @Transactional
    fun sendTo(
        userId: Long,
        week: LocalDate,
        now: Instant,
    ): WeeklyDigestOutcome {
        val user = userRepository.findById(userId).orElse(null) ?: return WeeklyDigestOutcome.NOT_ELIGIBLE

        if (!isMailable(user)) return WeeklyDigestOutcome.NOT_ELIGIBLE

        val from = week.atStartOfDay(ZoneOffset.UTC).toInstant()
        val games = gamePerformanceService.summaryBetween(userId, from, from.plus(WEEK))
        val upcoming = upcomingTournamentService.upcomingFor(userId, now, now.plus(WEEK), properties.maxTournaments)

        if (games.isEmpty && upcoming.isEmpty()) return WeeklyDigestOutcome.NOTHING_TO_SAY

        if (deliveryRepository.claim(userId, week, Date.from(now)) == 0) return WeeklyDigestOutcome.ALREADY_SENT

        eventPublisher.publishEvent(SendEmailEvent(email(user, week, games, upcoming)))

        return WeeklyDigestOutcome.SENT
    }

    /**
     * Open, proven, opted in, and an inbox a person reads. The opt-in is read
     * again here because the recipient list is a snapshot from the start of
     * the run. A wallet or Telegram account's address is a made-up one on an
     * `.invalid` domain, and a service account is the deploy canary.
     */
    private fun isMailable(user: User): Boolean =
        user.enabled &&
            user.emailConfirmedAt != null &&
            !user.isService &&
            user.provider != AuthProvider.WALLET &&
            user.provider != AuthProvider.TELEGRAM &&
            userSettingsRepository.findByUserId(user.id!!)?.weeklyDigest == true

    private fun email(
        user: User,
        week: LocalDate,
        games: GamePeriodSummary,
        upcoming: List<UpcomingTournament>,
    ): EmailDto {
        val variables =
            buildMap<String, Any> {
                put("nickname", user.nickname)
                put("weekLabel", weekLabel(week))
                put("played", games.played)
                put("wins", games.wins)
                put("losses", games.losses)
                put("draws", games.draws)
                put("rating", user.rating)
                put("ratingChange", signed(games.ratingDelta))
                // A week of casual games moved no money; a "+$0" line would
                // say otherwise.
                if (games.net.signum() != 0) put("net", signedUsd(games.net))
                put("tournaments", upcoming.map(::line))
                put("ctaUrl", "$webClientBaseUrl/")
                put("settingsUrl", "$webClientBaseUrl/settings")
            }

        return EmailDto(
            recipient = user.email,
            subject = subject(games),
            templateName = TEMPLATE,
            variables = variables,
            // Gmail files a recurring mail without it as spam (EG-864).
            headers =
                mapOf(
                    "List-Unsubscribe" to
                        "<$webClientBaseUrl/settings>, <mailto:info@playinchess.com?subject=unsubscribe%20digest>",
                ),
        )
    }

    private fun subject(games: GamePeriodSummary): String {
        if (games.isEmpty) return "Your week on PlayInChess"

        val count = if (games.played == 1) "1 game" else "${games.played} games"

        return "Your week on PlayInChess: $count, ${signed(games.ratingDelta)} rating"
    }

    private fun line(tournament: UpcomingTournament): WeeklyDigestTournamentLine =
        WeeklyDigestTournamentLine(
            name = tournament.name,
            startsAt = START_FORMAT.format(tournament.startsAt),
            prizeFund = tournament.prizeFund.takeIf { it.signum() > 0 }?.let { "${usd(it)} prize fund" },
            url = "$webClientBaseUrl/tournament/${tournament.id}",
        )

    private fun weekLabel(week: LocalDate): String {
        val last = week.plusDays(6)

        return "${DAY_FORMAT.format(week)} – ${DAY_FORMAT.format(last)}, ${last.year}"
    }

    private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()

    private fun signedUsd(amount: BigDecimal): String = if (amount.signum() < 0) "-${usd(amount.abs())}" else "+${usd(amount)}"

    /** `$250` for a whole amount, `$12.50` otherwise — as the notifications write it. */
    private fun usd(amount: BigDecimal): String {
        val scaled = amount.setScale(2, RoundingMode.HALF_UP)
        val whole = scaled.stripTrailingZeros()

        return if (whole.scale() <= 0) "$${whole.toPlainString()}" else "$$scaled"
    }

    private companion object {
        const val TEMPLATE = "weekly-digest"

        val WEEK: Duration = Duration.ofDays(7)

        val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

        val START_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)
    }
}
