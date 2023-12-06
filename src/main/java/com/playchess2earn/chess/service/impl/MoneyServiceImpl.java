package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.service.MoneyService;
import org.springframework.stereotype.Service;

@Service
public class MoneyServiceImpl implements MoneyService {

    @Override
    public boolean hasMoneyOnBalance(User user, String amount) {
        //TODO
        return true;
    }

    @Override
    public void reserve(User user, String amount) {
        //TODO
    }

}
