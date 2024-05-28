package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.GameSide;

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
    private String fromSquare;

    @Column
    private String toSquare;

    @Column
    private Character piece;

    @Column
    private String san;

    @Column
    private String uci;

    @Column
    @Enumerated(EnumType.STRING)
    private GameSide side;

    @Column
    private Long time;

    @Column
    private Boolean isDrop;

    @Column
    private Integer number;

    @Column
    private Integer whitePlayerTime;

    @Column
    private Integer blackPlayerTime;
}
