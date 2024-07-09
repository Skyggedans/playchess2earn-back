package com.playchess2earn.chess.service

import com.playchess2earn.chess.entity.User
import java.math.BigDecimal

interface MoneyService {
    fun hasMoneyOnBalance(user: User, amount: BigDecimal): Boolean
    fun reserve(user: User, lobbyGameId: String, amount: BigDecimal)
    fun cancelReserve(lobbyGameId: String)
    fun takeCommission(user: User)
}