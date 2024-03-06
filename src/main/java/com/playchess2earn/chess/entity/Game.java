package com.playchess2earn.chess.entity;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.LobbyGameTime;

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
public class Game extends AbstractEntity {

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
    private String fen;

    @Column
    private Integer halfMoves;

    @Column
    private Integer fullMoves;

    @Column
    private Integer timeWhitePlayer;

    @Column
    private Integer whitePlayerScore = 0;

    @Column
    private Integer timeBlackPlayer;

    @Column
    private Integer blackPlayerScore = 0;

    @Column
    private Integer time;

    @Column
    private Integer timeIncrement;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyGameTime gameTime;

    @Column
    @Enumerated(EnumType.STRING)
    private GameStatus status;

    @Column
    private String offerNickname;

    @Column
    @Enumerated(EnumType.STRING)
    private Side currentSide;

    @Column
    @Enumerated(EnumType.STRING)
    private Side winnerSide;

    @OneToOne(fetch = FetchType.EAGER)
    @MapsId
    private Lobby lobby;

    @OneToOne(cascade = CascadeType.ALL, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name="last_move_id", referencedColumnName="id", nullable=true)
    private GameMove lastMove;

    @Column
    private Integer timesPlayed = 0;

    @Column
    private Boolean rematchOffered;

}
