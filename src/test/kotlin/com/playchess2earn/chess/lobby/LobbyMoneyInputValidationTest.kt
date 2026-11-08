package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyCommissionDto
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.lobby.dto.MatchmakingSearchDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import jakarta.validation.Validation
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal

/**
 * Every amount a player types into the lobby is whole cents (EG-692).
 *
 * `MoneyService` refuses a hold of a fraction of a cent, which is what keeps
 * the ledger from minting one. These constraints refuse it at the door
 * instead, as a 400 on the request rather than on whatever step reserves it —
 * for a matchmaking search that step is the accept, a pairing later.
 */
class LobbyMoneyInputValidationTest {
    private val validator: Validator = Validation.buildDefaultValidatorFactory().validator

    @ParameterizedTest
    @ValueSource(strings = ["0", "5", "5.01"])
    fun `a bet in whole cents is a valid lobby bet`(bet: String) {
        assertThat(validator.validate(create(BigDecimal(bet)))).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(strings = ["5.005", "0.001"])
    fun `a lobby bet with a fraction of a cent is refused`(bet: String) {
        assertThat(validator.validate(create(BigDecimal(bet))).map { it.propertyPath.toString() }).containsExactly("bet")
    }

    @ParameterizedTest
    @ValueSource(strings = ["5.005", "0.015"])
    fun `a boost with a fraction of a cent is refused`(commission: String) {
        val violations = validator.validate(LobbyCommissionDto(id = "lobby-1", commission = BigDecimal(commission)))

        assertThat(violations.map { it.propertyPath.toString() }).containsExactly("commission")
    }

    @ParameterizedTest
    @ValueSource(strings = ["5.005", "0.001"])
    fun `a matchmaking bet with a fraction of a cent is refused`(bet: String) {
        assertThat(validator.validate(search(BigDecimal(bet))).map { it.propertyPath.toString() }).containsExactly("bet")
    }

    private fun create(bet: BigDecimal) =
        LobbyGameCreateDto(
            bet = bet,
            time = 3,
            timeIncrement = 2,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            type = GameType.PUBLIC,
        )

    private fun search(bet: BigDecimal) =
        MatchmakingSearchDto(
            bet = bet,
            time = 3,
            timeIncrement = 2,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
        )
}
