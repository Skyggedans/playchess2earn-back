package com.playchess2earn.chess.entity

import jakarta.persistence.*
import java.util.*

@Entity
@Table(name = "tokens")
class Token(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column
    val token: String,

    @Column
    val userId: Long
) : AbstractEntity() {
    constructor(user: User) : this(
        id = null,
        token = UUID.randomUUID().toString(),
        userId = user.id!!
    )
}

fun Token.copy(
    id: Long? = this.id,
    token: String = this.token,
    userId: Long = this.userId
): Token = Token(id = id, token = token, userId = userId)