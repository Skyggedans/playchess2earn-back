package com.playchess2earn.chess.puzzle

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal

/**
 * The race rail prints "1st 50% · 2nd 30% · 3rd 20%" and the tournament rail
 * marks the paid rows; both must be the split settlement actually pays by, so
 * the server publishes it rather than the client hardcoding a copy.
 *
 * Asserted on the JSON frame through a bare [ObjectMapper], the way the client
 * reads it: a hand-written mapper can forget a field as silently as it can copy
 * one.
 */
class PuzzleSplitTermsTest {
    private val json = ObjectMapper()

    private val viewer =
        User(
            id = 1,
            email = "you@example.com",
            nickname = "you",
            roles = listOf(UserRole.USER),
            rating = 1500,
        )

    @Test
    fun `a race session carries the podium split settlement pays by`() {
        val dto = mapper().toSessionDto(session(PuzzleMode.RACE), emptyList(), viewer, current = null)

        assertThat(splitOf(json.valueToTree(dto))).containsExactly(5000, 3000, 2000)
    }

    @Test
    fun `a tournament session carries every paid place's share`() {
        val dto = mapper().toSessionDto(session(PuzzleMode.TOURNAMENT), emptyList(), viewer, current = null)

        assertThat(splitOf(json.valueToTree(dto))).containsExactly(4000, 2500, 1500, 1000, 1000)
    }

    @Test
    fun `a duel session publishes no split`() {
        val dto = mapper().toSessionDto(session(PuzzleMode.DUEL), emptyList(), viewer, current = null)
        val tree: JsonNode = json.valueToTree(dto)

        assertThat(tree.has("splitBps")).isTrue()
        assertThat(tree.get("splitBps").isNull).isTrue()
    }

    @Test
    fun `a configured split reaches the session instead of the default`() {
        val properties = withRaceSplit(listOf(6000, 4000))
        val dto = mapper(properties).toSessionDto(session(PuzzleMode.RACE), emptyList(), viewer, current = null)

        assertThat(splitOf(json.valueToTree(dto))).containsExactly(6000, 4000)
    }

    @Test
    fun `the race mode card carries the split the entry dialog shows before a stake is committed`() {
        val dto = mapper().toModeDto(PuzzleMode.RACE, isPaidEnabled = true, popular = emptySet())

        assertThat(splitOf(json.valueToTree(dto))).containsExactly(5000, 3000, 2000)
    }

    @Test
    fun `a configured split reaches the mode card`() {
        val dto =
            mapper(withRaceSplit(listOf(7000, 3000)))
                .toModeDto(PuzzleMode.RACE, isPaidEnabled = true, popular = emptySet())

        assertThat(splitOf(json.valueToTree(dto))).containsExactly(7000, 3000)
    }

    @Test
    fun `modes that do not rank a field publish no split`() {
        val trees =
            listOf(PuzzleMode.FREE, PuzzleMode.RUSH, PuzzleMode.DUEL)
                .map { json.valueToTree<JsonNode>(mapper().toModeDto(it, isPaidEnabled = true, popular = emptySet())) }

        assertThat(trees).allSatisfy { assertThat(it.get("splitBps")?.isNull).isTrue() }
    }

    private fun mapper(properties: PuzzleProperties = PuzzleProperties()) =
        PuzzleMapper(properties, mock(PuzzleRatingService::class.java))

    private fun withRaceSplit(split: List<Int>): PuzzleProperties {
        val defaults = PuzzleProperties()
        val race = defaults.modes.getValue(PuzzleMode.RACE).copy(splitBps = split)

        return defaults.copy(modes = defaults.modes + (PuzzleMode.RACE to race))
    }

    private fun session(mode: PuzzleMode) =
        PuzzleSession(
            id = "s-$mode",
            mode = mode,
            status = PuzzleSessionStatus.RUNNING,
            stake = BigDecimal("5"),
            pot = BigDecimal("30"),
            seats = 6,
        )

    private fun splitOf(tree: JsonNode): List<Int> = tree.get("splitBps")?.map { it.asInt() }.orEmpty()
}
