package com.playchess2earn.chess.kickstarter

import org.mockito.Mockito.mock
import java.util.Optional

/** In-memory stand-ins for the Kickstarter module's repositories (EG-874). */
class FakeRefTagRepository : KickstarterRefTagRepository by mock(KickstarterRefTagRepository::class.java) {
    val rows = mutableListOf<KickstarterRefTag>()

    override fun existsByTag(tag: String): Boolean = rows.any { it.tag == tag }

    override fun findByTag(tag: String): KickstarterRefTag? = rows.firstOrNull { it.tag == tag }

    override fun findAllByInfluencerId(influencerId: Long): List<KickstarterRefTag> = rows.filter { it.influencerId == influencerId }

    override fun findByUserId(userId: Long): KickstarterRefTag? = rows.firstOrNull { it.userId == userId }

    override fun findAll(): List<KickstarterRefTag> = rows.toList()

    override fun <S : KickstarterRefTag> save(entity: S): S {
        rows += entity

        return entity
    }
}

class FakeRefClickRepository : RefClickRepository by mock(RefClickRepository::class.java) {
    val rows = mutableListOf<RefClick>()

    override fun countGroupedByTag(): List<TagCount> =
        rows
            .groupingBy { it.tag }
            .eachCount()
            .map { (tag, count) -> TagCount(tag, count.toLong()) }

    override fun <S : RefClick> save(entity: S): S {
        rows += entity

        return entity
    }
}

class FakeLaunchSubscriptionRepository : LaunchSubscriptionRepository by mock(LaunchSubscriptionRepository::class.java) {
    val rows = mutableListOf<LaunchSubscription>()

    override fun findByEmail(email: String): LaunchSubscription? = rows.firstOrNull { it.email == email }

    override fun findByConfirmTokenHash(confirmTokenHash: String): LaunchSubscription? =
        rows.firstOrNull { it.confirmTokenHash == confirmTokenHash }

    override fun countConfirmedGroupedByTag(): List<TagCount> =
        rows
            .filter { it.confirmedAt != null && it.refTag != null }
            .groupingBy { it.refTag!! }
            .eachCount()
            .map { (tag, count) -> TagCount(tag, count.toLong()) }

    override fun findAllByConfirmedAtIsNotNullOrderByConfirmedAtAscIdAsc(): List<LaunchSubscription> = rows.filter { it.confirmedAt != null }

    override fun countByConfirmedAtIsNotNull(): Long = rows.count { it.confirmedAt != null }.toLong()

    override fun <S : LaunchSubscription> save(entity: S): S {
        rows.removeIf { it.email == entity.email }
        rows += entity

        return entity
    }
}

class FakeCampaignRepository : KickstarterCampaignRepository by mock(KickstarterCampaignRepository::class.java) {
    var row: KickstarterCampaign? = null

    override fun findById(id: Long): Optional<KickstarterCampaign> = Optional.ofNullable(row)

    override fun <S : KickstarterCampaign> save(entity: S): S {
        row = entity

        return entity
    }
}

object KickstarterFakes {
    fun campaign(
        status: KickstarterCampaignStatus = KickstarterCampaignStatus.PRELAUNCH,
        url: String? = null,
    ): FakeCampaignRepository =
        FakeCampaignRepository().apply {
            row =
                KickstarterCampaign(
                    status = status,
                    kickstarterUrl = url,
                )
        }

    fun tag(
        tag: String,
        influencerId: Long? = null,
        platform: RefTagPlatform? = null,
    ): KickstarterRefTag =
        KickstarterRefTag(
            tag = tag,
            influencerId = influencerId,
            platform = platform,
        )
}

class FakeInfluencerRepository : InfluencerRepository by mock(InfluencerRepository::class.java) {
    val rows = mutableListOf<Influencer>()
    private var nextId = 1L

    override fun findByEmail(email: String): Influencer? = rows.firstOrNull { it.email == email }

    override fun findByConfirmTokenHash(confirmTokenHash: String): Influencer? = rows.firstOrNull { it.confirmTokenHash == confirmTokenHash }

