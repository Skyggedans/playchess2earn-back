package com.playchess2earn.chess.clienterror

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.Date

/**
 * One row of the admin summary: every report sharing a fingerprint and a kind
 * since the window started, with one message to recognise it by.
 */
data class ClientErrorGroup(
    val fingerprint: String,
    val kind: String,
    val sampleMessage: String,
    val count: Long,
    val lastSeenAt: Date?,
)

@Repository
interface ClientErrorRepository : JpaRepository<ClientError, Long> {
    /**
     * The admin listing, newest first, narrowed by whichever filters are set.
     *
     * Nullable parameters in JPQL rather than a `Specification`: Hibernate
     * infers a `:x is null` parameter's type from the attribute it is
     * compared with (the `GameRepository.findLive` shape), and an interface
     * method is what the no-context controller tests can mock. That inference
     * holds for the string and the long but NOT for the timestamp — Postgres
     * answered "could not determine data type of parameter $5" to a null
     * `:since` — so [since] is always bound; the caller passes the epoch for
     * "no lower bound".
     */
    @Query(
        value = """
        select c from ClientError c
        where (:kind is null or c.kind = :kind)
          and (:userId is null or c.userId = :userId)
          and c.createdAt >= :since
        order by c.createdAt desc
        """,
        countQuery = """
        select count(c) from ClientError c
        where (:kind is null or c.kind = :kind)
          and (:userId is null or c.userId = :userId)
          and c.createdAt >= :since
        """,
    )
    fun search(
        @Param("kind") kind: String?,
        @Param("userId") userId: Long?,
        @Param("since") since: Date,
        pageable: Pageable,
    ): Page<ClientError>

    /** The groups seen since [since], loudest first. */
    @Query(
        """
        select new com.playchess2earn.chess.clienterror.ClientErrorGroup(
            c.fingerprint,
            c.kind,
            max(c.message),
            count(c),
            max(c.createdAt)
        )
        from ClientError c
        where c.createdAt >= :since
        group by c.fingerprint, c.kind
        order by count(c) desc
        """,
    )
    fun summarise(
        @Param("since") since: Date,
        pageable: Pageable,
    ): List<ClientErrorGroup>

    /**
     * Deletes up to 5000 of the oldest rows past [before]; the sweep loops on
     * it. Native because JPQL has no `limit` inside a delete, and one statement
     * over a whole backlog holds its lock for the whole backlog.
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
        delete from client_errors
        where id in (
            select id from client_errors
            where created_at < :before
            order by id
            limit 5000
        )
        """,
    )
    fun deleteOldestBatch(
        @Param("before") before: Date,
    ): Int
}
