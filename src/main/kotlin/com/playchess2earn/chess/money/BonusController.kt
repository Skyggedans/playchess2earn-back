package com.playchess2earn.chess.money

import com.playchess2earn.chess.money.dto.BonusBalanceDto
import com.playchess2earn.chess.money.dto.BonusGrantDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/**
 * The signed-in player's bonus balance (EG-815). Signed in through the
 * catch-all `authenticated` rule; nobody else's bonuses are ever served.
 */
@RestController
@RequestMapping("/bonuses")
class BonusController(
    private val bonusService: BonusService,
    private val userService: UserService,
) {
    @GetMapping
    fun mine(authentication: Authentication): BonusBalanceDto {
        val grants = bonusService.grantsOf(userService.getAuthenticatedUser(authentication).id!!)

        return BonusBalanceDto(
            heldUsd =
                grants
                    .filter { it.status == BonusGrantStatus.ACTIVE }
                    .fold(BigDecimal.ZERO) { acc, grant -> acc.add(grant.amount) },
            grants = grants.map { it.toDto() },
        )
    }

    private fun BonusGrant.toDto(): BonusGrantDto =
        BonusGrantDto(
            id = id!!,
            amountUsd = amount,
            wageringRequiredUsd = wageringRequired,
            wageredUsd = wagered,
            status = status.name,
            source = referenceType,
            grantedAt = createdAt?.time,
            convertedAt = convertedAt?.toEpochMilli(),
            expiresAt = expiresAt?.toEpochMilli(),
        )
}