    override fun findAllByOrderByCreatedAtDescIdDesc(): List<Influencer> = rows.sortedByDescending { it.id }

    override fun findAll(): List<Influencer> = rows.toList()

    override fun findById(id: Long): Optional<Influencer> = Optional.ofNullable(rows.firstOrNull { it.id == id })

    @Suppress("UNCHECKED_CAST")
    override fun <S : Influencer> save(entity: S): S {
        val saved = if (entity.id == null) entity.withId(nextId++) else entity

        rows.removeIf { it.id == saved.id }
        rows += saved

        return saved as S
    }

    private fun Influencer.withId(id: Long): Influencer =
        Influencer(
            id = id,
            nickname = nickname,
            email = email,
            status = status,
            displayName = displayName,
            country = country,
            contentLanguage = contentLanguage,
            comment = comment,
            confirmTokenHash = confirmTokenHash,
            emailConfirmedAt = emailConfirmedAt,
            agreedAt = agreedAt,
        )
}

class FakeInfluencerPlatformRepository : InfluencerPlatformRepository by mock(InfluencerPlatformRepository::class.java) {
    val rows = mutableListOf<InfluencerPlatform>()

    override fun findAllByInfluencerId(influencerId: Long): List<InfluencerPlatform> = rows.filter { it.influencerId == influencerId }

    override fun <S : InfluencerPlatform> save(entity: S): S {
        rows += entity

        return entity
    }
}

class FakePublicationRepository : InfluencerPublicationRepository by mock(InfluencerPublicationRepository::class.java) {
    val rows = mutableListOf<InfluencerPublication>()

    override fun findAllByInfluencerIdOrderByPublishedOnDesc(influencerId: Long): List<InfluencerPublication> =
        rows.filter { it.influencerId == influencerId }.sortedByDescending { it.publishedOn }

    override fun findAllByVerifiedTrue(): List<InfluencerPublication> = rows.filter { it.verified }

    private var nextId = 1L

    @Suppress("UNCHECKED_CAST")
    override fun <S : InfluencerPublication> save(entity: S): S {
        val saved =
            if (entity.id == null) {
                InfluencerPublication(
                    id = nextId++,
                    influencerId = entity.influencerId,
                    url = entity.url,
                    platform = entity.platform,
                    publishedOn = entity.publishedOn,
                    verified = entity.verified,
                )
            } else {
                entity
            }

        rows.removeIf { it.id == saved.id }
        rows += saved

        return saved as S
    }
}

class FakeTagResultRepository : KickstarterTagResultRepository by mock(KickstarterTagResultRepository::class.java) {
    val rows = mutableListOf<KickstarterTagResult>()

    override fun findByTag(tag: String): KickstarterTagResult? = rows.firstOrNull { it.tag == tag }

    override fun findAll(): List<KickstarterTagResult> = rows.toList()

    override fun <S : KickstarterTagResult> save(entity: S): S {
        rows.removeIf { it.tag == entity.tag }
        rows += entity

        return entity
    }
}

class FakePayoutRepository : KickstarterPayoutRepository by mock(KickstarterPayoutRepository::class.java) {
    val rows = mutableListOf<KickstarterPayout>()
    private var nextId = 1L

    override fun findByInfluencerId(influencerId: Long): KickstarterPayout? = rows.firstOrNull { it.influencerId == influencerId }

    override fun findAll(): List<KickstarterPayout> = rows.toList()

    override fun findById(id: Long): Optional<KickstarterPayout> = Optional.ofNullable(rows.firstOrNull { it.id == id })

    override fun delete(entity: KickstarterPayout) {
        rows.removeIf { it.influencerId == entity.influencerId }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <S : KickstarterPayout> save(entity: S): S {
        val saved = if (entity.id == null) KickstarterPayout(id = nextId++, influencerId = entity.influencerId, amountCents = entity.amountCents) else entity

        rows.removeIf { it.influencerId == saved.influencerId }
        rows += saved

        return saved as S
    }
}

class FakeKickstarterContentRepository : KickstarterContentRepository by mock(KickstarterContentRepository::class.java) {
    private var row: KickstarterContent? = null

