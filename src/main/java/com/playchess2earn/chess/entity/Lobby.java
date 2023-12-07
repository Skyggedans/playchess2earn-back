package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyRecordMode;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyTimeMode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Entity
@Table(name = "lobbies")
public class Lobby {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column
    private BigDecimal bet;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyTimeMode timeMode;

    @Column
    private Long time;

    @Column
    private String ratingRangeMin;

    @Column
    private String ratingRangeMax;

    @Column
    private String ratingRange;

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
    private String creator;

    @Column
    private BigDecimal commission;

}
