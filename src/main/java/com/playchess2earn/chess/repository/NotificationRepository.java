package com.playchess2earn.chess.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.playchess2earn.chess.entity.Notification;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Optional<Notification> findById(long id);

    Optional<Notification> findByIdAndToUserId(long id, long userId);

    List<Notification> findAllByToUserId(long userId);

    List<Notification> findAllByToUserIdAndRead(long userId, boolean read);

    void deleteByToUserId(long userId);

}
