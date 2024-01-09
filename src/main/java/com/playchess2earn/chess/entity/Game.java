package com.playchess2earn.chess.entity;

import com.github.bhlangonijr.chesslib.Side;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.Data;

import java.util.List;

@Data
@Entity
@Table(name = "games")
public class Game {

    @Id
    private String id;

    @Column
    private String whitePlayerNickname;

    @Column
    private String blackPlayerNickname;

    @Column
    @OneToMany(cascade = CascadeType.ALL, fetch = FetchType.EAGER)
    private List<GameMove> moves;

    @Column
    private Integer timeWhitePlayer;

    @Column
    private Integer timeBlackPlayer;

    @Column
    private Integer time;

    @Column
    private Integer timePerMove;

    @Column
    private boolean start;

    @Column
    private boolean finish;

    @Column
    @Enumerated(EnumType.STRING)
    private Side currentSide;

    @Column
    @Enumerated(EnumType.STRING)
    private Side winnerSide;

    @OneToOne(fetch = FetchType.EAGER)
    @MapsId
    @JoinColumn(name = "id")
    private Lobby lobby;
}
