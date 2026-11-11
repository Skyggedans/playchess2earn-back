package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.tournament.dto.TournamentCardDto
import com.playchess2earn.chess.tournament.dto.TournamentDetailDto
import com.playchess2earn.chess.tournament.dto.TournamentEligibilityDto
import com.playchess2earn.chess.tournament.dto.TournamentMeDto
import com.playchess2earn.chess.tournament.dto.TournamentOrganizerDto
import com.playchess2earn.chess.tournament.dto.TournamentPrizeDto
import com.playchess2earn.chess.tournament.dto.TournamentPrizePlaceDto
import com.playchess2earn.chess.tournament.dto.TournamentRequirementDto
import com.playchess2earn.chess.tournament.dto.TournamentStandingDto
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant

/**
 * Builds the DTOs the client sees.
 *
 * Written by hand rather than with MapStruct because the withholding is the
 * point. The invite token of a private tournament reaches only its organizer;
 * an entrant's balance, the other players' entry fees and the organizer's
 * escrow never leave at all. A generated field-by-field mapper would quietly
 * start copying any of those the moment someone added a field — which in a
 * money-bearing module is not a formatting regression, it is a leak.
 */
@Component
class TournamentMapper {
    fun toCardDto(
        tournament: Tournament,
        playerCount: Long,
        joined: Boolean,
        reminded: Boolean,
        now: Instant,
    ): TournamentCardDto {
        val pool = TournamentPrizes.poolFor(tournament, playerCount)

        return TournamentCardDto(
            id = tournament.id,
            name = tournament.name,
            slug = tournament.slug,
            visibility = tournament.visibility,
            status = tournament.status,
            source = tournament.source,
            variant = tournament.variant,
            speed = tournament.speed,
            timeLimit = tournament.timeLimit,
            timeBaseMs = tournament.timeBaseMs,
            timeIncrementMs = tournament.timeIncrementMs,
            startsAt = tournament.startsAt.toEpochMilli(),
            endsAt = tournament.endsAt.toEpochMilli(),
            durationMins = tournament.durationMins,
            playerCount = playerCount,
            maxPlayers = tournament.maxPlayers,
            prizeModel = tournament.prizeModel,
            entryFee = tournament.entryFee,
            prizePool = pool,
            prizes = TournamentPrizes.placesFor(tournament, pool, playerCount).map { it.amount },
            ratingMin = tournament.ratingMin,
            ratingMax = tournament.ratingMax,
            minReputation = tournament.minReputation,
            recordingMode = tournament.recordingMode,
            rated = tournament.rated,
            youth = tournament.youth,
            eventClass = tournament.eventClass,
            sponsorName = tournament.sponsorName,
            sponsorAccent = tournament.sponsorAccent,
            sponsorSlug = tournament.sponsorSlug,
            joined = joined,
            reminded = reminded,
            serverNow = now.toEpochMilli(),
        )
    }

    /**
     * [viewerIsOrganizer] gates the invite token: it is the whole security of a
     * private tournament, so it travels only to the person entitled to share it.
     */
    fun toDetailDto(
        tournament: Tournament,
        playerCount: Long,
        boardsLive: Long,
        me: TournamentPlayer?,
        myRank: Int?,
        pointsToPrizeZone: Int?,
        prizeChance: Int?,
        prizeChanceIfWin: Int?,
        chatOnline: Int,
        winnersByPlace: Map<Int, TournamentWinner>,
        viewerIsOrganizer: Boolean,
        now: Instant,
        sponsorAbout: String? = null,
    ): TournamentDetailDto {
        val pool = TournamentPrizes.poolFor(tournament, playerCount)

        return TournamentDetailDto(
            id = tournament.id,
            name = tournament.name,
            slug = tournament.slug,
            visibility = tournament.visibility,
            status = tournament.status,
            source = tournament.source,
            organizer =
                TournamentOrganizerDto(
                    userId = tournament.organizer.id ?: 0L,
                    nickname = tournament.organizer.nickname,
                    avatarUrl = tournament.organizer.avatarUrl,
                ),
            variant = tournament.variant,
            speed = tournament.speed,
            timeLimit = tournament.timeLimit,
            timeBaseMs = tournament.timeBaseMs,
            timeIncrementMs = tournament.timeIncrementMs,
            startsAt = tournament.startsAt.toEpochMilli(),
            endsAt = tournament.endsAt.toEpochMilli(),
            durationMins = tournament.durationMins,
            lateJoinUntil = tournament.lateJoinUntil?.toEpochMilli(),
            playerCount = playerCount,
            maxPlayers = tournament.maxPlayers,
            minPlayers = tournament.minPlayers,
            boardsLive = boardsLive,
            rated = tournament.rated,
            youth = tournament.youth,
            eventClass = tournament.eventClass,
            allowVoice = tournament.allowVoice,
            recordingMode = tournament.recordingMode,
            clubOnly = tournament.clubOnly,
            minGamesPlayed = tournament.minGamesPlayed,
            minReputation = tournament.minReputation,
            ratingMin = tournament.ratingMin,
            ratingMax = tournament.ratingMax,
            prize = toPrizeDto(tournament, pool, playerCount, winnersByPlace),
            sponsorName = tournament.sponsorName,
            sponsorLogoUrl = tournament.sponsorLogoUrl,
            sponsorAccent = tournament.sponsorAccent,
            sponsorSlug = tournament.sponsorSlug,
            sponsorAbout = sponsorAbout,
            inviteToken = tournament.inviteToken.takeIf { viewerIsOrganizer },
            me = me?.let { toMeDto(it, myRank, pointsToPrizeZone, prizeChance, prizeChanceIfWin) },
            chatOnline = chatOnline,
            serverNow = now.toEpochMilli(),
        )
    }

