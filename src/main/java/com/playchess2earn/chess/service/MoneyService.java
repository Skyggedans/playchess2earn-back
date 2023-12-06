package com.playchess2earn.chess.service;

import com.playchess2earn.chess.entity.User;

public interface MoneyService {

    boolean hasMoneyOnBalance(User user, String amount);

    void reserve(User user, String amount);

}
