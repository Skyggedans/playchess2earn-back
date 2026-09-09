package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.*


/**
 * Whether a finished game off this posting counts for rating.
 *
 * A tournament game carries no stake — the tournament holds the money — so
 * rating it on the bet alone would silently make every arena game casual,
 * contradicting the "Rated" chip the tournament page shows.
 *
 * One definition because it has to be one answer: `GameService.settleRating`
 * decides whether Glicko-2 runs, and the profile's game history decides what to
 * call the row. They were the same expression written twice, and the history
 * only had half of it — so a free tournament game was labelled casual, and its
 * real rating change was hidden behind that label.
 */
val LobbyGame.isRated: Boolean
    get() = bet > BigDecimal.ZERO || type == GameType.TOURNAMENT

@Entity
@Table(name = "lobby")
class LobbyGame(
    @Id
    val id: String = GameIdGenerator.generateId(),

    @Column
    val bet: BigDecimal,

    @Column
    val time: Int = 0,

    @Column
    val timeIncrement: Int = 0,

    @Column
    @Enumerated(EnumType.STRING)
    val timeLimit: GameTimeLimit,

    @Column
    val ratingRangeMin: Int = -750,

    @Column
    val ratingRangeMax: Int = 750,

    @Column
    @Enumerated(EnumType.STRING)
    val variant: GameVariant,

    @Column
    val recordable: Boolean,

    @Column
    @Enumerated(EnumType.STRING)
    val side: GameSideSelection,

    @ManyToOne(fetch = FetchType.EAGER)
    val whitePlayer: User? = null,

    @ManyToOne(fetch = FetchType.EAGER)
    val blackPlayer: User? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val status: LobbyGameStatus = LobbyGameStatus.WAIT,

    @Column
    val creatorNickname: String,

    @Column
    val acceptedNickname: String? = null,

    @Column
    val commission: BigDecimal = BigDecimal(0),

    @Column
    @Enumerated(EnumType.STRING)
    val type: GameType,

    @Column
    val nicknameToChallenge: String? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "creator_id", referencedColumnName = "id", nullable = true)
    val creator: User,

    /**
     * The arena that created this pairing, if any. A plain id and not an
     * association on purpose: `lobby` must not gain a dependency on
     * `tournament` — the edge points the other way, and a foreign key here
     * would be one.
     */
    @Column(name = "tournament_id", length = 16)
    val tournamentId: String? = null,
) : AbstractEntity()

fun LobbyGame.copy(
    bet: BigDecimal = this.bet,
    time: Int = this.time,
    timeIncrement: Int = this.timeIncrement,
    timeLimit: GameTimeLimit = this.timeLimit,
    ratingRangeMin: Int = this.ratingRangeMin,
    ratingRangeMax: Int = this.ratingRangeMax,
    variant: GameVariant = this.variant,
    recordable: Boolean = this.recordable,
    side: GameSideSelection = this.side,
    whitePlayer: User? = this.whitePlayer,
    blackPlayer: User? = this.blackPlayer,
    status: LobbyGameStatus = this.status,
    creatorNickname: String = this.creatorNickname,
    acceptedNickname: String? = this.acceptedNickname,
    commission: BigDecimal = this.commission,
    type: GameType = this.type,
    nicknameToChallenge: String? = this.nicknameToChallenge,
    creator: User = this.creator,
    tournamentId: String? = this.tournamentId,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): LobbyGame = LobbyGame(
    id = this.id,
    bet = bet,
    time = time,
    timeIncrement = timeIncrement,
    timeLimit = timeLimit,
    ratingRangeMin = ratingRangeMin,
    ratingRangeMax = ratingRangeMax,
    variant = variant,
    recordable = recordable,
    side = side,
    whitePlayer = whitePlayer,
    blackPlayer = blackPlayer,
    status = status,
    creatorNickname = creatorNickname,
    acceptedNickname = acceptedNickname,
    commission = commission,
    type = type,
    nicknameToChallenge = nicknameToChallenge,
    creator = creator,
    tournamentId = tournamentId,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}

object GameIdGenerator {
    private const val ALLOWED_CHARACTERS =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    fun generateId(length: Int = 8): String {
        val rng = SecureRandom()

        return (0 until length).map { ALLOWED_CHARACTERS[rng.nextInt(ALLOWED_CHARACTERS.length)] }.joinToString("")
    }
}

