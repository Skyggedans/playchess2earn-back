package com.playchess2earn.chess.user

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.acceptedLength
import com.playchess2earn.chess.user.dto.UserUpdateDto
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The profile's free text holds whatever reaches it, against Postgres (EG-500).
 *
 * `UserUpdateDto` lets a bio run to 5000 characters, and `users.bio` was the
 * varchar(255) an unqualified String gets: a longer "about me" failed on save,
 * and the advice that catches the failure answered 409 "That value is already
 * taken". The avatar had the same ceiling under a value nobody here chooses:
 * Google's picture URL, which can run past a thousand characters.
 */
class UserProfileTextRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Test
    fun `a bio as long as the profile form accepts is stored whole`() {
        val accepted = acceptedLength(UserUpdateDto::class, "bio")
        // Cyrillic on purpose: the column counts characters, not bytes, and
        // most of these take two bytes each in UTF-8.
        val bio = "Играю в шахматы с детства. ".repeat(accepted).take(accepted)

        val id = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER), bio = bio)).id

        entityManager.flush()
        entityManager.clear()

        assertThat(users.findById(id!!).get().bio).isEqualTo(bio)
    }

    @Test
    fun `a Google picture URL of any length is kept whole`() {
        // Signing up with Google stores the account's `picture` as it comes,
        // and a sign-up that cannot be saved can never be retried into one.
        val picture = "https://lh3.googleusercontent.com/a-/ALV-UjX" + "Q4kz9_Yb2mWf7Rt".repeat(70) + "=s96-c"

        val id = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER), avatarUrl = picture)).id

        entityManager.flush()
        entityManager.clear()

        assertThat(users.findById(id!!).get().avatarUrl).isEqualTo(picture).hasSizeGreaterThan(1000)
    }
}
