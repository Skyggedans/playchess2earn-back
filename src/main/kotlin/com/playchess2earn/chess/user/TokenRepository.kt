package com.playchess2earn.chess.user

import org.springframework.data.jpa.repository.JpaRepository
import java.util.*


interface TokenRepository : JpaRepository<Token, Long> {
    fun findByToken(token: String): Optional<Token>

    /**
     * Retires every outstanding token of one kind for one user.
     *
     * Called before minting a replacement: resending a confirmation used to add a
     * row and leave the old ones live, so every link ever sent stayed redeemable
     * and the rows accumulated with no cleanup.
     */
    fun deleteByUserIdAndType(userId: Long, type: TokenType)
}