    fun current(): KickstarterContent? = row

    override fun findById(id: Long): Optional<KickstarterContent> = Optional.ofNullable(row)

    override fun <S : KickstarterContent> save(entity: S): S {
        row = entity

        return entity
    }
}

class FakeKickstarterVoteRepository : KickstarterVoteRepository by mock(KickstarterVoteRepository::class.java) {
    val rows = mutableListOf<KickstarterVote>()

    override fun findByPollKeyAndVoterKey(
        pollKey: String,
        voterKey: String,
    ): KickstarterVote? = rows.firstOrNull { it.pollKey == pollKey && it.voterKey == voterKey }

    override fun findAllByPollKey(pollKey: String): List<KickstarterVote> = rows.filter { it.pollKey == pollKey }

    override fun <S : KickstarterVote> save(entity: S): S {
        rows += entity

        return entity
    }
}

/** The campaign row with the landing's subscriber counter set. */
fun KickstarterCampaign.withCounter(
    isShown: Boolean,
    threshold: Long,
): KickstarterCampaign =
    KickstarterCampaign(
        status = status,
        kickstarterUrl = kickstarterUrl,
        showSubscriberCount = isShown,
        subscriberCountThreshold = threshold,
    )

class FakeBackerRepository : BackerRepository by mock(BackerRepository::class.java) {
    val rows = mutableListOf<Backer>()
    private var nextId = 1L

    override fun findByEmail(email: String): Backer? = rows.firstOrNull { it.email == email }

    override fun findByLinkedUserId(linkedUserId: Long): Backer? = rows.firstOrNull { it.linkedUserId == linkedUserId }

    override fun findAllByLinkedUserIdIn(linkedUserIds: Collection<Long>): List<Backer> = rows.filter { it.linkedUserId in linkedUserIds }

    override fun findAllByIsActiveTrueAndShowPubliclyTrue(): List<Backer> = rows.filter { it.isActive && it.showPublicly }

    override fun findAll(): List<Backer> = rows.toList()

    override fun findById(id: Long): Optional<Backer> = Optional.ofNullable(rows.firstOrNull { it.id == id })

    @Suppress("UNCHECKED_CAST")
    override fun <S : Backer> save(entity: S): S {
        val saved =
            if (entity.id == null) {
                Backer(
                    id = nextId++,
                    email = entity.email,
                    name = entity.name,
                    tier = entity.tier,
                    amountCents = entity.amountCents,
                    pledgeStatus = entity.pledgeStatus,
                    isActive = entity.isActive,
                    backedAt = entity.backedAt,
                    linkedUserId = entity.linkedUserId,
                    showPublicly = entity.showPublicly,
                    publicName = entity.publicName,
                )
            } else {
                entity
            }

        rows.removeIf { it.id == saved.id }
        rows += saved

        return saved as S
    }
}

class FakeBackerLinkCodeRepository : BackerLinkCodeRepository by mock(BackerLinkCodeRepository::class.java) {
    val rows = mutableListOf<BackerLinkCode>()

    override fun findByUserId(userId: Long): BackerLinkCode? = rows.firstOrNull { it.userId == userId }

    override fun delete(entity: BackerLinkCode) {
        rows.removeIf { it.userId == entity.userId }
    }

    override fun <S : BackerLinkCode> save(entity: S): S {
        rows.removeIf { it.userId == entity.userId }
        rows += entity

        return entity
    }
}

class FakeBackerBadgeTierRepository : BackerBadgeTierRepository by mock(BackerBadgeTierRepository::class.java) {
    val rows = mutableListOf<BackerBadgeTier>()

    override fun findAll(): List<BackerBadgeTier> = rows.toList()

    override fun deleteAll() = rows.clear()

    override fun <S : BackerBadgeTier> save(entity: S): S {
        rows += entity

        return entity
    }
}
