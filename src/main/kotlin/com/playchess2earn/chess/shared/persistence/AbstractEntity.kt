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
    /**
     * When the row was written, and only by its insert: never by an update.
     * An entity is often saved as a rebuilt copy that does not carry this,
     * and the merge used to write the copy's null over it (EG-499, EG-513) —
     * the row then read as no time at all wherever "the newest" is asked.
     */
    @CreationTimestamp @Temporal(TemporalType.TIMESTAMP) @Column(updatable = false) var createdAt: Date? = null,
)
