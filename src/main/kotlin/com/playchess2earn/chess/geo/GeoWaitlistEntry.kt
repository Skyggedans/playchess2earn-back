package com.playchess2earn.chess.geo

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*

/**
 * Somebody who asked to be told when we open in their region.
 *
 * [countryCode] is resolved server-side from the IP and never taken from the
 * request — the whole point is knowing which region to notify, and a value the
 * caller supplies answers a different question.
 */
@Entity
@Table(
    name = "geo_waitlist",
    uniqueConstraints = [UniqueConstraint(name = "uq_geo_waitlist", columnNames = ["email", "country_code"])],
)
class GeoWaitlistEntry(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    /** Lowercased, so one mailbox is one row. */
    @Column(nullable = false)
    val email: String,
    @Column(name = "country_code", length = 2)
    val countryCode: String? = null,
) : AbstractEntity()
