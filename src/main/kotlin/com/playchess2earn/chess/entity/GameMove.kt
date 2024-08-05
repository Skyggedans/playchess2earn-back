package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.GameSide
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy

@Entity
@Table(name = "moves")
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class GameMove(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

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
    val number: Int,

    @Column
    val whitePlayerTime: Int,

    @Column
    val blackPlayerTime: Int,
) : AbstractEntity()