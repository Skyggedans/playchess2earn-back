package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Token
import org.springframework.data.jpa.repository.JpaRepository
import java.util.*

interface TokenRepository : JpaRepository<Token, Long> {
    fun findByToken(token: String): Optional<Token>
}