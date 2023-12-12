package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.enums.LobbyStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LobbyRepository extends JpaRepository<Lobby, String> {

    List<Lobby> findAllByStatusOrderByCommissionDesc(LobbyStatus status);

    Optional<Lobby> findByCreatorAndStatus(String creatorId, LobbyStatus status);

}
