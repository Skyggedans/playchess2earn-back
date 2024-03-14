package com.playchess2earn.chess.service.impl;

import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.enums.GameMoveStatus;
import com.playchess2earn.chess.repository.GameMoveRepository;
import com.playchess2earn.chess.service.MoveService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class MoveServiceImpl implements MoveService {

    @Autowired
    private GameMoveRepository gameMoveRepository;

    @Override
    public GameMove create(Move move, Piece piece, Side side, String uci, long currentTime, int whitePlayerTime,
            int blackPlayerTime) {
        GameMove gameMove = new GameMove();
        gameMove.setFromSquare(move.getFrom());
        gameMove.setToSquare(move.getTo());
        gameMove.setPiece(piece);
        gameMove.setFenSymbol(piece.getFenSymbol());
        gameMove.setSanSymbol(piece.getSanSymbol());
        gameMove.setSide(side);
        gameMove.setTime(currentTime);
        gameMove.setWhitePlayerTime(whitePlayerTime);
        gameMove.setBlackPlayerTime(blackPlayerTime);
        gameMove.setStatus(GameMoveStatus.MOVE);
        gameMove.setSan(move.getSan());
        gameMove.setUci(uci);

        return gameMoveRepository.save(gameMove);
    }

    @Override
    public GameMove update(GameMove gameMove) {
        return gameMoveRepository.save(gameMove);
    }

}