    fun toPrizeDto(
        tournament: Tournament,
        pool: BigDecimal,
        playerCount: Long,
        winnersByPlace: Map<Int, TournamentWinner>,
    ): TournamentPrizeDto {
        val paidOut = tournament.settledAt != null

        return TournamentPrizeDto(
            model = tournament.prizeModel,
            pool = pool,
            entryFee = tournament.entryFee,
            rakeBps = tournament.rakeBps,
            places =
                TournamentPrizes.placesFor(tournament, pool, playerCount).map { place ->
                    TournamentPrizePlaceDto(
                        place = place.place,
                        amount = place.amount,
                        sponsorBoost = place.sponsorBoost,
                        winnerNickname = winnersByPlace[place.place]?.nickname,
                        winnerUserId = winnersByPlace[place.place]?.userId,
                        paid = paidOut && winnersByPlace.containsKey(place.place),
                    )
                },
            sponsorBoost = tournament.sponsorAmount,
            // A brand's contribution is escrowed whatever the prize model, so a
            // FREE event with a boost is genuinely holding money. Reading only
            // hasMoney here said "nothing is held" while somebody's balance was
            // short by the whole boost.
            escrowed = (tournament.prizeModel.hasMoney || tournament.sponsorAmount > BigDecimal.ZERO) && !paidOut,
            paidOut = paidOut,
        )
    }

    /**
     * The viewer's own row.
     *
     * Before the first game there is no rank, only a seed — the arena has not
     * scored anything yet, and showing "#87" as if it were a standing would
     * misrepresent a lottery of rating order as a result.
     */
    fun toMeDto(
        player: TournamentPlayer,
        rank: Int?,
        pointsToPrizeZone: Int?,
        prizeChance: Int?,
        prizeChanceIfWin: Int?,
    ): TournamentMeDto {
        val started = player.tournament.status != TournamentStatus.SCHEDULED
        val previousRank = player.previousRank

        return TournamentMeDto(
            joined = player.status != TournamentPlayerStatus.WITHDRAWN,
            status = player.status,
            seed = rank.takeIf { !started },
            rank = rank.takeIf { started },
            points = player.points,
            gamesPlayed = player.gamesPlayed,
            onFire = player.onFire,
            prize = player.prize,
            pointsToPrizeZone = pointsToPrizeZone,
            // A lower number is a better place, so the delta is previous minus
            // current: climbing from 8th to 6th reads as +2, not -2.
            rankDelta =
                if (started && rank != null && previousRank != null) {
                    previousRank - rank
                } else {
                    null
                },
            prizeChance = prizeChance,
            prizeChanceIfWin = prizeChanceIfWin,
        )
    }

    fun toStandingDto(
        player: TournamentPlayer,
        rank: Int,
        lastScores: List<Int>,
        prize: BigDecimal,
        viewerId: Long?,
        isFollowing: Boolean,
    ): TournamentStandingDto =
        TournamentStandingDto(
            rank = rank,
            userId = player.user.id ?: 0L,
            nickname = player.user.nickname,
            avatarUrl = player.user.avatarUrl,
            rating = player.seedRating,
            title = player.user.title,
            reputation = player.user.reputation,
            points = player.points,
            gamesPlayed = player.gamesPlayed,
            onFire = player.onFire,
            lastScores = lastScores,
            prize = prize,
            place = player.place,
            me = viewerId != null && player.user.id == viewerId,
            following = isFollowing,
        )

    fun toEligibilityDto(result: TournamentEligibilityResult): TournamentEligibilityDto =
        TournamentEligibilityDto(
            eligible = result.eligible,
            joined = result.joined,
            lateJoinOpen = result.lateJoinOpen,
            full = result.full,
            requirements =
                result.requirements.map {
                    TournamentRequirementDto(
                        key = it.key,
                        met = it.met,
                        current = it.current,
                        atLeast = it.atLeast,
                        atMost = it.atMost,
                    )
                },
        )
}
