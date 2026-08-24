package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table

/**
 * One question, its options, and which of them is right.
 *
 * ### [correctIndex] never leaves the server
 *
 * The DTO a player receives carries the prompt and the options and nothing
 * else. Grading happens here. A quiz that shipped its own answer key would be
 * a mission anybody could pass with the network tab open, and the reward is
 * real.
 *
 * Options are stored as a single newline-separated string rather than a child
 * table: they are a fixed, short, ordered list that is only ever read whole,
 * and a second table would buy nothing but a join. The same reasoning
 * `Tournament.sponsorSplit` gives for its own packed column.
 */
@Entity
@Table(
    name = "sponsor_quiz_questions",
    indexes = [Index(name = "idx_sponsor_quiz_questions_quiz", columnList = "quiz_id, position")],
)
class SponsorQuizQuestion(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "quiz_id", nullable = false)
    val quiz: SponsorQuiz,

    @Column(nullable = false)
    val position: Int,

    @Column(nullable = false, length = 300)
    val prompt: String,

    /** Newline-separated, in the order they are shown. */
    @Column(nullable = false, length = 1000)
    val options: String,

    /** Zero-based index into [options]. Never serialised to a player. */
    @Column(name = "correct_index", nullable = false)
    val correctIndex: Int,
) : AbstractEntity() {
    val optionList: List<String> get() = options.split('\n').filter { it.isNotBlank() }
}
