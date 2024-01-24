package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.ComplaintStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

@Data
@Entity
@Table(name = "complaints")
public class Complaint extends AbstractEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column
    private String gameId;

    @Column
    private String nickname;

    @Column
    private String reason;

    @Column
    private String createdBy;

    @Column
    @Enumerated(EnumType.STRING)
    private ComplaintStatus status;

    @Column
    private boolean active;

}
