package com.playchess2earn.chess.user

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * One mailbox, one account, whatever case the address arrives in.
 *
 * Every mail server treats `Moykine@gmail.com` and `moykine@gmail.com` as one
 * address; the lookups did not. A player who signed up with a password in mixed
 * case and later pressed the Google button — Google reports the address
 * lower-cased — got a second account instead of the first one linked, and a
 * password reset typed in another case silently did nothing (EG-427).
 */
class UserEmailCaseRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    private fun account(
        email: String,
        nickname: String,
    ) = users.save(User(email = email, nickname = nickname, roles = listOf(UserRole.USER)))

    @Test
    fun `an address typed in another case finds the account`() {
        // Stored as typed, the way sign-up kept it before it lower-cased.
        val id = account("Moykine@Gmail.com", "moykine").id

        assertThat(users.findByEmailIgnoringCase("moykine@gmail.com")?.id).isEqualTo(id)
        assertThat(users.findByEmailIgnoringCase("MOYKINE@GMAIL.COM")?.id).isEqualTo(id)
    }

    @Test
    fun `an address that differs in more than case is another account`() {
        account("alex@x.com", "alex")

        assertThat(users.findByEmailIgnoringCase("alex1@x.com")).isNull()
        assertThat(users.findByEmailIgnoringCase("alex@x.co")).isNull()
    }
}
