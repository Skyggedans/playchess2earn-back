package com.playchess2earn.chess.email

import com.playchess2earn.chess.digest.WeeklyDigestTournamentLine
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.thymeleaf.context.Context
import java.io.File
import java.util.Locale

/**
 * Every mail is drawn in the one branded layout (EG-864), through the engine
 * [EmailConfig] builds, with the variables its sender really passes.
 *
 * Each render is also written to build/mail-preview, so the five can be
 * looked at in a browser before they reach an inbox.
 */
class MailTemplatesTest {
    private val engine =
        EmailConfig(MailProperties("https://playinchess.com", null, 587, null, null), smtpTimeoutMs = 10_000).emailTemplateEngine()

    @Test
    fun `registration asks to confirm the address with a button and the raw link`() {
        val html = render("registration", "url" to CONFIRM_URL)

        assertBranded(html)
        assertThat(html)
            .contains("Confirm your email")
            .contains("zoe@example.com")
            .contains(">Confirm email</a>")
            .contains("href=\"$CONFIRM_URL\"")
            .contains(">$CONFIRM_URL</a>")
            .contains("24 hours")
    }

    @Test
    fun `password reset links to the app's reset page and says it lasts an hour`() {
        val html = render("reset-password", "url" to RESET_URL)

        assertBranded(html)
        assertThat(html)
            .contains("Reset your password")
            .contains(">Choose a new password</a>")
            .contains("href=\"$RESET_URL\"")
            .contains("one hour")
    }

    @Test
    fun `the withdrawal code is shown with what it opens and the warning`() {
        val html =
            render(
                "withdrawal-code",
                "code" to "482913",
                "amountUsd" to "125.00",
                "maskedAddress" to "0x71C7…976F",
                "expiresInMinutes" to 10L,
            )

        assertBranded(html)
        assertThat(html)
            .contains(">482913<")
            .contains("\$125.00")
            .contains("0x71C7…976F")
            .contains(">10<")
            .contains("If you did not ask to withdraw anything")
            // The reasoning comment is for us, not for the player.
            .doesNotContain("on purpose")
    }

    @Test
    fun `a notification carries its own title, body and button`() {
        val html =
            render(
                "notification",
                "title" to "You won the Friday Blitz Arena",
                "body" to "Your prize of \$40.00 is on your balance.",
                "ctaLabel" to "Open wallet",
                "ctaUrl" to "https://playinchess.com/wallet",
            )

        assertBranded(html)
        assertThat(html)
            .contains("You won the Friday Blitz Arena")
            .contains("Your prize of \$40.00 is on your balance.")
            .contains(">Open wallet</a>")
            .contains("href=\"https://playinchess.com/wallet\"")
    }

    @Test
    fun `the digest shows the week, what is coming and how to turn it off`() {
        val html =
            render(
                "weekly-digest",
                "nickname" to "zugzwang_zoe",
                "weekLabel" to "Nov 9 – Nov 15, 2026",
                "played" to 5,
                "wins" to 3,
                "losses" to 1,
                "draws" to 1,
                "rating" to 1514,
                "ratingChange" to "+14",
                "net" to "+\$12.50",
                "tournaments" to
                    listOf(
                        WeeklyDigestTournamentLine(
                            name = "Friday Blitz Arena",
                            startsAt = "Fri, Nov 20 · 18:00 UTC",
                            prizeFund = "\$250 prize fund",
                            url = "https://playinchess.com/tournament/t1",
                        ),
                    ),
                "ctaUrl" to "https://playinchess.com/",
                "settingsUrl" to "https://playinchess.com/settings",
            )

        assertBranded(html)
        assertThat(html)
            .contains("3W · 1L · 1D")
            .contains("Friday Blitz Arena")
            .contains(">Play now</a>")
            .contains("Turn it off")
            .contains("href=\"https://playinchess.com/settings\"")
    }

    @Test
    fun `a losing week shows its net in red, not in the winning green`() {
        val html =
            render(
                "weekly-digest",
                "nickname" to "zugzwang_zoe",
                "weekLabel" to "Nov 9 – Nov 15, 2026",
                "played" to 2,
                "wins" to 0,
                "losses" to 2,
                "draws" to 0,
                "rating" to 1490,
                "ratingChange" to "-10",
                "net" to "-\$5.00",
                "tournaments" to emptyList<WeeklyDigestTournamentLine>(),
                "ctaUrl" to "https://playinchess.com/",
                "settingsUrl" to "https://playinchess.com/settings",
            )

        assertThat(html).contains("color:#FD6746;\">-\$5.00<")
    }

    @Test
    fun `the plain-text part keeps every link and drops what only the HTML needs`() {
        val text = MailText.from(render("registration", "url" to CONFIRM_URL))

        assertThat(text)
            .contains("Confirm your email")
            .contains("Confirm email: $CONFIRM_URL")
            .contains("info@playinchess.com")
            .doesNotContain("<")
            .doesNotContain("One tap to confirm")
            .doesNotContain("Button not working")
    }

    private fun assertBranded(html: String) {
        assertThat(html)
            .contains("https://playinchess.com/icons/Icon-192.png")
            .contains("mailto:info@playinchess.com")
            .contains("#E3B172")
            .doesNotContain(" th:", "xmlns:th")
            .doesNotContain("Calibri", "calibri")
    }

    private fun render(template: String, vararg variables: Pair<String, Any>): String {
        val html =
            engine.process(
                template,
                Context(Locale.ENGLISH).apply {
                    setVariable("email", "zoe@example.com")
                    variables.forEach { (key, value) -> setVariable(key, value) }
                },
            )

        File("build/mail-preview").apply { mkdirs() }.resolve("$template.html").writeText(html)

        return html
    }

    private companion object {
        const val CONFIRM_URL = "https://playinchess.com/emailconfirm/3f2b9c"
        const val RESET_URL = "https://playinchess.com/reset-password/9a7d1e"
    }
}
