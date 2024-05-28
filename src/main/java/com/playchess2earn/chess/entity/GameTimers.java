package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.GameSide;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = false)
public class GameTimers {

    public GameSide side;

    public Long expiration;

}
