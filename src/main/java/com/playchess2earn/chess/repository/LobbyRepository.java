package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LobbyRepository extends JpaRepository<Lobby, String> {

    @Query(value = "SELECT pos FROM (SELECT l.*, ROW_NUMBER() OVER (ORDER BY l.commission DESC) AS pos FROM lobbies l WHERE l.status = :status) as ranked WHERE ranked.id = :lobbyId", nativeQuery = true)
    Integer findPosition(@Param("lobbyId") String lobbyId, @Param("status") String status);

    @Query(value = "SELECT pos FROM (SELECT l.*, ROW_NUMBER() OVER (ORDER BY l.commission DESC) AS pos FROM lobbies l" +
            " WHERE (:#{#filter.status == null} = true OR l.status = :#{#filter.status?.name()})" +
            " AND (:#{#filter.mode == null} = true OR l.mode = :#{#filter.mode?.name()})" +
            " AND (:#{#filter.time == null} = true OR l.time = :#{#filter.time})" +
            " AND (:#{#filter.timeIncrement == null} = true OR l.time_increment = :#{#filter.timeIncrement})" +
            " AND (:#{#filter.bet == null} = true OR l.bet = :#{#filter.bet})" +
            " AND (:#{#filter.recordMode == null} = true OR l.record_mode = :#{#filter.recordMode}))" +
            " AS ranked WHERE ranked.id = :#{#filter.id}", nativeQuery = true)
    Integer findFilterPosition(@Param("filter") LobbyFilterDto filter);

    @Query("select l from Lobby l" +
            " where (:#{#filter.status == null} = true or l.status = :#{#filter.status})" +
            " and (:#{#filter.mode == null} = true or l.mode = :#{#filter.mode})" +
            " and (:#{#filter.time == null} = true or l.time = :#{#filter.time})" +
            " and (:#{#filter.timeIncrement == null} = true or l.timeIncrement = :#{#filter.timeIncrement})" +
            " and (:#{#filter.bet == null} = true or l.bet = :#{#filter.bet})" +
            " and (:#{#filter.recordMode == null} = true or l.recordMode = :#{#filter.recordMode})" +
            " and (:#{#filter.owner == null} = true or l.creatorNickname = :#{#filter.owner} or l.acceptedNickname = :#{#filter.owner})" +
            " order by l.commission desc ")
    Page<Lobby> filter(Pageable pageable, LobbyFilterDto filter);

    boolean existsByCreatorNicknameAndNicknameToChallengeAndStatus(String creatorNickname, String nicknameToChallenge,
                                                                   LobbyStatus status);

    List<Lobby> findByCreatorNicknameAndTypeAndStatus(String creatorNickname, LobbyType type, LobbyStatus status);
}
