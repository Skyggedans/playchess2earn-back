package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.GameMove;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface GameMoveRepository extends JpaRepository<GameMove, Long> {

}
