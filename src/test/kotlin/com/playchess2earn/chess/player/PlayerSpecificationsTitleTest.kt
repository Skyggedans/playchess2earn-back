package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest

/**
 * The title chips, against the badge the row actually shows.
 *
 * `users.title` carries a *verified* FIDE title; `PlayerTitle` is a rating tier
 * ladder; `playerTitleLabel` prefers the first and falls back to the second.
 * Filtering on the ladder alone — which is what this used to do — hands a WIM
 * back under the FM chip, because her rating happens to sit in the FM band, and
 * under her own chip returns nothing at all.
 */
class PlayerSpecificationsTitleTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    private lateinit var verifiedWim: User
    private lateinit var derivedFm: User
    private lateinit var verifiedFm: User
    private lateinit var lapsedGm: User

    @BeforeEach
    fun setUp() {
        // 2176 sits inside the FM band (2100..2299) — she is exactly the case
        // that made the old predicate wrong.
        verifiedWim = users.save(catalogUser("queens_gambit_irl", rating = 2176, title = "WIM"))
        derivedFm = users.save(catalogUser("untitled_but_strong", rating = 2150))
        verifiedFm = users.save(catalogUser("verified_fm", rating = 2150, title = "FM"))
        // A real grandmaster whose rating has slipped below the GM band.
        lapsedGm = users.save(catalogUser("lapsed_gm", rating = 1700, title = "GM"))
    }

    @Test
    fun `the WIM chip returns the WIM and nobody else`() {
        assertThat(nicknamesFor("WIM")).containsExactly("queens_gambit_irl")
    }

    @Test
    fun `the FM chip returns derived and verified FMs but not the WIM in the FM band`() {
        assertThat(nicknamesFor("FM"))
            .containsExactlyInAnyOrder("untitled_but_strong", "verified_fm")
    }

    @Test
    fun `a verified title survives a rating that no longer earns it`() {
        assertThat(nicknamesFor("GM")).containsExactly("lapsed_gm")
    }

    @Test
    fun `a rating-derived tier still works on its own`() {
        users.save(catalogUser("club_player", rating = 1950))

        assertThat(nicknamesFor("CM")).containsExactly("club_player")
    }

    @Test
    fun `several chips are a union`() {
        assertThat(nicknamesFor("WIM", "GM"))
            .containsExactlyInAnyOrder("queens_gambit_irl", "lapsed_gm")
    }

    @Test
    fun `no chip means no constraint`() {
        assertThat(nicknamesFor()).hasSize(4)
    }

    private fun nicknamesFor(vararg titles: String): List<String> =
        users
            .findAll(
                PlayerSpecifications.matching(filter(titles.toList()), emptySet(), emptySet(), emptySet()),
                PageRequest.of(0, 20),
            ).content
            .map { it.nickname }

    private fun filter(titles: List<String>) = PlayerFilter(
        ratingMin = null,
        ratingMax = null,
        country = null,
        search = null,
        playing = false,
        online = false,
        idle = false,
        titles = titles,
        speeds = emptyList(),
        stakes = emptyList(),
        categoryVariant = null,
        categorySpeed = null,
    )
}
