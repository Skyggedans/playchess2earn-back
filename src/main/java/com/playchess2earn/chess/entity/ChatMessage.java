package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.ChatMessageType;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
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
@Table(name = "chat_mesages")
public class ChatMessage extends AbstractEntity {
    @Id
    private Long id;

    @Column
    @Enumerated(EnumType.STRING)
    private ChatMessageType type;

    @Column
    private String content;

    // @OneToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    // @JoinColumn(name = "game_id", referencedColumnName = "id", nullable = true)
    // private Game game;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "from_user_id", referencedColumnName = "id", nullable = true)
    private User fromUser;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "to_user_id", referencedColumnName = "id", nullable = true)
    private User toUser;

    @ManyToOne(cascade = CascadeType.MERGE, fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "game_last_move_id", referencedColumnName = "id", nullable = true)
    private GameMove gameLastMove;

    @Column
    private boolean read;

}
