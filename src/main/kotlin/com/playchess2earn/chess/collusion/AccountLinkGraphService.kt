package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.crypto.CryptoAddressNormalizer
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit

/** A shared value and everybody who used it. */
private data class SharedValue(
    val source: AccountLinkSource,
    val network: CryptoNetwork?,
    val value: String,
    val userIds: Set<Long>,
)

/** One combined edge after the per-source weights have been fused. */
data class WeightedLink(
    val userAId: Long,
    val userBId: Long,
    val weight: Double,
    val sources: Set<AccountLinkSource>,
)

/**
 * Builds the account-link graph: who might be the same person, and why.
 *
 * Three rules do most of the work, and each exists because of a specific way
 * this goes wrong:
 *
 * **Degree filtering, on lifetime counts.** An exchange hot wallet is the
 * funding source for thousands of unrelated customers, and a carrier's NAT is
 * the sign-in address of thousands more. Without a ceiling the first scan links
 * half the platform into one component. Lifetime rather than windowed, because
 * an address that looked personal in January and is plainly a service by June
 * has to invalidate the January edge too. Over the ceiling no pair is written
 * at all (EG-543): N accounts would make N(N−1)/2 of them.
 *
 * **Noisy-OR rather than a sum.** Four weak edges must not add up to a strong
 * one; a household and a university campus would both clear a summed floor.
 *
 * **Corroborating-only sources.** Being on the same IP, or being someone's
 * referral, is what enormous numbers of honest people have in common. Those may
 * amplify a real link and may never create one.
 */
