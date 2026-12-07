package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.BackerWallEntryDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class BackerServiceTest {
    private val backers = FakeBackerRepository()
    private val codes = FakeBackerLinkCodeRepository()
    private val badgeTiers = FakeBackerBadgeTierRepository()
    private val mails = mutableListOf<SendEmailEvent>()
    private val events = ApplicationEventPublisher { mails += it as SendEmailEvent }
    private val worn = mutableMapOf<Long, String?>()
    private var now = Instant.parse("2027-03-01T10:00:00Z")
    private val clock: Clock get() = Clock.fixed(now, ZoneOffset.UTC)

    private val service: BackerService
        get() =
            BackerService(
                backers = backers,
                codes = codes,
                badgeTiers = badgeTiers,
                nicknames = { id -> "player$id" },
                badgeWriter = { userId, label, _ -> worn[userId] = label },
                limiter = { _, _ -> },
                events = events,
                clock = clock,
            )

    private val report =
        """
        Backer Name,Email,Reward Title,Pledge Amount,Pledge Status,Backing Date
        Ana Silva,Ana@Example.com,Early bird,"$149.00",collected,2027-02-01 10:00
        Bo Chen,bo@example.com,Club pack,$499.00,collected,2027-02-02 11:00
        Cy Dorn,cy@example.com,Early bird,$149.00,dropped,2027-02-03 12:00
        """.trimIndent()

    private fun codeFromMail(): String = mails.last().email.variables["code"] as String

    @Test
    fun `an import creates one backer per email, active or not by its pledge status`() {
        val result = service.import(report)

        assertThat(result.created).isEqualTo(3)
        assertThat(backers.rows.map { it.email }).containsExactlyInAnyOrder("ana@example.com", "bo@example.com", "cy@example.com")
        assertThat(backers.rows.single { it.email == "bo@example.com" }.amountCents).isEqualTo(49_900)
        assertThat(backers.rows.single { it.email == "cy@example.com" }.isActive).isFalse()
    }

    @Test
    fun `importing the same report twice changes nothing, and a re-import updates by email`() {
        service.import(report)
        val again = service.import(report)

        assertThat(again.created).isZero()
        assertThat(backers.rows).hasSize(3)

        service.import(report.replace("Club pack,\$499.00", "Founders,\$999.00"))

        assertThat(backers.rows.single { it.email == "bo@example.com" }.tier).isEqualTo("Founders")
        assertThat(backers.rows).hasSize(3)
    }

    @Test
    fun `a re-import keeps the account link and the wall choice`() {
        service.import(report)
        linkAna(userId = 7)
        service.updateWall(userId = 7, showPublicly = true, publicName = "Ana S.")

        service.import(report)

        val ana = backers.rows.single { it.email == "ana@example.com" }

        assertThat(ana.linkedUserId).isEqualTo(7)
        assertThat(ana.showPublicly).isTrue()
    }

    @Test
    fun `a pledge that is dropped or refunded later loses the badge`() {
        service.import(report)
        linkAna(userId = 7)

        assertThat(service.badgeFor(7)).isNotNull()
        assertThat(worn[7]).isEqualTo("Kickstarter Backer")

        service.import(report.replace("Ana@Example.com,Early bird,\"\$149.00\",collected", "Ana@Example.com,Early bird,\"\$149.00\",refunded"))

        assertThat(service.badgeFor(7)).isNull()
        assertThat(worn[7]).isNull()
    }

    @Test
    fun `a badge is named by its tier when the admin set one, and generic otherwise`() {
        service.import(report)
        badgeTiers.save(BackerBadgeTier(tier = "Early bird", label = "Early Bird Backer", icon = "bird", rank = 1))
        linkAna(userId = 7)

        assertThat(service.badgeFor(7)!!.label).isEqualTo("Early Bird Backer")
        assertThat(service.badgeFor(7)!!.icon).isEqualTo("bird")

        badgeTiers.rows.clear()

        assertThat(service.badgeFor(7)!!.label).isEqualTo("Kickstarter Backer")
    }

    @Test
    fun `linking needs the code mailed to the Kickstarter email`() {
        service.import(report)
        service.requestLink(userId = 7, kickstarterEmail = "ana@example.com", ip = "1.2.3.4")

        assertThat(mails.single().email.recipient).isEqualTo("ana@example.com")
        assertThatThrownBy { service.confirmLink(userId = 7, code = "000000".takeIf { it != codeFromMail() } ?: "111111") }
            .isInstanceOf(ApiException::class.java)
        assertThat(backers.rows.single { it.email == "ana@example.com" }.linkedUserId).isNull()

        service.confirmLink(userId = 7, code = codeFromMail())

        assertThat(backers.rows.single { it.email == "ana@example.com" }.linkedUserId).isEqualTo(7)
    }

    @Test
    fun `no code is mailed for an email that is not an active backer`() {
        service.import(report)

        service.requestLink(userId = 7, kickstarterEmail = "nobody@example.com", ip = "1.2.3.4")
        service.requestLink(userId = 7, kickstarterEmail = "cy@example.com", ip = "1.2.3.4")

        assertThat(mails).isEmpty()
    }

    @Test
    fun `five wrong codes lock the attempt, even for the right one after`() {
        service.import(report)
        service.requestLink(userId = 7, kickstarterEmail = "ana@example.com", ip = "1.2.3.4")

        val right = codeFromMail()
        val wrong = if (right == "123456") "654321" else "123456"

        repeat(5) { assertThatThrownBy { service.confirmLink(7, wrong) }.isInstanceOf(ApiException::class.java) }

        assertThatThrownBy { service.confirmLink(7, right) }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `a code expires after fifteen minutes`() {
        service.import(report)
        service.requestLink(userId = 7, kickstarterEmail = "ana@example.com", ip = "1.2.3.4")

        val code = codeFromMail()

        now = now.plusSeconds(16 * 60)

        assertThatThrownBy { service.confirmLink(7, code) }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `an account whose confirmed email is a backer's is linked without a code, an unconfirmed one is not`() {
        service.import(report)

        assertThat(service.mine(userId = 9, accountEmail = "bo@example.com", isAccountEmailConfirmed = false).isLinked).isFalse()
        assertThat(service.mine(userId = 9, accountEmail = "bo@example.com", isAccountEmailConfirmed = true).isLinked).isTrue()
    }

    @Test
    fun `the wall shows only active backers who chose to be shown, by tier then date, and never an email or an amount`() {
        badgeTiers.save(BackerBadgeTier(tier = "Club pack", label = "Club Backer", icon = "club", rank = 1))
        badgeTiers.save(BackerBadgeTier(tier = "Early bird", label = "Early Bird", icon = "bird", rank = 2))
        service.import(report)
        linkAna(userId = 7)
        service.updateWall(userId = 7, showPublicly = true, publicName = null)
        backers.save(backers.rows.single { it.email == "bo@example.com" }.copy(showPublicly = true, publicName = "Bo"))
        backers.save(backers.rows.single { it.email == "cy@example.com" }.copy(showPublicly = true, publicName = "Cy"))

        val wall = service.wall(page = 0, query = null)

        assertThat(wall.entries.map { it.name }).containsExactly("Bo", "player7")
        assertThat(wall.entries.first().badgeLabel).isEqualTo("Club Backer")
        assertThat(wall.entries.last().profileNickname).isEqualTo("player7")
        assertThat(BackerWallEntryDto::class.java.declaredFields.map { it.name.lowercase() })
            .noneMatch { it.contains("email") || it.contains("amount") || it.contains("cents") }
    }

    @Test
    fun `the wall searches by name`() {
        service.import(report)
        backers.rows.toList().forEach { backers.save(it.copy(showPublicly = true)) }

        assertThat(service.wall(page = 0, query = "ana").entries.map { it.name }).containsExactly("Ana Silva")
    }

    private fun linkAna(userId: Long) {
        service.requestLink(userId = userId, kickstarterEmail = "ana@example.com", ip = "1.2.3.4")
        service.confirmLink(userId = userId, code = codeFromMail())
    }
}
