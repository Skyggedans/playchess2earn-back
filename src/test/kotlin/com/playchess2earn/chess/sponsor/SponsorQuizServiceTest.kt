package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.QuizAnswersDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizQuestionSaveDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizSaveDto
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import java.math.BigDecimal
import java.time.Instant

/**
 * The one piece of sponsor-authored copy a player ever sees.
 *
 * Two things carry the weight here: an unread quiz never reaches anybody, and
 * the answer key never leaves the server. Everything else is bookkeeping.
 */
class SponsorQuizServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var quizzes: FakeSponsorQuizRepository
    private lateinit var questions: FakeSponsorQuizQuestionRepository
    private lateinit var codes: FakeSponsorPromoCodeRepository
    private lateinit var missionService: MissionService
    private lateinit var resolver: MissionCandidateResolver
    private lateinit var service: SponsorQuizService

    private val owner = testUser(1, "m.lindqvist")
    private val player = testUser(2, "a.holm")
    private val admin = testUser(3, "moderator")

    private var missionId: Long = 0

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = FakeSponsorCampaignRepository()
        missions = FakeSponsorMissionRepository()
        quizzes = FakeSponsorQuizRepository()
        questions = FakeSponsorQuizQuestionRepository()
        codes = FakeSponsorPromoCodeRepository()
        missionService = mock(MissionService::class.java)
        resolver = mock(MissionCandidateResolver::class.java)

        org.mockito.Mockito.doAnswer { invocation ->
            MissionCandidate(
                userId = invocation.arguments[0] as Long,
                reputation = 80,
                registeredAt = Instant.parse("2020-01-01T00:00:00Z"),
                isLocked = false,
                hasJoinedEvent = true,
            )
        }.`when`(resolver).resolve(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any())

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))

        val campaign = campaigns.save(SponsorCampaign(sponsor = brand, name = "Autumn"))

        missionId = missions.save(
            SponsorMission(
                campaign = campaign,
                template = MissionTemplate.BRAND_QUIZ,
                status = SponsorMissionStatus.ACTIVE,
                rewardType = MissionRewardType.PROMO_CODE,
                rewardAmount = BigDecimal.ZERO,
                totalBudget = BigDecimal.ZERO,
            ),
        ).id!!

        service = SponsorQuizService(
            quizRepository = quizzes,
            questionRepository = questions,
            missionRepository = missions,
            promoCodeRepository = codes,
            missionService = missionService,
            resolver = resolver,
            guard = SponsorGuard(sponsors, members),
        )
    }

    @Test
    fun `a mission nobody has written a quiz for answers with a blank one`() {
        // The author's first visit is not an error. The mission is real; the
        // quiz is simply empty.
        val blank = service.forBrand("nordwing", owner.id!!, missionId)

        assertThat(blank.title).isEmpty()
        assertThat(blank.questions).isEmpty()
        assertThat(blank.status).isEqualTo(SponsorQuizStatus.DRAFT.name)
        assertThat(blank.editable).isTrue()
    }

    @Test
    fun `a written quiz starts unread and cannot be served`() {
        write()

        assertThat(quizzes.all().single().status).isEqualTo(SponsorQuizStatus.DRAFT)

        assertThatThrownBy { service.attempt(player.id!!, missionId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such quiz")
    }

    @Test
    fun `a quiz waiting for a reviewer still cannot be served`() {
        write()
        service.submitForReview("nordwing", owner.id!!, missionId)

        assertThatThrownBy { service.attempt(player.id!!, missionId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such quiz")
    }

    @Test
    fun `an approved quiz reaches a player without its answer key`() {
        approve()

        val attempt = service.attempt(player.id!!, missionId)

        assertThat(attempt.title).isEqualTo("About Nordwing")
        assertThat(attempt.questions).hasSize(2)
        // The whole point. A quiz that shipped its own answers is one anybody
        // passes with the network tab open, and the reward is real.
        assertThat(attempt.questions).allSatisfy({ assertThat(it.correctIndex).isNull() })
    }

    @Test
    fun `editing an approved quiz sends it back to be read again`() {
        approve()

        service.save("nordwing", owner.id!!, missionId, saveDto(title = "Something else"))

        assertThat(quizzes.all().single().status).isEqualTo(SponsorQuizStatus.DRAFT)
        assertThat(quizzes.all().single().reviewedAt).isNull()
    }

    @Test
    fun `a right answer passes and tells the mission`() {
        approve()

        val result = service.grade(player.id!!, missionId, QuizAnswersDto(answers = listOf(1, 0)))

        assertThat(result.passed).isTrue()
        assertThat(result.correct).isEqualTo(2)
        assertThat(signals().single().kind).isEqualTo(MissionSignalKind.QUIZ_PASSED)
    }

    @Test
    fun `a wrong answer fails and says how many, never which`() {
        // Telling somebody which one they missed makes the quiz brute-forceable
        // one question at a time.
        approve()

        val result = service.grade(player.id!!, missionId, QuizAnswersDto(answers = listOf(0, 0)))

        assertThat(result.passed).isFalse()
        assertThat(result.correct).isEqualTo(1)
        assertThat(signals()).isEmpty()
    }

    @Test
    fun `a retry is allowed, and the mission decides whether it pays twice`() {
        approve()

        service.grade(player.id!!, missionId, QuizAnswersDto(answers = listOf(0, 0)))
        val second = service.grade(player.id!!, missionId, QuizAnswersDto(answers = listOf(1, 0)))

        assertThat(second.passed).isTrue()
    }

    @Test
    fun `a question pointing at no option is refused`() {
        assertThatThrownBy {
            service.save(
                "nordwing",
                owner.id!!,
                missionId,
                SponsorQuizSaveDto(
                    title = "Broken",
                    passScore = 1,
                    questions = listOf(
                        SponsorQuizQuestionSaveDto(
                            prompt = "Where?",
                            options = listOf("Here", "There"),
                            correctIndex = 5,
                        ),
                    ),
                ),
            )
        }.isInstanceOf(ApiException::class.java).hasMessageContaining("points at no option")
    }

    @Test
    fun `a pass mark above the number of questions is refused`() {
        assertThatThrownBy {
            service.save("nordwing", owner.id!!, missionId, saveDto(passScore = 5))
        }.isInstanceOf(ApiException::class.java).hasMessageContaining("above the number of questions")
    }

    @Test
    fun `a campaign with an unread quiz is named as blocked`() {
        write()

        assertThat(service.unreviewedIn(campaigns.all().single().id!!))
            .containsExactly(MissionTemplate.BRAND_QUIZ.name)

        approve()

        assertThat(service.unreviewedIn(campaigns.all().single().id!!)).isEmpty()
    }

    @Test
    fun `only a quiz that was submitted can be decided`() {
        write()

        assertThatThrownBy { service.approve(missionId, admin.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not waiting to be read")
    }

    @Test
    fun `a decision carries the name of whoever made it`() {
        approve()

        val quiz = quizzes.all().single()

        assertThat(quiz.reviewedByUserId).isEqualTo(admin.id)
        assertThat(quiz.reviewedAt).isNotNull()
    }

    @Test
    fun `the admin queue names the brand behind each quiz and the brand's own view does not`() {
        write()

        val submitted = service.submitForReview("nordwing", owner.id!!, missionId)
        val queued = service.pending().single()

        assertThat(queued.missionId).isEqualTo(missionId)
        assertThat(queued.brandSlug).isEqualTo("nordwing")
        assertThat(queued.brandName).isEqualTo("NORDWING")

        // The author knows whose quiz it is; only the queue is about many brands.
        val own = service.forBrand("nordwing", owner.id!!, missionId)

        assertThat(own.brandSlug).isNull()
        assertThat(own.brandName).isNull()
        assertThat(submitted.brandSlug).isNull()
    }

    private fun write() = service.save("nordwing", owner.id!!, missionId, saveDto())

    private fun approve() {
        write()
        service.submitForReview("nordwing", owner.id!!, missionId)
        service.approve(missionId, admin.id!!)
    }

    private fun saveDto(title: String = "About Nordwing", passScore: Int = 2) = SponsorQuizSaveDto(
        title = title,
        passScore = passScore,
        questions = listOf(
            SponsorQuizQuestionSaveDto(
                prompt = "Where does Nordwing fly?",
                options = listOf("Nowhere", "Scandinavia"),
                correctIndex = 1,
            ),
            SponsorQuizQuestionSaveDto(
                prompt = "What does it sponsor?",
                options = listOf("Chess", "Curling"),
                correctIndex = 0,
            ),
        ),
    )

    private fun signals(): List<MissionSignal> = mockingDetails(missionService)
        .invocations
        .filter { it.method.name == "record" }
        .map { it.arguments[0] as MissionSignal }
}
