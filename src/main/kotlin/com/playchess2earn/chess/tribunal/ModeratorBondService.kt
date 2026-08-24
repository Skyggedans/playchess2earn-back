package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tribunal.dto.ModeratorBondDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The moderator's good-faith bond: posted before the role is granted, settled
 * when they retire.
 *
 * Escrow, not a fee — the money stays the moderator's and sits on their own
 * balance under [MoneyService.REF_MODERATOR_BOND], the same custody path as
 * every other hold. The shape mirrors the sponsor campaign's fund-lock (one
 * holder, one amount, released whole) rather than the tournament prize pool
 * (many holders, one pot).
 *
 * The release rule is the one the client already promises in writing: retire at
 * or above [TribunalModeratorProperties.bondReturnAccuracyPct] and it comes
 * back in full; below it, it is kept. There is deliberately no second rule —
 * auto-slashing on a verdict against the moderator themselves is a promise
 * nothing has published, and an unpublished sanction is a support ticket.
 */
@Service
class ModeratorBondService(
    private val bondRepository: ModeratorBondRepository,
    private val userRepository: UserRepository,
    private val moneyService: MoneyService,
    private val moderatorService: TribunalModeratorService,
    private val tribunalVoteRepository: TribunalVoteRepository,
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val props: TribunalModeratorProperties,
) {
    /** What is held right now — zero unless a bond is standing. */
    @Transactional(readOnly = true)
    fun heldUsd(userId: Long): BigDecimal =
        bondRepository
            .findByUserId(userId)
            ?.takeIf { it.state == ModeratorBondState.HELD }
            ?.amountUsd
            ?: BigDecimal.ZERO

    @Transactional(readOnly = true)
    fun state(userId: Long): ModeratorBondDto = dtoOf(bondRepository.findByUserId(userId))

    /**
     * Posts the bond. Idempotent: a second call while one is held changes
     * nothing and moves no money.
     */
    @Transactional
    fun post(userId: Long): ModeratorBondDto {
        val existing = bondRepository.findByUserId(userId)

        if (existing != null && existing.state == ModeratorBondState.HELD) return dtoOf(existing)

        val user = load(userId)

        try {
            moneyService.reserve(user, MoneyService.REF_MODERATOR_BOND, userId.toString(), props.bondUsd)
        } catch (e: ApiException) {
            // Only the one refusal is translated. `reserve` says "not enough
            // money" with a bare 400; anything else out of the money layer is a
            // different problem, and dressing it as an empty wallet would send
            // the player to make a deposit that fixes nothing.
            if (e.statusCode != HttpStatus.BAD_REQUEST) throw e

            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.BOND_INSUFFICIENT_FUNDS,
                "Your balance does not cover the ${props.bondUsd} bond",
            )
        }

        val bond =
            existing?.copy(state = ModeratorBondState.HELD, settledAt = null, settledAccuracyPct = null)
                ?: ModeratorBond(
                    userId = userId,
                    amountUsd = props.bondUsd,
                    state = ModeratorBondState.HELD,
                    postedAt = Date.from(Instant.now()),
                )

        return dtoOf(bondRepository.save(bond))
    }

    /**
     * Retires: drops the role and settles the bond.
     *
     * **Refuses while the caller holds an unsealed vote on an open case.**
     * Walking away mid-panel is exactly how a case runs out the clock, and the
     * timeout sweeper then reaches a verdict no panel reached — which the
     * accuracy scoring already refuses to score anyone against.
     */
    @Transactional
    fun retire(userId: Long): ModeratorBondDto {
        val user = load(userId)
        val bond = bondRepository.findByUserId(userId)

        requireNoOpenPanel(user.nickname)

        if (UserRole.MODERATOR in user.roles) {
            userRepository.save(user.copy(roles = user.roles - UserRole.MODERATOR))
        }

        if (bond == null || bond.state != ModeratorBondState.HELD) return dtoOf(bond)

        val accuracy = moderatorService.accuracyPct(user.nickname)
        // Never judged returns in full: somebody who posted a bond and was never
        // given a case to review has not fallen short of anything.
        val isReturned = accuracy == null || accuracy >= props.bondReturnAccuracyPct

        if (isReturned) {
            moneyService.cancelReserve(userId, MoneyService.REF_MODERATOR_BOND, userId.toString())
        } else {
            // Releases the hold, then debits the whole amount and credits
            // nobody — the sponsor fee's shape.
            moneyService.settlePot(
                referenceType = MoneyService.REF_MODERATOR_BOND,
                referenceId = userId.toString(),
                entries = mapOf(userId to bond.amountUsd),
                payouts = emptyMap(),
                winType = BalanceTxType.MODERATOR_BOND_SLASHED,
                lossType = BalanceTxType.MODERATOR_BOND_SLASHED,
            )
        }

        return dtoOf(
            bondRepository.save(
                bond.copy(
                    state = if (isReturned) ModeratorBondState.RETURNED else ModeratorBondState.SLASHED,
                    settledAt = Date.from(Instant.now()),
                    settledAccuracyPct = accuracy,
                ),
            ),
        )
    }

    private fun requireNoOpenPanel(nickname: String) {
        val unsealed = tribunalVoteRepository.findAllByReviewerNickname(nickname).filter { it.sealedAt == null }

        if (unsealed.isEmpty()) return

        val isOnOpenCase =
            tribunalCaseRepository
                .findAllById(unsealed.map { it.caseId })
                .any { it.status == CaseStatus.OPEN }

        if (isOnOpenCase) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "Seal your vote on the cases you are on before retiring",
            )
        }
    }

    private fun dtoOf(bond: ModeratorBond?) =
        ModeratorBondDto(
            requiredUsd = props.bondUsd,
            heldUsd = if (bond?.state == ModeratorBondState.HELD) bond.amountUsd else BigDecimal.ZERO,
            state = bond?.state,
            postedAt = bond?.postedAt?.time,
            settledAt = bond?.settledAt?.time,
            returnAccuracyPct = props.bondReturnAccuracyPct,
        )

    private fun load(userId: Long): User =
        userRepository
            .findById(userId)
            .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No user with id $userId") }
}
