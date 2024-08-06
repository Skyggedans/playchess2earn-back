package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.*
import jakarta.persistence.*
import org.hibernate.annotations.IdGeneratorType
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.generator.BeforeExecutionGenerator
import org.hibernate.generator.EventType
import java.math.BigDecimal
import java.security.SecureRandom
import java.util.*


@Entity
@Table(name = "lobby")
class LobbyGame(
    @Id
    @GameId
    val id: String = "",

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
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}

class GameIdGenerator : BeforeExecutionGenerator {
    private val secureRandom = SecureRandom()

    override fun generate(
        session: SharedSessionContractImplementor?,
        owner: Any?,
        currentValue: Any?,
        eventType: EventType?
    ): Any = generateRandomId(8)

    override fun getEventTypes(): EnumSet<EventType> {
        return EnumSet.of(EventType.INSERT)
    }

    private fun generateRandomId(length: Int): String {
        val stringBuilder = StringBuilder(length)

        for (i in 0 until length) {
            stringBuilder.append(ALLOWED_CHARACTERS[secureRandom.nextInt(ALLOWED_CHARACTERS.length)])
        }

        return stringBuilder.toString()
    }

    companion object {
        private const val ALLOWED_CHARACTERS =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    }
}

@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@IdGeneratorType(GameIdGenerator::class)
private annotation class GameId

