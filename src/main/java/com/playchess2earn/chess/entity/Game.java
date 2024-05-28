package com.playchess2earn.chess.entity;

import java.util.List;

import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.GameTimeLimit;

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
@Table(name = "games")
public class Game extends AbstractEntity {
    @Id
    private String id;

    @Column
    private String whitePlayerNickname;

    @Column
    private String blackPlayerNickname;

    @Column
    @OneToMany(cascade = CascadeType.MERGE, fetch = FetchType.EAGER)
    private List<GameMove> moves;

    @Column
    private String fen;

    @Column
    private String sans;

    @Column
    private Integer halfMoves;

    @Column
    private Integer fullMoves;

    @Column
    @Builder.Default
    private Integer whitePlayerTime = 0;

    @Column
    @Builder.Default
    private Integer whitePlayerScore = 0;

    @Column
    @Builder.Default
    private Integer blackPlayerTime = 0;

    @Column
    @Builder.Default
    private Integer blackPlayerScore = 0;

    @Column
    @Enumerated(EnumType.STRING)
    private GameTimeLimit timeLimit;

    @Column
    @Enumerated(EnumType.STRING)
    private GameStatus status;

    @Column
    private String offerNickname;

    @Column
    @Enumerated(EnumType.STRING)
    private GameSide currentSide;

    @Column
    @Enumerated(EnumType.STRING)
    private GameSide winnerSide;

    @OneToOne(fetch = FetchType.EAGER)
    @MapsId
    private LobbyGame lobby;

    @OneToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "last_move_id", referencedColumnName = "id", nullable = true)
    private GameMove lastMove;

    @Column
    @Builder.Default
    private Integer timesPlayed = 0;

    @Column
    private Boolean rematchOffered;
}
