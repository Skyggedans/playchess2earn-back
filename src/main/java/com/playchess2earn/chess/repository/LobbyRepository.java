package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LobbyRepository extends JpaRepository<Lobby, String> {

    List<Lobby> findAllByStatusOrderByCommissionDesc(LobbyStatus status);

    boolean existsByCreatorNicknameAndNicknameToChallengeAndStatus(String creatorNickname, String nicknameToChallenge,
                                                                   LobbyStatus status);

    List<Lobby> findByCreatorNicknameAndTypeAndStatus(String creatorNickname, LobbyType type, LobbyStatus status);
}
