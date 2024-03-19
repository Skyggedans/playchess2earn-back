package com.playchess2earn.chess.entity;

import org.springframework.data.redis.core.TimeToLive;

import com.github.bhlangonijr.chesslib.Side;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@AllArgsConstructor
@EqualsAndHashCode(callSuper = false)
public class GameTimers {

    public Side side;

    public Long expiration;

    @TimeToLive
    public Long getTimeToLive() {
        return expiration - System.currentTimeMillis() + 60000;
    }

}
