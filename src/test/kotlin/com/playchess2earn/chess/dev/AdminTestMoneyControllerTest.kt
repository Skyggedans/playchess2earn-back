package com.playchess2earn.chess.dev

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.math.BigDecimal

/**
 * Test money for the stand (EG-709): an admin credits any account, so staked
 * games can be played there before deposits are live.
 *
 * The route exists only behind `money.test-credits-enabled`, off by default,
 * which is what keeps it out of a launched production; that it answers admins
 * alone is `WebSecurityConfigTest`'s row.
 */
class AdminTestMoneyControllerTest {
    private val anna = User(id = 7L, email = "anna@example.com", nickname = "anna", roles = listOf(UserRole.USER), enabled = true)

    private val moneyService = mock(MoneyService::class.java)

    private val userRepository = mock(UserRepository::class.java)

    private val mvc: MockMvc =
        MockMvcBuilders.standaloneSetup(AdminTestMoneyController(moneyService, userRepository)).build()

    @Test
    fun `the named account is credited, and the answer is its balance`() {
        given(userRepository.findByNickname("anna")).willReturn(anna)
        given(moneyService.findBalance(anna)).willReturn(UserBalance(user = anna, availableAmount = BigDecimal("250.00")))

        credit("""{"nickname":"anna","amountUsd":250}""")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.nickname").value("anna"))
            .andExpect(jsonPath("$.availableUsd").value(250.00))

        verify(moneyService).credit(anna, BigDecimal("250"), BalanceTxType.ADJUSTMENT, "TestCredit", null)
    }

    @Test
    fun `an unknown nickname is a 404, and nothing is credited`() {
        credit("""{"nickname":"nobody","amountUsd":10}""").andExpect(status().isNotFound)

        verify(moneyService, never()).credit(nn(any(User::class.java)), nn(any(BigDecimal::class.java)), nn(any(BalanceTxType::class.java)), anyString(), anyString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "-5", "10000.01", "5.005"])
    fun `an amount that is not a positive whole-cent sum up to 10000 is refused`(amount: String) {
        given(userRepository.findByNickname("anna")).willReturn(anna)

        credit("""{"nickname":"anna","amountUsd":$amount}""").andExpect(status().isBadRequest)
    }

    @Test
    fun `the route exists only while test credits are switched on`() {
        val runner =
            ApplicationContextRunner()
                .withBean(MoneyService::class.java, { moneyService })
                .withBean(UserRepository::class.java, { userRepository })
                .withUserConfiguration(AdminTestMoneyController::class.java)

        runner.run { assertThat(it).doesNotHaveBean(AdminTestMoneyController::class.java) }
        runner
            .withPropertyValues("money.test-credits-enabled=false")
            .run { assertThat(it).doesNotHaveBean(AdminTestMoneyController::class.java) }
        runner
            .withPropertyValues("money.test-credits-enabled=true")
            .run { assertThat(it).hasSingleBean(AdminTestMoneyController::class.java) }
    }

    private fun credit(body: String) =
        mvc.perform(post("/admin/test-money/credit").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).content(body))

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