@Service
class AccountLinkGraphService(
    private val sourceRepository: AccountLinkSourceRepository,
    private val linkRepository: AccountLinkRepository,
    private val addressRepository: CollusionAddressRepository,
    private val clusterRepository: AccountLinkClusterRepository,
    private val memberRepository: AccountLinkClusterMemberRepository,
    private val infrastructureRepository: AccountLinkInfrastructureRepository,
    private val properties: CollusionProperties,
    private val antiCheat: AntiCheatProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(AccountLinkGraphService::class.java)

    private val transactions = TransactionTemplate(transactionManager)

    /**
     * Rebuilds edges and clusters. Returns how many clusters are live afterwards.
     *
     * Deliberately not one transaction (EG-543). The shared values are written
     * [LinkProperties.writeBatch] to a transaction, each group in one statement,
     * and the clusters are then built in a transaction of their own from the
     * edges as committed. As one transaction, a scan over the EG-503 stand's
     * accounts held a connection and an ever-growing persistence context for
     * fifteen minutes and more. Call it outside any transaction, as the
     * scheduler does: inside one, every batch would join it and the scan would
     * be a single transaction again.
     */
    fun rebuild(): Int {
        if (!antiCheat.enabled || !properties.enabled) return 0

        val started = System.nanoTime()
        val scanAt = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val shared = collectSharedValues()

        val written =
            shared.chunked(properties.link.writeBatch).sumOf { batch ->
                transactions.execute { batch.sumOf { value -> write(value, scanAt) } }!!
            }

        transactions.executeWithoutResult { infrastructureRepository.unmarkUnseenSince(scanAt) }

        val (edges, clusters) =
            transactions.execute {
                val combined = combine(linkRepository.findAllBySuppressedFalseAndLastSeenAtGreaterThanEqual(scanAt))

                combined.size to cluster(combined)
            }!!

        log.info(
            "Account-link graph: {} shared value(s), {} over their cap, {} pair(s) written, {} edge(s), " +
                "{} cluster(s) in {} ms",
            shared.size,
            shared.count { isOverDegree(it, it.userIds.size) },
            written,
            edges,
            clusters,
            (System.nanoTime() - started) / 1_000_000,
        )

        return clusters
    }

    // --- sources ------------------------------------------------------------

    private fun collectSharedValues(): List<SharedValue> =
        groupAddresses(
            sourceRepository.findWithdrawalDestinations(),
            AccountLinkSource.WITHDRAWAL_TO_ADDRESS,
        ) +
            groupAddresses(
                sourceRepository.findDepositFundingSources(),
                AccountLinkSource.DEPOSIT_FROM_ADDRESS,
            ) +
            groupPlain(sourceRepository.findSessionFingerprints(), AccountLinkSource.SESSION_IP_UA) +
            groupPlain(sourceRepository.findSessionAddresses(), AccountLinkSource.SESSION_IP) +
            referralValues()

    /**
     * Groups by the *normalised* address.
     *
     * Rows whose address will not parse are dropped rather than grouped under
     * some placeholder — otherwise two unrelated malformed values would link
     * their owners to each other.
     */
    private fun groupAddresses(
        rows: List<AccountLinkRow>,
        source: AccountLinkSource,
    ): List<SharedValue> =
        rows
            .mapNotNull { row ->
                val network =
                    row.getNetwork()?.let { runCatching { CryptoNetwork.valueOf(it) }.getOrNull() }
                        ?: return@mapNotNull null
                val normalized =
                    CryptoAddressNormalizer.normalize(network, row.getRawValue())
                        ?: return@mapNotNull null

                Triple(network, normalized, row.getUserId())
            }.groupBy { it.first to it.second }
            .map { (key, rows) ->
                SharedValue(source, key.first, key.second, rows.map { it.third }.toSet())
            }.filter { it.userIds.size > 1 }

    private fun groupPlain(
        rows: List<AccountLinkRow>,
        source: AccountLinkSource,
    ): List<SharedValue> =
        rows
            .mapNotNull { row ->
                val value = row.getRawValue()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null

                value to row.getUserId()
            }.groupBy({ it.first }, { it.second })
            .map { (value, userIds) -> SharedValue(source, null, value, userIds.toSet()) }
            .filter { it.userIds.size > 1 }

    /** A referral is already a pair; it needs no grouping. */
    private fun referralValues(): List<SharedValue> =
        sourceRepository
            .findReferralEdges()
            .filter { it.getReferrerId() != it.getInviteeId() }
            .map {
                SharedValue(
                    source = AccountLinkSource.REFERRAL,
                    network = null,
                    value =
                        "${minOf(it.getReferrerId(), it.getInviteeId())}:" +
                            "${maxOf(it.getReferrerId(), it.getInviteeId())}",
                    userIds = setOf(it.getReferrerId(), it.getInviteeId()),
                )
            }

    // --- edges --------------------------------------------------------------

    /**
     * Writes one shared value: every pair of its accounts, or, over its cap,
     * the mark that it is infrastructure. Returns the pairs written.
     */
    private fun write(
        shared: SharedValue,
        scanAt: Instant,
    ): Int {
        val degree = shared.userIds.size
        val isInfrastructure = isOverDegree(shared, degree)

        recordAddress(shared, degree, isInfrastructure, scanAt)

        if (isInfrastructure) {
            markInfrastructure(shared, degree, scanAt)

            return 0
        }

        // One upsert for the whole group rather than a find and a save per pair.
        // Re-judged every scan: a value back under its cap links again, and one
        // over it is put down by [markInfrastructure].
        return linkRepository.upsertPairs(
            source = shared.source.name,
            detailValue = shared.value,
            userIds = shared.userIds.joinToString(","),
            weight = weightOf(shared.source),
            degree = degree,
            evidence = evidenceFor(shared, degree),
            seenAt = scanAt,
        )
    }

    private fun isOverDegree(
        shared: SharedValue,
        degree: Int,
    ): Boolean =
        when (shared.source) {
            AccountLinkSource.WITHDRAWAL_TO_ADDRESS -> degree > properties.link.maxDegreeToAddress
            AccountLinkSource.DEPOSIT_FROM_ADDRESS -> degree > properties.link.maxDegreeFromAddress
            AccountLinkSource.SESSION_IP_UA -> degree > properties.link.maxDegreeSessionIpUa
            AccountLinkSource.SESSION_IP -> degree > properties.link.maxDegreeSessionIp
            else -> false
        }

    private fun recordAddress(
        shared: SharedValue,
        degree: Int,
        isInfrastructure: Boolean,
        scanAt: Instant,
    ) {
        val network = shared.network ?: return

        val kind =
            when (shared.source) {
                AccountLinkSource.WITHDRAWAL_TO_ADDRESS -> CollusionAddressKind.WITHDRAWAL_TO
                AccountLinkSource.DEPOSIT_FROM_ADDRESS -> CollusionAddressKind.DEPOSIT_FROM
                else -> return
            }

        val existing = addressRepository.findByNetworkAndKindAndAddress(network, kind, shared.value)

        val row =
            existing ?: CollusionAddress(
                network = network,
                kind = kind,
                address = shared.value,
                firstSeenAt = scanAt,
            )

        row.degree = degree
        row.lastSeenAt = scanAt

        // A human override stands: an admin who said "this really is one person"
        // must not be undone by the next scan re-counting the degree.
        if (row.note == null) {
            row.suppressed = isInfrastructure
        }

        addressRepository.save(row)
    }

    /**
     * A value over its cap gets no pairs at all (EG-543). N accounts behind one
     * NAT would make N(N−1)/2 of them, every one suppressed, and 1194 on the
     * EG-503 stand's gateway made 712k per source. Instead the pairs written
     * while the value was still under its cap are put down in one statement,
     * and a sign-in value leaves one row saying why; an address has its own
     * already ([recordAddress]).
     */
    private fun markInfrastructure(
        shared: SharedValue,
        degree: Int,
        scanAt: Instant,
    ) {
        if (shared.network == null) {
            infrastructureRepository.mark(shared.source.name, shared.value, degree, scanAt)
        }

        val suppressed =
            linkRepository.suppressAll(shared.source.name, shared.value, degree, evidenceFor(shared, degree))

        if (suppressed > 0) {
            log.info(
                "Account-link graph: {} pair(s) on one {} value suppressed as infrastructure",
                suppressed,
                shared.source,
            )
        }
    }

    private fun weightOf(source: AccountLinkSource): Double =
        when (source) {
            AccountLinkSource.WITHDRAWAL_TO_ADDRESS -> properties.link.weightWithdrawalToAddress
            AccountLinkSource.DEPOSIT_FROM_ADDRESS -> properties.link.weightDepositFromAddress
            AccountLinkSource.SESSION_IP_UA -> properties.link.weightSessionIpUa
            AccountLinkSource.SESSION_IP -> properties.link.weightSessionIp
            AccountLinkSource.REFERRAL -> properties.link.weightReferral
            AccountLinkSource.DEVICE_TOKEN -> properties.link.weightDevice
        }

    /** Human-readable, and deliberately without the raw value — that lives in its own column. */
    private fun evidenceFor(
        shared: SharedValue,
        degree: Int,
    ): String = "${shared.source.title}, shared by $degree account(s)"

    // --- fusion -------------------------------------------------------------

    /**
     * Fuses every edge between a pair into one weight by noisy-OR, and drops
     * pairs held together only by corroborating sources.
     */
    internal fun combine(edges: List<AccountLink>): List<WeightedLink> =
        edges
            .groupBy { it.userAId to it.userBId }
            .mapNotNull { (pair, links) ->
                val hasOriginating = links.any { !it.source.isCorroboratingOnly }

                if (!hasOriginating) return@mapNotNull null

                val combined = 1.0 - links.fold(1.0) { acc, link -> acc * (1.0 - link.weight) }

                WeightedLink(
                    userAId = pair.first,
                    userBId = pair.second,
                    weight = combined,
                    sources = links.map { it.source }.toSet(),
                )
            }.filter { it.weight >= properties.link.floor }

    // --- clustering ---------------------------------------------------------

    private fun cluster(links: List<WeightedLink>): Int {
        if (links.isEmpty()) return 0

        val parent = HashMap<Long, Long>()

        fun find(x: Long): Long {
            var root = x

            while (parent[root] != null && parent[root] != root) {
                root = parent[root]!!
            }

            parent[x] = root

            return root
        }

        links.forEach { link ->
            parent.putIfAbsent(link.userAId, link.userAId)
            parent.putIfAbsent(link.userBId, link.userBId)
            parent[find(link.userAId)] = find(link.userBId)
        }

        val components =
            parent.keys
                .groupBy { find(it) }
                .values
                .map { it.toSortedSet() }
        val weightByPair = links.associateBy({ it.userAId to it.userBId }, { it.weight })

        var live = 0

        components.forEach { members ->
            val topWeight =
                weightByPair
                    .filterKeys { it.first in members && it.second in members }
                    .values
                    .maxOrNull()

            if (persistCluster(members.toList(), topWeight)) live += 1
        }

        return live
    }

    internal fun persistCluster(
        members: List<Long>,
        topWeight: Double?,
    ): Boolean {
        val key = clusterKey(members)
        val existing = clusterRepository.findByClusterKey(key)

        // An oversize component is recorded and then left alone: it is almost
        // certainly infrastructure that slipped the degree filter, and refusing
        // to derive a finding from it is the honest response.
        val status =
            when {
                members.size > properties.link.maxClusterSize -> AccountLinkClusterStatus.SUPPRESSED_OVERSIZE
                existing?.status == AccountLinkClusterStatus.DISMISSED -> AccountLinkClusterStatus.DISMISSED
                else -> AccountLinkClusterStatus.ACTIVE
            }

        val cluster =
            existing ?: AccountLinkCluster(clusterKey = key, size = members.size)

        cluster.size = members.size
        cluster.topWeight = topWeight
        cluster.status = status
        cluster.modelVersion = properties.modelVersion

        val clusterId = clusterRepository.save(cluster).id!!

        memberRepository.deleteAllByClusterId(clusterId)
        // Flush BEFORE re-inserting. Both statements live in one transaction, and
        // Hibernate orders a flush by operation type — every insert first, then
        // every delete. Without this the new rows go in while the old ones are
        // still there and collide on uq_account_link_cluster_members, which for a
        // cluster whose membership has not changed is every single run. The
        // rebuild is wrapped in runCatching by its scheduler, so the whole
        // account-link graph had been failing to a one-line warning.
        memberRepository.flush()
        members.forEach { memberRepository.save(AccountLinkClusterMember(clusterId = clusterId, userId = it)) }

        return status == AccountLinkClusterStatus.ACTIVE
    }

    /** Stable across scans, so an unchanged cluster keeps its row — and its verdict. */
    private fun clusterKey(members: List<Long>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(members.sorted().joinToString(":").toByteArray())

        return bytes.joinToString("") { "%02x".format(it) }
    }
}
