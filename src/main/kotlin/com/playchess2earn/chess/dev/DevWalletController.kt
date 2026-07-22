package com.playchess2earn.chess.dev

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import jakarta.validation.constraints.Positive
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/**
 * Dev-only wallet seeding. Exists ONLY under the `dev` Spring profile — there is
 * no bean, and therefore no route, in any other profile (prod included), so it
 * cannot leak into a real deployment.
 *
 * It tops up a USD balance without an on-chain deposit, so the game-money loop
 * (reserve → settle → rake, with `money.enforce=on`) can be exercised locally
 * without first standing up the deposit chain. It writes an ordinary ADJUSTMENT
 * ledger row through [MoneyService.credit] — the same public API a real deposit
 * uses — so seeded funds are indistinguishable downstream.
 */
@Profile("dev")
@RestController
@RequestMapping("/dev/wallet")
class DevWalletController(
    private val moneyService: MoneyService,
    private val userService: UserService,
    private val userRepository: UserRepository,
) {
    @PostMapping("/credit")
    fun credit(
        authentication: Authentication,
        @Valid @RequestBody request: DevCreditRequest,
    ): DevBalanceDto {
        val user =
            request.nickname
                ?.let {
                    userRepository.findByNickname(it)
                        ?: throw ApiException(HttpStatus.NOT_FOUND, "No user '$it'")
                }
                ?: userService.getAuthenticatedUser(authentication)

        moneyService.credit(
            user = user,
            amount = request.amountUsd,
            type = BalanceTxType.ADJUSTMENT,
            referenceType = "DevSeed",
            referenceId = null,
        )

        val balance = moneyService.findBalance(user)

        return DevBalanceDto(
            nickname = user.nickname,
            availableUsd = balance?.availableAmount ?: BigDecimal.ZERO,
            pendingUsd = balance?.pendingAmount ?: BigDecimal.ZERO,
        )
    }
}

data class DevCreditRequest(
    /** Target nickname; when omitted, the authenticated caller is credited. */
    val nickname: String? = null,
    @field:Positive
    val amountUsd: BigDecimal,
)

data class DevBalanceDto(
    val nickname: String,
    val availableUsd: BigDecimal,
    val pendingUsd: BigDecimal,
)
