package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.io.Serializable
import java.time.Instant

/**
 * Where a round's recap in one language stands (EG-803).
 *
 * GENERATING is one request's claim on writing it, READY the recap itself. A
 * recap that failed leaves no row, so the next request writes it again.
 */
enum class GameNarrativeStatus { GENERATING, READY }

/** Composite key — one recap per (game, round, language). */
data class GameNarrativeId(
    val gameId: String = "",
    val roundNumber: Int = 0,
    val lang: String = "",
) : Serializable

/**
 * The AI recap of one round in one site language (EG-803), written once and
 * kept. It was one recap per round on `game_analyses`, rewritten whenever the
 * language asked for changed.
 *
 * Written only through [GameNarrativeRepository]'s statements: the row is also
 * the single flight that keeps two requests — on two replicas — from both
 * paying for the same recap.
 */
@Entity
@Table(name = "game_narratives")
@IdClass(GameNarrativeId::class)
class GameNarrative(
    @Id
    @Column(name = "game_id")
    val gameId: String,
    @Id
    @Column(name = "round_number")
    val roundNumber: Int,
    /** One of `SiteLanguages.SUPPORTED`. */
    @Id
    @Column(name = "lang", length = 8)
    val lang: String,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: GameNarrativeStatus,
    /** The recap; null while it is being written. */
    @Column(name = "recap_text", columnDefinition = "TEXT")
    val text: String? = null,
    /** The writing request's own token; only it may store or give up the recap. */
    @Column(name = "claim_token", length = 36)
    val claimToken: String? = null,
    /** When the claim was taken; one older than the call can take is taken over. */
    @Column(name = "claimed_at")
    val claimedAt: Instant? = null,
) : AbstractEntity()

interface GameNarrativeRepository : JpaRepository<GameNarrative, GameNarrativeId> {
    /** The round's recap in [lang], once it is written; null before. */
    @Query(
        nativeQuery = true,
        value = """
            select recap_text from game_narratives
            where game_id = :gameId and round_number = :roundNumber and lang = :lang and status = 'READY'
        """,
    )
    fun findReadyText(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("lang") lang: String,
    ): String?

    /**
     * Takes the round's recap in [lang] for [token] to write: 1 if this call
     * took it, 0 if it is written already or another request is writing it.
     * A claim older than [ttlSeconds] is taken over — its request died or hung.
     *
     * One conditional upsert, so two requests on two replicas cannot both win:
     * the second insert waits on the first's row and then finds the claim
     * fresh. Native `ON CONFLICT` rather than read-then-save, for the reason
     * the coach's counter gives (EG-622).
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into game_narratives (game_id, round_number, lang, status, claim_token, claimed_at, created_at, updated_at)
            values (:gameId, :roundNumber, :lang, 'GENERATING', :token, now(), now(), now())
            on conflict (game_id, round_number, lang)
            do update set claim_token = excluded.claim_token, claimed_at = excluded.claimed_at, updated_at = now()
            where game_narratives.status = 'GENERATING'
              and game_narratives.claimed_at < now() - :ttlSeconds * interval '1 second'
        """,
    )
    fun claim(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("lang") lang: String,
        @Param("token") token: String,
        @Param("ttlSeconds") ttlSeconds: Long,
    ): Int

    /**
     * Writes the recap under [token]'s claim: 1, or 0 when the claim was taken
     * over meanwhile and the request that took it writes the recap instead.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            update game_narratives
            set status = 'READY', recap_text = :text, claim_token = null, updated_at = now()
            where game_id = :gameId and round_number = :roundNumber and lang = :lang
              and status = 'GENERATING' and claim_token = :token
        """,
    )
    fun store(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("lang") lang: String,
        @Param("token") token: String,
        @Param("text") text: String,
    ): Int

    /** Gives up [token]'s claim on a recap that was not written; a written one is never removed. */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            delete from game_narratives
            where game_id = :gameId and round_number = :roundNumber and lang = :lang
              and status = 'GENERATING' and claim_token = :token
        """,
    )
    fun release(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("lang") lang: String,
        @Param("token") token: String,
    ): Int
}
