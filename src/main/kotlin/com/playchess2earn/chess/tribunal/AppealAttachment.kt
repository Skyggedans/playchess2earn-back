package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table

/**
 * One file an appellant attached to their appeal (EG-783).
 *
 * [appealCaseId] is the APPEAL row's id, not the case being appealed: the
 * evidence belongs to the second hearing. A plain column rather than a
 * `@ManyToOne`, because nothing here ever walks to the case, and the cascade
 * lives on the database's foreign key (V157).
 *
 * [objectKey] never leaves the server — it is on no DTO. The appellant reads
 * the name, type and size back; an admin reaches the bytes through a signed
 * link minted for one file at a time.
 */
@Entity
@Table(name = "tribunal_appeal_attachments")
class AppealAttachment(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "appeal_case_id", nullable = false)
    val appealCaseId: Long,
    @Column(name = "object_key", nullable = false, length = 255)
    val objectKey: String,
    /** The name as the appellant's browser sent it, sanitised; null when it was none. */
    @Column(name = "file_name", length = 120)
    val fileName: String? = null,
    @Column(name = "content_type", nullable = false, length = 64)
    val contentType: String,
    @Column(name = "size_bytes", nullable = false)
    val sizeBytes: Long,
) : AbstractEntity()
