package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import org.springframework.cache.annotation.Cacheable
import java.io.Serializable


@Entity
@Table(name = "moves")
@IdClass(MoveId::class)
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class GameMove(
    @Id
    val gameId: String = "",

    @Id
    val number: Int,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId("gameId")
    val game: Game,

    @Column
    val fromSquare: String,

    @Column
    val toSquare: String,

    @Column
    val piece: Char,

    @Column
    val san: String? = null,

    @Column
    val uci: String,

    @Column
    @Enumerated(EnumType.STRING)
    val side: GameSide,

    @Column
    val time: Long,

    @Column
    val isDrop: Boolean? = null,

    @Column
    val whitePlayerTime: Int,

    @Column
    val blackPlayerTime: Int,
) : AbstractEntity()

@Embeddable
private data class MoveId(
    val gameId: String,
    val number: Int
) : Serializable
