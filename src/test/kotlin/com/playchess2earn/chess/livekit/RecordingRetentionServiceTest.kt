package com.playchess2earn.chess.livekit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.transaction.PlatformTransactionManager
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional

/**
 * How long a round's recording is kept (EG-639).
 *
 * A recording carries the players' cameras and, with Full capture, their
 * screens; it used to be kept forever. Now its objects are deleted 30 days
 * after it ends, unless a case about its game still needs it — which only the
 * tribunal can say, through [RecordingReviewPort]. A delete that fails leaves
 * the row as it was, so the next pass tries it again, and does not stop the
 * pass from reaching the rest.
 */
class RecordingRetentionServiceTest {
    private val repo = mock(GameRecordingRepository::class.java)
    private val review = mock(RecordingReviewPort::class.java)
    private val storage = mock(RecordingStorage::class.java)

    private val service =
        RecordingRetentionService(
            repo = repo,
            review = review,
            storage = storage,
            liveKitProps = LiveKitProperties(url = null, key = null, secret = null),
            transactionManager = mock(PlatformTransactionManager::class.java),
        )

    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private val cutoff = now.minus(Duration.ofDays(30))

    private fun recording(
        gameId: String,
        round: Int = 1,
    ): GameRecording =
        GameRecording(
            id = "$gameId:$round",
            gameId = gameId,
            roundNumber = round,
            status = RecordingStatus.COMPLETED,
            s3Key = "recordings/$gameId/round-$round/2026-09-01T120000.mp4",
            location = "http://minio:9000/pc2e-recordings/recordings/$gameId/round-$round/2026-09-01T120000.mp4",
            recordingEndedAt = now.minus(Duration.ofDays(31)),
        )

    /**
     * [recordings] are what the window finds on [page] (on any page when
     * null), each readable again by id.
     */
    private fun candidates(
        vararg recordings: GameRecording,
        page: Int? = null,
    ) {
        // The matchers in argument order: Mockito reads them off a stack.
        given(
            repo.findPurgeCandidates(
                nn(eq(cutoff)),
                nn(eq(Date.from(cutoff))),
                if (page == null) nn(any(Pageable::class.java)) else nn(eq(PageRequest.of(page, 200))),
            ),
        ).willReturn(recordings.toList())
        recordings.forEach { given(repo.findById(it.id)).willReturn(Optional.of(it)) }
    }

    private fun saved(times: Int = 1): List<GameRecording> {
        val captor = ArgumentCaptor.forClass(GameRecording::class.java)

        verify(repo, times(times)).save(captor.capture())

        return captor.allValues
    }

    @Test
    fun `a recording that ended more than 30 days ago is deleted and stamped`() {
        candidates(recording("g1"))

        val purged = service.purgeExpired(now)

        verify(storage).deletePrefix("recordings/g1/round-1/")
        assertThat(saved()).singleElement().satisfies({
            assertThat(it.id).isEqualTo("g1:1")
            assertThat(it.purgedAt).isEqualTo(now)
            assertThat(it.s3Key).isNull()
            assertThat(it.location).isNull()
        })
        assertThat(purged).isEqualTo(1)
    }

    @Test
    fun `a recording held by a case is kept`() {
        candidates(recording("g1"), recording("g2"))
        given(review.heldGameIds(anyCollection(), nn(any(Date::class.java)))).willReturn(setOf("g1"))

        val purged = service.purgeExpired(now)

        // One question for the whole page, asked about the time of the pass.
        verify(review).heldGameIds(setOf("g1", "g2"), Date.from(now))
        verify(storage, never()).deletePrefix("recordings/g1/round-1/")
        verify(storage).deletePrefix("recordings/g2/round-1/")
        assertThat(saved()).extracting<String> { it.gameId }.containsExactly("g2")
        assertThat(purged).isEqualTo(1)
    }

    @Test
    fun `a failed delete leaves the row for the next pass and the sweep goes on`() {
        val failing = recording("g1")

        candidates(failing, recording("g2"))
        given(storage.deletePrefix("recordings/g1/round-1/")).willThrow(IllegalStateException("bucket unreachable"))

        val purged = service.purgeExpired(now)

        verify(storage).deletePrefix("recordings/g2/round-1/")
        assertThat(saved()).extracting<String> { it.gameId }.containsExactly("g2")
        // Still a candidate: nothing says it is gone.
        assertThat(failing.purgedAt).isNull()
        assertThat(failing.s3Key).isNotNull()
        assertThat(purged).isEqualTo(1)
    }

    @Test
    fun `the window is the retention setting`() {
        service.purgeExpired(now)

        val window = now.minus(Duration.ofDays(30))

        verify(repo).findPurgeCandidates(nn(eq(window)), nn(eq(Date.from(window))), nn(any(Pageable::class.java)))
    }

    @Test
    fun `a recording that never ended is purged by its prefix all the same`() {
        // Egress never reported back: no key, no end. What it may have
        // written is still under the round's prefix, and the window counts
        // from the row.
        val stuck =
            GameRecording(
                id = "g1:1",
                gameId = "g1",
                roundNumber = 1,
                status = RecordingStatus.RECORDING,
            )

        candidates(stuck)

        val purged = service.purgeExpired(now)

        verify(storage).deletePrefix("recordings/g1/round-1/")
        assertThat(saved()).singleElement().satisfies({ assertThat(it.purgedAt).isEqualTo(now) })
        assertThat(purged).isEqualTo(1)
    }

    @Test
    fun `a page full of held recordings does not keep the sweep from the ones after it`() {
        // Held rows stay candidates until their case lets go of them, oldest
        // first; a pass that read one page would read the same held page every
        // hour and never reach a recording behind it.
        candidates(*(1..200).map { recording("held", round = it) }.toTypedArray(), page = 0)
        candidates(recording("g2"), page = 1)
        given(review.heldGameIds(anyCollection(), nn(any(Date::class.java)))).willReturn(setOf("held"))

        val purged = service.purgeExpired(now)

        verify(storage).deletePrefix("recordings/g2/round-1/")
        verify(storage, times(1)).deletePrefix(anyString())
        assertThat(purged).isEqualTo(1)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
