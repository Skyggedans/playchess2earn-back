package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.enums.GameStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface GameRepository extends JpaRepository<Game, String> {

    List<Game> findAllByStatusIn(List<GameStatus> status);
    
    List<Game> findAllByLobbyCreatorIdAndStatusInOrderByUpdatedAtDesc(long creatorId, List<GameStatus> status);
    
    List<Game> findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(long whitePlayerId, long blackPlayerId, List<GameStatus> status);

}
