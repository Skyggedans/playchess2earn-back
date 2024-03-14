package com.playchess2earn.chess.entity;

import com.github.bhlangonijr.chesslib.Side;

import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = false)
public class GameTimers {

    public String gameId;

    public Side side;

    public long expiration;

    public GameTimers(String gameId) {
        this.gameId = gameId;
    }

}
