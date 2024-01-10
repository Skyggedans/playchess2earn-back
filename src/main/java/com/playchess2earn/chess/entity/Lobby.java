package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyGameTime;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import com.playchess2earn.chess.listener.LobbyListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.util.Date;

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
    private Integer timeIncrement;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyGameTime gameTime;

    @Column
    private double ratingRangeMin;

    @Column
    private double ratingRangeMax;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyGameMode mode;

    @Column
    private boolean recordMode;

    @Column
    @Enumerated(EnumType.STRING)
    private LobbyColor color;

    @ManyToOne(fetch = FetchType.EAGER)
    private User whitePlayer;

    @ManyToOne(fetch = FetchType.EAGER)
    private User blackPlayer;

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

    @CreationTimestamp
    @Temporal(TemporalType.TIMESTAMP)
    @Column
    private Date createdAt;

}
