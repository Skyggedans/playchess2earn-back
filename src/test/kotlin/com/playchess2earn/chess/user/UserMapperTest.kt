package com.playchess2earn.chess.user

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Date

/**
 * Locks the profile "About me" identity fields onto the DTO contract. Both
 * `GET /user/{nickname}` and `GET /user/@me` return `mapToDto(user)`, so a
 * user's federation ids (fide/uscf/ecf) and social handles
 * (twitch/youtube/x/discord) must survive the entity → DTO mapping to reach
 * the profile card.
 */
class UserMapperTest {
    private val mapper = UserMapperImpl()

    @Test
    fun mapToDtoCarriesIdentityLinks() {
        val user =
            User(
                email = "winged@example.com",
                nickname = "winged004",
                roles = emptyList(),
                firstName = "Lucas",
                lastName = "Anderson",
                bio = "Passionate chess enthusiast.",
                fide = "12803084",
                uscf = "30123456",
                ecf = "123456K",
                twitch = "winged_chess",
                youtube = "Winged Chess",
                x = "@winged004",
                discord = "winged004",
                lichess = "winged004",
                chessdotcom = "winged_004",
            )

        val dto = mapper.mapToDto(user)

        assertThat(dto.firstName).isEqualTo("Lucas")
        assertThat(dto.lastName).isEqualTo("Anderson")
        assertThat(dto.bio).isEqualTo("Passionate chess enthusiast.")
        assertThat(dto.fide).isEqualTo("12803084")
        assertThat(dto.uscf).isEqualTo("30123456")
        assertThat(dto.ecf).isEqualTo("123456K")
        assertThat(dto.twitch).isEqualTo("winged_chess")
        assertThat(dto.youtube).isEqualTo("Winged Chess")
        assertThat(dto.x).isEqualTo("@winged004")
        assertThat(dto.discord).isEqualTo("winged004")
        assertThat(dto.lichess).isEqualTo("winged004")
        assertThat(dto.chessdotcom).isEqualTo("winged_004")
    }

    /**
     * The onboarding completion timestamp gates the client's wizard, so it must
     * survive the entity → DTO mapping that `GET /user/@me` returns.
     */
    @Test
    fun mapToDtoCarriesOnboardingState() {
        val completedAt = Date(1_700_000_000_000)

        val user =
            User(
                email = "onboarded@example.com",
                nickname = "onboarded",
                roles = emptyList(),
                onboardingCompletedAt = completedAt,
            )

        val dto = mapper.mapToDto(user)

        assertThat(dto.onboardingCompletedAt).isEqualTo(completedAt)
    }

    /**
     * The realtime projection travels on the public game, lobby and live-games
     * topics, every one of which a signed-out visitor may subscribe to. It must
     * therefore leave the address behind -- and it has to leave it behind on
     * both overloads, because MapStruct matches by name and either one alone
     * would carry it through.
     */
    @Test
    fun mapToStompDtoDropsTheEmail() {
        val user =
            User(
                email = "private@example.com",
                nickname = "winged004",
                roles = emptyList(),
            )

        assertThat(mapper.mapToStompDto(user).email).isNull()
        assertThat(mapper.mapToStompDto(mapper.mapToDto(user)).email).isNull()
    }

    /**
     * And the absence has to survive serialisation: `NON_NULL` is what turns the
     * null into a missing key rather than `"e": null`, which would still tell a
     * watcher the field exists and invite it back.
     */
    @Test
    fun serialisedStompUserCarriesNoEmailKey() {
        val user =
            User(
                email = "private@example.com",
                nickname = "winged004",
                roles = emptyList(),
            )

        val json = ObjectMapper().writeValueAsString(mapper.mapToStompDto(user))

        assertThat(json).doesNotContain("\"e\"").doesNotContain("private@example.com")
    }

    /**
     * The tier badge is DERIVED from the rating, so the mapper has no source for
     * it and must leave it null — `UserService` fills it in.
     *
     * Pinned because the failure mode of "fixing" this with a `@Mapping` is not
     * a wrong badge: a non-null Kotlin DTO field with no source NPEs inside
     * MapStruct and surfaces as a mystery 401 on `/user/@me`.
     */
    @Test
    fun mapToDtoLeavesTheDerivedTitleUnset() {
        val user =
            User(
                email = "gm@example.com",
                nickname = "winged004",
                roles = emptyList(),
                rating = 2600,
            )

        assertThat(mapper.mapToDto(user).title).isNull()
    }

    /**
     * A bot is always flagged as one (EG-882): `isBot` on the REST projection,
     * `bt` on the realtime one, both overloads. A human's frame leaves `bt`
     * out, as it leaves out a backer badge it does not wear.
     */
    @Test
    fun `a bot is flagged on both projections and a human's frame carries no bt`() {
        val bot = User(email = "bot_knight@bots.invalid", nickname = "bot_knight", roles = listOf(UserRole.USER, UserRole.BOT))
        val human = User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER))
        val json = JacksonMapper().mapper()

        assertThat(mapper.mapToDto(bot).isBot).isTrue()
        assertThat(mapper.mapToDto(human).isBot).isFalse()
        assertThat(json.readTree(json.writeValueAsString(mapper.mapToStompDto(bot)))["bt"].asBoolean()).isTrue()
        assertThat(json.readTree(json.writeValueAsString(mapper.mapToStompDto(mapper.mapToDto(bot))))["bt"].asBoolean()).isTrue()
        assertThat(json.readTree(json.writeValueAsString(mapper.mapToStompDto(human))).has("bt")).isFalse()
    }
}
