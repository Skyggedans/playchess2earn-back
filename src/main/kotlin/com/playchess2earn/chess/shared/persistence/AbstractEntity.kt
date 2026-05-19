package com.playchess2earn.chess.shared.persistence

import jakarta.persistence.Column
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.Temporal
import jakarta.persistence.TemporalType
import org.hibernate.annotations.CreationTimestamp
import org.hibernate.annotations.UpdateTimestamp
import java.util.*


@MappedSuperclass
abstract class AbstractEntity(
    @UpdateTimestamp @Temporal(TemporalType.TIMESTAMP) @Column var updatedAt: Date? = null,
    @CreationTimestamp @Temporal(TemporalType.TIMESTAMP) @Column var createdAt: Date? = null,
)
