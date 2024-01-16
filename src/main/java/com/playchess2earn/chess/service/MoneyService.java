package com.playchess2earn.chess.service;

import com.playchess2earn.chess.entity.User;

import java.math.BigDecimal;

public interface MoneyService {

    boolean hasMoneyOnBalance(User user, BigDecimal amount);

    void reserve(User user, String lobbyId, BigDecimal amount);

    void cancelReserve(String lobbyId);

    void takeCommission(User user);

}
