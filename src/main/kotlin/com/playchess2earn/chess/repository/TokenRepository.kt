package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Token
import org.springframework.data.repository.CrudRepository
import java.util.*

interface TokenRepository : CrudRepository<Token, Long> {
    fun findByToken(token: String): Optional<Token>
}