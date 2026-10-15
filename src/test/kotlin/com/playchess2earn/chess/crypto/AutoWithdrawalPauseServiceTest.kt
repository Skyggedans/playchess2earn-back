package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.event.AutoWithdrawalPausedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal

/**
 * Both `CryptoWithdrawalService.reject` and `CryptoWithdrawalSettlement.fail`
 * return a filed withdrawal's reserve to the balance. That reserve is the
 * scheduler's only idempotency key, so without switching the instruction off
 * here the next tick reads the same excess and refiles the identical request
 * — forever, and for an on-chain failure with no human anywhere in the path.
 */
class AutoWithdrawalPauseServiceTest {
    private val cryptoAutoWithdrawalRepository = mock(CryptoAutoWithdrawalRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val service = AutoWithdrawalPauseService(cryptoAutoWithdrawalRepository, eventPublisher)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun withdrawal(filedByAutoWithdrawal: Boolean) =
        CryptoWithdrawal(
            id = 1L,
            user = user,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xdest",
            amount = BigDecimal("100"),
            amountUsd = BigDecimal("100"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("100"),
            netAmount = BigDecimal("99"),
            status = CryptoWithdrawalStatus.REJECTED,
            filedByAutoWithdrawal = filedByAutoWithdrawal,
        )

    @Test
    fun `a rejected filing pauses the instruction and notifies its owner`() {
        service.pauseIfAutoFiled(withdrawal(filedByAutoWithdrawal = true), failed = false)

        verify(cryptoAutoWithdrawalRepository).disableForUser(1L)
        verify(eventPublisher).publishEvent(AutoWithdrawalPausedEvent(userId = 1L, failed = false, withdrawalId = 1L))
    }

    @Test
    fun `a failed filing pauses the instruction and notifies its owner`() {
        service.pauseIfAutoFiled(withdrawal(filedByAutoWithdrawal = true), failed = true)

        verify(cryptoAutoWithdrawalRepository).disableForUser(1L)
        verify(eventPublisher).publishEvent(AutoWithdrawalPausedEvent(userId = 1L, failed = true, withdrawalId = 1L))
    }

    @Test
    fun `a manually-submitted withdrawal never touches any instruction`() {
        // filedByAutoWithdrawal false is exactly the manual case: a human
        // decided to send this one, so its rejection says nothing about
        // whether a standing instruction is safe to keep running.
        service.pauseIfAutoFiled(withdrawal(filedByAutoWithdrawal = false), failed = false)

        verify(cryptoAutoWithdrawalRepository, never()).disableForUser(anyLong())
        verify(eventPublisher, never()).publishEvent(nn(any(AutoWithdrawalPausedEvent::class.java)))
    }

    @Test
    fun `a manually-submitted failure never touches any instruction either`() {
        service.pauseIfAutoFiled(withdrawal(filedByAutoWithdrawal = false), failed = true)

        verify(cryptoAutoWithdrawalRepository, never()).disableForUser(anyLong())
        verify(eventPublisher, never()).publishEvent(nn(any(AutoWithdrawalPausedEvent::class.java)))
    }
}
