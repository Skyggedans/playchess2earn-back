package com.playchess2earn.chess.kickstarter

import org.mockito.Mockito.mock
import java.util.Optional

/** In-memory stand-ins for the Kickstarter module's repositories (EG-874). */
class FakeRefTagRepository : KickstarterRefTagRepository by mock(KickstarterRefTagRepository::class.java) {
    val rows = mutableListOf<KickstarterRefTag>()

    override fun existsByTag(tag: String): Boolean = rows.any { it.tag == tag }

    override fun findByTag(tag: String): KickstarterRefTag? = rows.firstOrNull { it.tag == tag }

    override fun findAllByInfluencerId(influencerId: Long): List<KickstarterRefTag> = rows.filter { it.influencerId == influencerId }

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

    override fun findAllByConfirmedAtIsNotNullOrderByIdAsc(): List<LaunchSubscription> = rows.filter { it.confirmedAt != null }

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
