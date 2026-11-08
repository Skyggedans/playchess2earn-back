package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import jakarta.validation.Validation
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

/**
 * A withdrawal is asked for in whole cents (EG-692).
 *
 * `MoneyService` refuses to hold a fraction of a cent, but by then the filing
 * has already spent the player's e-mail code. Refused here, the request is a
 * 400 before the code is looked at.
 */
class CryptoWithdrawalRequestValidationTest {
    private val validator: Validator = Validation.buildDefaultValidatorFactory().validator

    @ParameterizedTest
    @ValueSource(strings = ["5", "5.01", "1000.00"])
    fun `an amount in whole cents is a valid withdrawal`(amount: String) {
        assertThat(validator.validate(request(BigDecimal(amount)))).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["5.005", "0.001", "99.999"])
    fun `a withdrawal of a fraction of a cent is refused`(amount: String) {
        assertThat(validator.validate(request(BigDecimal(amount))).map { it.propertyPath.toString() }).containsExactly("amount")
    }

    private fun request(amount: BigDecimal) =
        CryptoWithdrawalRequestDto(
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = "TQrY8mVJ6yYQnBjJ5pJ9r4sVx2fBm3Hk2N",
            amount = amount,
        )
}
