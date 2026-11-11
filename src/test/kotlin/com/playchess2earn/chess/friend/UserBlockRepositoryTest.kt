package com.playchess2earn.chess.friend

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The block rows, against a real Postgres (EG-734).
 *
 * Idempotent on the engine, as a bookmark is: a double tap must leave one row
 * and must not poison the transaction with a caught unique violation.
 */
class UserBlockRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var repository: UserBlockRepository

    @Test
    fun `blocking the same player twice leaves one row`() {
        repository.insertIfAbsent(blockerId = 1L, blockedId = 2L)
        repository.insertIfAbsent(blockerId = 1L, blockedId = 2L)

        assertThat(repository.count()).isEqualTo(1)
        assertThat(repository.existsByBlockerIdAndBlockedId(1L, 2L)).isTrue()
    }

    @Test
    fun `a block points one way`() {
        repository.insertIfAbsent(blockerId = 1L, blockedId = 2L)

        assertThat(repository.existsByBlockerIdAndBlockedId(2L, 1L)).isFalse()
        assertThat(repository.existsEitherWay(2L, 1L)).isTrue()
        assertThat(repository.existsEitherWay(1L, 3L)).isFalse()
    }

    @Test
    fun `unblocking removes only that block, and one that is not there is not an error`() {
        repository.insertIfAbsent(blockerId = 1L, blockedId = 2L)
        repository.insertIfAbsent(blockerId = 1L, blockedId = 3L)

        repository.deleteByBlockerIdAndBlockedId(1L, 2L)
        repository.deleteByBlockerIdAndBlockedId(1L, 9L)

        assertThat(repository.existsByBlockerIdAndBlockedId(1L, 2L)).isFalse()
        assertThat(repository.existsByBlockerIdAndBlockedId(1L, 3L)).isTrue()
    }
}
