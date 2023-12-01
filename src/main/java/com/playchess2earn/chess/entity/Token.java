package com.playchess2earn.chess.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import lombok.Data;

import java.util.Date;
import java.util.UUID;

@Data
@Entity
@Table(name = "tokens")
public class Token {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column
    private String token;

    @Temporal(TemporalType.TIMESTAMP)
    private Date createdDate;

    @Column
    private long userId;

    public Token() {
    }

    public Token(User user) {
        this.userId = user.getId();
        createdDate = new Date();
        token = UUID.randomUUID().toString();
    }

}
