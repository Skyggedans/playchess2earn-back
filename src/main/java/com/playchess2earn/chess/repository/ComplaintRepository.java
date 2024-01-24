package com.playchess2earn.chess.repository;

import com.playchess2earn.chess.entity.Complaint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ComplaintRepository extends JpaRepository<Complaint, Long> {

    List<Complaint> findAllByGameIdAndActiveTrue(String gameId);

}
