package com.playchess2earn.chess.bot

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.isBot
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus

/**
 * The bots' accounts (EG-882), opened the first time a level is played: one
 * per level, BOT next to USER, rated at the level's strength, enabled, with no
 * password and no provider so nobody can sign in as one. A nickname a human
 * already holds is never taken over, and the replica that loses the race to
 * open an account reads the one the other wrote.
 */
class BotAccountsTest {
    private val userRepository = mock(UserRepository::class.java)

    private val transactionManager =
        mock(PlatformTransactionManager::class.java).also {
            given(it.getTransaction(any())).willReturn(mock(TransactionStatus::class.java))
        }

    private val accounts = BotAccounts(userRepository, transactionManager)

    @Test
    fun `a level's account is opened the first time, as a bot nobody can sign in as`() {
        given(userRepository.saveAndFlush(nn(any(User::class.java)))).willAnswer { it.getArgument<User>(0) }

        val rookie = accounts.account(BotLevel.EASY)

        val saved = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).saveAndFlush(nn(saved.capture()))

        assertThat(rookie.nickname).isEqualTo("bot_rookie")
        assertThat(saved.value.roles).containsExactlyInAnyOrder(UserRole.USER, UserRole.BOT)
        assertThat(saved.value.isBot).isTrue()
        assertThat(saved.value.rating).isEqualTo(1000)
        assertThat(saved.value.enabled).isTrue()
        assertThat(saved.value.password).isNull()
        assertThat(saved.value.provider).isNull()
    }

    @Test
    fun `an account already open is played as it is`() {
        given(userRepository.findByNickname("bot_master")).willReturn(botUser(BotLevel.HARD))

        assertThat(accounts.account(BotLevel.HARD).id).isEqualTo(botUser(BotLevel.HARD).id)
        verify(userRepository, never()).saveAndFlush(nn(any(User::class.java)))
    }

    @Test
    fun `a human holding the nickname is never taken over`() {
        given(userRepository.findByNickname("bot_knight")).willReturn(zoe.copyAs("bot_knight"))

        assertThatThrownBy { accounts.account(BotLevel.MEDIUM) }.isInstanceOf(IllegalStateException::class.java)
        verify(userRepository, never()).saveAndFlush(nn(any(User::class.java)))
    }

    @Test
    fun `the replica that loses the race reads the account the other one opened`() {
        given(userRepository.findByNickname("bot_rookie")).willReturn(null, botUser(BotLevel.EASY))
        given(userRepository.saveAndFlush(nn(any(User::class.java)))).willThrow(DataIntegrityViolationException("users_nickname_key"))

        assertThat(accounts.account(BotLevel.EASY).id).isEqualTo(botUser(BotLevel.EASY).id)
    }

    private fun User.copyAs(nickname: String) = User(id = id, email = email, nickname = nickname, roles = roles)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
