package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.service.MoneyService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
public class MoneyServiceImpl implements MoneyService {

    @Override
    public boolean hasMoneyOnBalance(User user, BigDecimal amount) {
        //TODO
        return true;
    }

    @Override
    public void reserve(User user, String lobbyId, BigDecimal amount) {
        //TODO
    }

    @Override
    public void cancelReserve(String lobbyId) {
        //TODO cancel reserve by lobby id
    }

    @Override
    public void takeCommission(User user) {
        //TODO take commission for cancel game
    }

}
