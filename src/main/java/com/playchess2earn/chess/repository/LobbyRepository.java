package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LobbyRepository extends JpaRepository<Lobby, String> {

    Page<Lobby> findAllByStatusOrderByCommissionDesc(Pageable pageable, LobbyStatus status);

    Page<Lobby> findAllByCreatorNicknameAndStatusOrderByCommissionDesc(Pageable pageable, String nickname, LobbyStatus status);

    boolean existsByCreatorNicknameAndNicknameToChallengeAndStatus(String creatorNickname, String nicknameToChallenge,
                                                                   LobbyStatus status);

    List<Lobby> findByCreatorNicknameAndTypeAndStatus(String creatorNickname, LobbyType type, LobbyStatus status);
}
