package com.playchess2earn.chess.entity;

import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.Square;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

@Data
@Entity
@Builder
@NoArgsConstructor 
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Table(name = "moves")
public class GameMove extends AbstractEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column
    @Enumerated(EnumType.STRING)
    private Square fromSquare;

    @Column
    @Enumerated(EnumType.STRING)
    private Square toSquare;

    @Column
    @Enumerated(EnumType.STRING)
    private Piece piece;

    @Column
    private String fenSymbol;

    @Column
    private String san;

    @Column
    private String uci;

    @Column
    private String sanSymbol;

    @Column
    @Enumerated(EnumType.STRING)
    private Side side;

    @Column
    private Long time;

    @Column
    private Integer number;

    @Column
    private Integer whitePlayerTime;

    @Column
    private Integer blackPlayerTime;

}
