package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.NotificationType;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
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
@Table(name = "notifications")
public class Notification extends AbstractEntity {
    
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column
    @Enumerated(EnumType.STRING)
    private NotificationType type;

    @Column
    private String message;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name="lobby_game_id", referencedColumnName="id", nullable=true)
    private LobbyGame lobbyGame;
    
    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name="from_user_id", referencedColumnName="id", nullable=true)
    private User fromUser;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name="to_user_id", referencedColumnName="id", nullable=true)
    private User toUser;

    @Column
    private Boolean read;

}
