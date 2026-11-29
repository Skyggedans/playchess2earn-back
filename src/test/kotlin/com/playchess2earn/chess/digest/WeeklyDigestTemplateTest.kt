package com.playchess2earn.chess.digest

import com.playchess2earn.chess.email.EmailConfig
import com.playchess2earn.chess.email.MailProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.thymeleaf.context.Context
import java.util.Locale

/**
 * The digest's template as the mail path renders it (EG-765): through the
 * same engine [EmailConfig] builds, so a variable the template names and the
 * service does not send fails here rather than in somebody's inbox.
 */
class WeeklyDigestTemplateTest {
    private val engine =
        EmailConfig(MailProperties(domain = "https://playinchess.com", host = null, port = 587, username = null, password = null), smtpTimeoutMs = 10_000)
            .emailTemplateEngine()

    @Test
    fun `a week of games renders its record, rating, winnings and the way back to the site`() {
        val html = render(base() + mapOf("net" to "+\$12.50"))

        assertThat(html)
            .contains("zugzwang_zoe")
            .contains("Nov 9 – Nov 15, 2026")
            .contains(">5<")
            .contains("3W · 1L · 1D")
            .contains("1514")
            .contains("+14")
            .contains("+\$12.50")
            .contains("href=\"https://playinchess.com/\"")
            .contains("href=\"https://playinchess.com/settings\"")
            .doesNotContain("Coming up")
    }

    @Test
    fun `a week with no stakes leaves the winnings line out`() {
        assertThat(render(base())).doesNotContain("Net winnings")
    }

    @Test
    fun `upcoming events are listed with their start, prize fund and link`() {
        val html =
            render(
                base() +
                    mapOf(
                        "tournaments" to
                            listOf(
                                WeeklyDigestTournamentLine(
                                    name = "Friday Blitz Arena",
                                    startsAt = "Fri, Nov 20 · 18:00 UTC",
                                    prizeFund = "\$250 prize fund",
                                    url = "https://playinchess.com/tournament/t1",
                                ),
                            ),
                    ),
            )

        assertThat(html)
            .contains("Coming up")
            .contains("Friday Blitz Arena")
            .contains("Fri, Nov 20 · 18:00 UTC")
            .contains("\$250 prize fund")
            .contains("href=\"https://playinchess.com/tournament/t1\"")
    }

    @Test
    fun `a nickname is text, never markup`() {
        assertThat(render(base() + mapOf("nickname" to "<b>zoe</b>"))).contains("&lt;b&gt;zoe&lt;/b&gt;")
    }

    private fun base(): Map<String, Any> =
        mapOf(
            "nickname" to "zugzwang_zoe",
            "weekLabel" to "Nov 9 – Nov 15, 2026",
            "played" to 5,
            "wins" to 3,
            "losses" to 1,
            "draws" to 1,
            "rating" to 1514,
            "ratingChange" to "+14",
            "tournaments" to emptyList<WeeklyDigestTournamentLine>(),
            "ctaUrl" to "https://playinchess.com/",
            "settingsUrl" to "https://playinchess.com/settings",
        )

    private fun render(variables: Map<String, Any>): String =
        engine.process(
            "weekly-digest",
            Context(Locale.ENGLISH).apply {
                setVariable("email", "zoe@example.com")
                variables.forEach { (key, value) -> setVariable(key, value) }
            },
        )
}
