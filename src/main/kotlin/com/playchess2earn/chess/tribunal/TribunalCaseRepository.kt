package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date


interface TribunalCaseRepository : JpaRepository<TribunalCase, Long> {
    fun findAllByStatusOrderByClosesAtAsc(status: CaseStatus): List<TribunalCase>

    fun findAllByStatusOrderByResolvedAtDesc(status: CaseStatus): List<TribunalCase>

    fun countByStatus(status: CaseStatus): Long

    fun existsByAccusedNicknameAndTypeAndStatus(
        accusedNickname: String,
        type: TribunalCaseType,
        status: CaseStatus,
    ): Boolean

    /**
     * Nicknames that played a rated game with a READY analysis completed on/after
     * [since] — the auto-detector's candidate set. Native (joins games/lobby/
     * game_analyses across modules by table, no code dependency).
     */
    @Query(
        nativeQuery = true,
        value = """
            select distinct nick from (
                select g.white_player_nickname as nick
                from game_analyses ga
                join games g on g.id = ga.game_id
                join lobby l on l.id = g.id
                where ga.status = 'READY' and ga.updated_at >= :since
                  and l.bet > 0 and ga.white_accuracy is not null
                  and g.white_player_nickname is not null
                union
                select g.black_player_nickname
                from game_analyses ga
                join games g on g.id = ga.game_id
                join lobby l on l.id = g.id
                where ga.status = 'READY' and ga.updated_at >= :since
                  and l.bet > 0 and ga.black_accuracy is not null
                  and g.black_player_nickname is not null
            ) t
        """,
    )
    fun findRecentlyAnalyzedRatedNicknames(@Param("since") since: Date): List<String>

    /**
     * [nickname]'s per-game analysis accuracy for their most recent [limit] rated
     * games with a READY analysis, newest first — the auto-detector's rolling
     * window. Native (per-player join over both colours).
     */
    @Query(
        nativeQuery = true,
        value = """
            select acc from (
                select ga.white_accuracy as acc, coalesce(ga.updated_at, ga.created_at) as at
                from game_analyses ga
                join games g on g.id = ga.game_id
                join lobby l on l.id = g.id
                where g.white_player_nickname = :nickname and ga.status = 'READY'
                  and ga.white_accuracy is not null and l.bet > 0
                union all
                select ga.black_accuracy as acc, coalesce(ga.updated_at, ga.created_at) as at
                from game_analyses ga
                join games g on g.id = ga.game_id
                join lobby l on l.id = g.id
                where g.black_player_nickname = :nickname and ga.status = 'READY'
                  and ga.black_accuracy is not null and l.bet > 0
            ) t
            order by t.at desc
            limit :limit
        """,
    )
    fun findRecentRatedAccuracies(
        @Param("nickname") nickname: String,
        @Param("limit") limit: Int,
    ): List<Double>
}
