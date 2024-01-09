package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyRecordMode;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import com.playchess2earn.chess.listener.LobbyListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Entity
@Table(name = "lobbies")
@EntityListeners(LobbyListener.class)
public class Lobby {

    @Id
    private String id;

    @Column
    private BigDecimal bet;

    @Column
    private Integer time;

    @Column
    private Integer timePerMove;

    @Column
    private double ratingRangeMin;

    @Column
    private double ratingRangeMax;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyGameMode mode;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyRecordMode recordMode;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyColor color;

    @Column
    private String whitePlayer;

    @Column
    private String blackPlayer;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyStatus status;

    @Column
    private String creatorNickname;

    @Column
    private String confirmedNickname;

    @Column
    private BigDecimal commission;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyType type;

    @Column
    private String nicknameToChallenge;

}
