package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface GameBookmarkRepository : JpaRepository<GameBookmark, Long> {
    /**
     * Marks [gameId] for [userId], unless it is already marked.
     *
     * Native and `ON CONFLICT DO NOTHING` rather than check-then-insert: a
     * double tap, or the same tap from two tabs, would otherwise raise the
     * unique violation, and a caught violation still fails the transaction —
     * Postgres marks it rollback-only and refuses every later statement in it
     * (EG-622). Here the loser of the race inserts nothing and both callers
     * see one bookmark.
     *
     * `@Transactional` because `flushAutomatically` needs a real one and a
     * caller need not have brought any; REQUIRED, so it still joins one that
     * exists. Deliberately not `clearAutomatically`, which would detach
     * entities the caller still holds.
     */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into game_bookmarks (user_id, game_id, created_at, updated_at)
        values (:userId, :gameId, now(), now())
        on conflict (user_id, game_id) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
    )

    /** Unmarks it. Removing one that is not there is not an error. */
    @IgnorableReturnValue
    @Transactional
    @Modifying
    fun deleteByUserIdAndGameId(
        userId: Long,
        gameId: String,
    )

    /**
     * Which of [gameIds] [userId] has marked — one statement for a whole page
     * of history, because asking per row would cost a round trip per round to
     * say "no", exactly as the fair-play refunds would.
     */
    @Query("select b.gameId from GameBookmark b where b.userId = :userId and b.gameId in :gameIds")
    fun findBookmarkedGameIds(
        @Param("userId") userId: Long,
        @Param("gameIds") gameIds: Collection<String>,
    ): List<String>
}
