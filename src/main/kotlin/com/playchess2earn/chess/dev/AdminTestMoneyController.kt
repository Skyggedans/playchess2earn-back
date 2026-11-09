package com.playchess2earn.chess.dev

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/**
 * Test money for the stand (EG-709): an admin credits any account, so staked
 * games can be played there before deposits are live.
 *
 * The bean -- and so the route -- exists only while
 * `money.test-credits-enabled` is on, off by default; it goes off before
 * launch. ADMIN-only by its own rule in `WebSecurityConfig`, as the admin routes
 * have no blanket one. The credit is an ordinary ADJUSTMENT ledger row through
 * [MoneyService.credit], as `/dev/wallet/credit` writes under the dev profile.
 */
@ConditionalOnProperty(prefix = "money", name = ["test-credits-enabled"], havingValue = "true")
@RestController
@RequestMapping("/admin/test-money")
class AdminTestMoneyController(
    private val moneyService: MoneyService,
    private val userRepository: UserRepository,
) {
    @PostMapping("/credit")
    fun credit(
        @Valid @RequestBody request: TestCreditRequest,
    ): DevBalanceDto {
        val user =
            userRepository.findByNickname(request.nickname)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No user '${request.nickname}'")

        moneyService.credit(
            user = user,
            amount = request.amountUsd,
            type = BalanceTxType.ADJUSTMENT,
            referenceType = REFERENCE_TYPE,
            referenceId = null,
        )

        val balance = moneyService.findBalance(user)

        return DevBalanceDto(
            nickname = user.nickname,
            availableUsd = balance?.availableAmount ?: BigDecimal.ZERO,
            pendingUsd = balance?.pendingAmount ?: BigDecimal.ZERO,
        )
    }

    private companion object {
        /** Tells test money apart from a deposit in the ledger. */
        const val REFERENCE_TYPE = "TestCredit"
    }
}

data class TestCreditRequest(
    @field:NotBlank
    val nickname: String,
    @field:Positive
    @field:DecimalMax("10000")
    @field:Digits(integer = 5, fraction = 2)
    val amountUsd: BigDecimal,
)
