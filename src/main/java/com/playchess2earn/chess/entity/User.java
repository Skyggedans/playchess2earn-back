package com.playchess2earn.chess.entity;

import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.enums.UserRole;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@Entity
@EqualsAndHashCode(callSuper = true)
@Table(name = "users")
public class User extends AbstractEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    private Long id;

    @Column(unique = true)
    private String email;

    @Column(unique = true)
    private String nickname;

    @Column
    private String password;

    @Column
    @Enumerated(EnumType.STRING)
    private AuthProvider provider;

    @Column
    @ElementCollection(fetch = FetchType.EAGER)
    @Enumerated(EnumType.STRING)
    private List<UserRole> roles;

    @Column
    private String country;

    @Column
    private String bio;

    @Column
    private String firstName;

    @Column
    private String lastName;

    @Column
    private String fide;

    @Column
    private String uscf;

    @Column
    private String ecf;

    @Column
    private boolean enabled;

    @Column
    private String avatarUrl;

    @Column
    private Integer rating;

}
