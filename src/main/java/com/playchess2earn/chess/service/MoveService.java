package com.playchess2earn.chess.service;

import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;
import com.playchess2earn.chess.entity.GameMove;

public interface MoveService {

    GameMove create(Move move, Piece piece, Side side, String uci, long currentTime, int whitePlayerTime,
            int blackPlayerTime);

    GameMove update(GameMove gameMove);

}
