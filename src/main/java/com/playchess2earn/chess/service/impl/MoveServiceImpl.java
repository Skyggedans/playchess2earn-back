package com.playchess2earn.chess.service.impl;

import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.repository.GameMoveRepository;
import com.playchess2earn.chess.service.MoveService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class MoveServiceImpl implements MoveService {

    @Autowired
    private GameMoveRepository gameMoveRepository;

    @Override
    public GameMove create(Move move, Side side, long currentTime) {
        GameMove gameMove = new GameMove();
        gameMove.setFromSquare(move.getFrom());
        gameMove.setToSquare(move.getTo());
        gameMove.setPromotion(move.getPromotion());
        gameMove.setSide(side);
        gameMove.setTime(currentTime);
        gameMoveRepository.save(gameMove);
        return gameMove;
    }

}
