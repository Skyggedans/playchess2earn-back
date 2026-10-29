package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * Bookmarking a game, against a real Postgres.
 *
 * The write has to be idempotent on the engine rather than in the caller: a
 * double tap, or the same tap from two tabs, must leave one row and must not
 * poison the transaction. Catching the unique violation cannot do that — the
 * violation marks the transaction rollback-only and every later statement in
 * it fails too (EG-622) — so the insert is `ON CONFLICT DO NOTHING` and this
 * proves it.
 */
class GameBookmarkRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var repository: GameBookmarkRepository

    @Test
    fun `bookmarking the same game twice leaves one row`() {
        repository.insertIfAbsent(userId = 1L, gameId = "g1")
        repository.insertIfAbsent(userId = 1L, gameId = "g1")

        assertThat(repository.findBookmarkedGameIds(1L, listOf("g1"))).containsExactly("g1")
    }

    @Test
    fun `two players can bookmark the same game`() {
        repository.insertIfAbsent(userId = 1L, gameId = "g1")
        repository.insertIfAbsent(userId = 2L, gameId = "g1")

        assertThat(repository.findBookmarkedGameIds(1L, listOf("g1"))).containsExactly("g1")
        assertThat(repository.findBookmarkedGameIds(2L, listOf("g1"))).containsExactly("g1")
    }

    @Test
    fun `a bookmark is only the owner's`() {
        repository.insertIfAbsent(userId = 1L, gameId = "g1")

        assertThat(repository.findBookmarkedGameIds(2L, listOf("g1"))).isEmpty()
    }

    @Test
    fun `removing a bookmark that is not there is not an error`() {
        repository.deleteByUserIdAndGameId(userId = 1L, gameId = "never-bookmarked")

        assertThat(repository.findBookmarkedGameIds(1L, listOf("never-bookmarked"))).isEmpty()
    }

    @Test
    fun `removing a bookmark removes only that one`() {
        repository.insertIfAbsent(userId = 1L, gameId = "g1")
        repository.insertIfAbsent(userId = 1L, gameId = "g2")

        repository.deleteByUserIdAndGameId(userId = 1L, gameId = "g1")

        assertThat(repository.findBookmarkedGameIds(1L, listOf("g1", "g2"))).containsExactly("g2")
    }

    /** One statement for a whole page of history, not one per row. */
    @Test
    fun `a page asks for its bookmarks in one go`() {
        repository.insertIfAbsent(userId = 1L, gameId = "g1")
        repository.insertIfAbsent(userId = 1L, gameId = "g3")

        val found = repository.findBookmarkedGameIds(1L, listOf("g1", "g2", "g3", "g4"))

        assertThat(found).containsExactlyInAnyOrder("g1", "g3")
    }
}
