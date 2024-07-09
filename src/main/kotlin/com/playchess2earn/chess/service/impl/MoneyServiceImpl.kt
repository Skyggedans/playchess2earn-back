package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.service.MoneyService
import org.springframework.stereotype.Service
import java.math.BigDecimal

@Service
class MoneyServiceImpl : MoneyService {
    override fun hasMoneyOnBalance(user: User, amount: BigDecimal): Boolean {
        // TODO
        return true
    }

    override fun reserve(user: User, lobbyGameId: String, amount: BigDecimal) {
        // TODO
    }

    override fun cancelReserve(lobbyGameId: String) {
        // TODO: cancel reserve by lobby id
    }

    override fun takeCommission(user: User) {
        // TODO: take commission for cancel game
    }
}