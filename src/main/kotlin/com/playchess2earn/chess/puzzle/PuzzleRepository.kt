package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PuzzleRepository : JpaRepository<Puzzle, Long> {
    /**
     * Candidates in a rating band, seeking into the `(rating, sort_key)` index
     * from a random point rather than sorting the band by `random()`.
     *
     * [limit] should over-fetch: the caller still filters out puzzles the user
     * has seen or solved, and asking for exactly what is needed would routinely
     * come back short.
     */
    @Query(
        value = """
            SELECT * FROM puzzles
            WHERE enabled
              AND rating BETWEEN :minRating AND :maxRating
              AND sort_key >= :fromKey
            ORDER BY rating, sort_key
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findCandidates(
        @Param("minRating") minRating: Int,
        @Param("maxRating") maxRating: Int,
        @Param("fromKey") fromKey: Double,
        @Param("limit") limit: Int,
    ): List<Puzzle>

    fun countByEnabledTrue(): Long

    fun findByLichessId(lichessId: String): Puzzle?
}
