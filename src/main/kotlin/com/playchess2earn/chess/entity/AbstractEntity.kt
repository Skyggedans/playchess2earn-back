package com.playchess2earn.chess.entity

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

//@MappedSuperclass
//abstract class BaseEntity<T>(
//    @Id val id: T,
//) //: Persistable<T>
//{
//    @field:CreationTimestamp
//    val createdAt: Date? = null
//
//    @field:UpdateTimestamp
//    val updatedAt: Date? = null
//
//    companion object {
//        fun <T> copy(
//            id: T,
//            createdAt: Date? = this.createdAt,
//            updatedAt: Date? = this.updatedAt,
//        ): BaseEntity<T> = BaseEntity(id, createdAt, updatedAt)
//    }
//}