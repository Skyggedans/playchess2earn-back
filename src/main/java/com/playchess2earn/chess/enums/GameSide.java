package com.playchess2earn.chess.enums;

public enum GameSide {
    WHITE,
    BLACK;

    public GameSide negate() {
        return this.equals(WHITE) ? BLACK : WHITE;
    }
}
