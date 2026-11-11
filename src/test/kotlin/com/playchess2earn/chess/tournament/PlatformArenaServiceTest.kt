package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.Duration
import java.time.Instant

/**
 * Keeping the tournaments page filled (EG-737).
 *
 * The page was empty unless a player made an event. The job creates the
 * platform's arenas for the hours ahead and leaves alone the ones that are
 * already there, so running it again — a minute later, or on another replica —
 * adds only what is new.
 */
class PlatformArenaServiceTest {
    private val tournaments = mock(TournamentRepository::class.java)
    private val users = mock(UserRepository::class.java)

    private val house =
        User(id = 99L, email = "arenas@playchess2earn.com", nickname = "PlayChess2Earn", roles = listOf(UserRole.USER, UserRole.SERVICE))

    private val now = Instant.parse("2026-11-11T09:20:00Z")

    private fun <T> nn(value: T?): T = value as T

    private fun service(properties: PlatformArenaProperties = PlatformArenaProperties(horizon = Duration.ofHours(4))) =
        PlatformArenaService(tournaments, users, properties, TournamentProperties())

    private fun saved(): List<Tournament> {
        val captor = ArgumentCaptor.forClass(Tournament::class.java)

        verify(tournaments, org.mockito.Mockito.atLeast(0)).save(captor.capture())

        return captor.allValues
    }

    @Test
    fun `the arenas of the hours ahead are created, as the platform's, free and public`() {
        given(users.findByEmailIgnoringCase("arenas@playchess2earn.com")).willReturn(house)
        given(tournaments.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        assertThat(service().ensureSchedule(now)).isEqualTo(4)

        val created = saved()

        // 10:00 to 13:00; nothing for an hour already under way.
        assertThat(created.map { it.startsAt }).containsExactly(
            Instant.parse("2026-11-11T10:00:00Z"),
            Instant.parse("2026-11-11T11:00:00Z"),
            Instant.parse("2026-11-11T12:00:00Z"),
            Instant.parse("2026-11-11T13:00:00Z"),
        )
        assertThat(created).allSatisfy {
            assertThat(it.source).isEqualTo(TournamentSource.PLATFORM)
            assertThat(it.organizer).isSameAs(house)
            assertThat(it.visibility).isEqualTo(TournamentVisibility.PUBLIC)
            assertThat(it.prizeModel).isEqualTo(TournamentPrizeModel.FREE)
            assertThat(it.entryFee).isZero()
            assertThat(it.endsAt).isEqualTo(it.startsAt.plus(Duration.ofMinutes(it.durationMins.toLong())))
        }
        assertThat(created.map { it.slug }).doesNotHaveDuplicates()
    }

    @Test
    fun `an arena that is already there is not made again`() {
        given(users.findByEmailIgnoringCase("arenas@playchess2earn.com")).willReturn(house)
        given(tournaments.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(tournaments.existsBySourceAndNameAndStartsAt(nn(any(TournamentSource::class.java)), anyString(), nn(any(Instant::class.java))))
            .willAnswer { it.arguments[2] != Instant.parse("2026-11-11T13:00:00Z") }

        assertThat(service().ensureSchedule(now)).isEqualTo(1)

        verify(tournaments, times(1)).save(nn(any(Tournament::class.java)))
    }

    @Test
    fun `the account the arenas are run under is made the first time, and cannot sign in`() {
        given(users.findByEmailIgnoringCase("arenas@playchess2earn.com")).willReturn(null)
        given(users.save(nn(any(User::class.java)))).willAnswer { (it.arguments[0] as User).copy(id = 99L) }
        given(tournaments.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val _unused = service().ensureSchedule(now)

        val captor = ArgumentCaptor.forClass(User::class.java)
        verify(users).save(captor.capture())

        assertThat(captor.value.nickname).isEqualTo("PlayChess2Earn")
        assertThat(captor.value.roles).containsExactlyInAnyOrder(UserRole.USER, UserRole.SERVICE)
        assertThat(captor.value.password).isNull()
        assertThat(captor.value.enabled).isTrue()
    }

    @Test
    fun `switched off, nothing is read and nothing is made`() {
        assertThat(service(PlatformArenaProperties(enabled = false)).ensureSchedule(now)).isZero()

        verifyNoInteractions(tournaments, users)
        verify(tournaments, never()).save(nn(any(Tournament::class.java)))
    }
}
