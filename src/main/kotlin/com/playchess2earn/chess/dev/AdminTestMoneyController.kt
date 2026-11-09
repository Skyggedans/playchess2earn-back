package com.playchess2earn.chess.dev

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.UserRepository
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/** Test money for the stand (EG-709). */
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
    ): DevBalanceDto = throw UnsupportedOperationException("EG-709")
}

data class TestCreditRequest(
    @field:NotBlank
    val nickname: String,
    @field:Positive
    @field:DecimalMax("10000")
    @field:Digits(integer = 5, fraction = 2)
    val amountUsd: BigDecimal,
)
