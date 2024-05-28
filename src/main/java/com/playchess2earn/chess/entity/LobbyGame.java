package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.GameSideSelection;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.enums.GameType;
import com.playchess2earn.chess.listener.LobbyListener;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

@Data
@Entity
@EqualsAndHashCode(callSuper = true)
@Table(name = "lobbies")
@EntityListeners(LobbyListener.class)
public class LobbyGame extends AbstractEntity {

    @Id
    private String id;

    @Column
    private BigDecimal bet;

    @Column
    private Integer time;

    @Column
    private Integer timeIncrement;

    @Column
    @Enumerated(EnumType.STRING)
    private GameTimeLimit timeLimit;

    @Column
    private Integer ratingRangeMin;

    @Column
    private Integer ratingRangeMax;

    @Column
    @Enumerated(EnumType.STRING)
    private GameVariant variant;

    @Column
    private Boolean recordable;

    @Column
    @Enumerated(EnumType.STRING)
    private GameSideSelection side;

    @ManyToOne(fetch = FetchType.EAGER)
    private User whitePlayer;

    @ManyToOne(fetch = FetchType.EAGER)
    private User blackPlayer;

    @Column
    @Enumerated(EnumType.STRING)
    private GameLobbyStatus status;

    @Column
    private String creatorNickname;

    @Column
    private String acceptedNickname;

    @Column
    private BigDecimal commission;

    @Column
    @Enumerated(EnumType.STRING)
    private GameType type;

    @Column
    private String nicknameToChallenge;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name="creator_id", referencedColumnName="id", nullable=true)
    private User creator;

}
