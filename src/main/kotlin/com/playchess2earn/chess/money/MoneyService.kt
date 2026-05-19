package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Service
import java.math.BigDecimal


@Service
class MoneyService {
    fun hasMoneyOnBalance(user: User, amount: BigDecimal): Boolean {
        // TODO
        return true
    }

    fun reserve(user: User, lobbyGameId: String, amount: BigDecimal) {
        // TODO
    }

    fun cancelReserve(lobbyGameId: String) {
        // TODO: cancel reserve by lobby id
    }

    fun takeCommission(user: User) {
        // TODO: take commission for cancel game
    }
}