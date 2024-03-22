package com.playchess2earn.chess.entity;

import com.github.bhlangonijr.chesslib.Side;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = false)
public class GameTimers {

    public Side side;

    public Long expiration;

}
