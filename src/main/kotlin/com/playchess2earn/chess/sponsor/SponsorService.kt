package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.SponsorMemberInvitedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.BrandDto
import com.playchess2earn.chess.sponsor.dto.BrandSummaryDto
import com.playchess2earn.chess.sponsor.dto.SponsorCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMemberAddDto
import com.playchess2earn.chess.sponsor.dto.SponsorPackageDto
import com.playchess2earn.chess.sponsor.dto.SponsorPendingBrandDto
import com.playchess2earn.chess.sponsor.dto.SponsorPlacementDto
import com.playchess2earn.chess.sponsor.dto.SponsorUpdateDto
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Pageable
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date
import kotlin.random.Random

/**
 * Registering, staffing and verifying a brand.
 *
 * The invariants this service exists to keep, all from the design's board 1:
 *
 * - **At least one OWNER with a confirmed e-mail, always.** A brand nobody can
 *   speak for is a brand nobody can be asked about, and it would still be
 *   holding escrow on somebody's balance.
 * - **Exactly one billing member.** Backed by a partial unique index; the
 *   service keeps it true under ordinary use, the index keeps it true under a
 *   double submit.
 * - **Every mutation is signed.** A brand cannot act — only a member can — so
 *   each change writes a [SponsorAuditEvent] naming the actor.
 *
 * Verification is a human decision, not a KYB check: there is no identity
 * provider in this stack. [verify] is reachable only by an ADMIN.
 *
 * **Read-only at class level, and that is load-bearing.** `open-in-view` is off,
 * so a method without a transaction hands the mapper detached entities — and
 * `SponsorMember.user` is a lazy proxy, so `toMemberDto` reading a nickname
 * throws `LazyInitializationException` and the endpoint 500s. `brand` and
 * `myBrands` did exactly that, and nothing in the suite could see it: these
 * tests use in-memory fakes, which have no session to be outside of.
 * `SponsorTransactionalReadTest` is what watches this now.
 */
@Service
@Transactional(readOnly = true)
class SponsorService(
    private val sponsorRepository: SponsorRepository,
    private val sponsorMemberRepository: SponsorMemberRepository,
    private val auditRepository: SponsorAuditEventRepository,
    private val userRepository: UserRepository,
    private val guard: SponsorGuard,
    private val mapper: SponsorMapper,
    private val properties: SponsorProperties,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /** The tier catalog, straight from config. */
    fun packages(): List<SponsorPackageDto> = properties.packages.map(mapper::toPackageDto)

    /** Where a brand shows up, and which of it is built — straight from config. */
    fun placements(): List<SponsorPlacementDto> = properties.placements.map(mapper::toPlacementDto)

    fun directory(pageable: Pageable): List<com.playchess2earn.chess.sponsor.dto.SponsorDirectoryEntryDto> =
        sponsorRepository
            .findAllByStatusOrderByNameAsc(SponsorStatus.VERIFIED, pageable)
            .content
            .map(mapper::toDirectoryEntryDto)

    /**
     * Brands the caller acts for. Empty is the ordinary case, not an error.
     *
     * Read inside a transaction like everything else here — see the class note.
     */
    fun myBrands(userId: Long): List<BrandSummaryDto> =
        sponsorMemberRepository
            .findAllByUserId(userId)
            .filter { it.sponsor.status != SponsorStatus.CLOSED }
            .map { mapper.toSummaryDto(it.sponsor, it.role) }

    fun brand(slug: String, userId: Long): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)

        return mapper.toBrandDto(
            access.sponsor,
            access.member.role,
            sponsorMemberRepository.findAllBySponsorId(access.sponsor.id!!),
        )
    }

    @Transactional
    fun register(userId: Long, dto: SponsorCreateDto): BrandDto {
        val actor = userRepository.findById(userId).orElseThrow {
            ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        }

        // The founding owner also becomes the billing member, so their balance
        // is the one the brand's escrow will sit on. An unconfirmed account
        // cannot be that person.
        if (actor.emailConfirmedAt == null) {
            throw ApiException(HttpStatus.FORBIDDEN, "Confirm your e-mail before registering a brand")
        }

        val category = parseCategory(dto.category)

        val sponsor = sponsorRepository.save(
            Sponsor(
                slug = freeSlug(dto.name),
                name = dto.name.trim(),
                legalName = dto.legalName?.trim()?.takeIf { it.isNotEmpty() },
                about = dto.about?.trim()?.takeIf { it.isNotEmpty() },
                category = category,
                status = SponsorStatus.DRAFT,
                website = dto.website?.trim()?.takeIf { it.isNotEmpty() },
                headquarters = dto.headquarters?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )

        val member = sponsorMemberRepository.save(
            SponsorMember(
                sponsor = sponsor,
                user = actor,
                role = SponsorRole.OWNER,
                isBilling = true,
                acceptedAt = Date(),
            ),
        )

        audit(sponsor.id!!, userId, SponsorAuditEvent.REGISTERED, "${sponsor.name} (${sponsor.slug})")

        return mapper.toBrandDto(sponsor, member.role, listOf(member))
    }

    @Transactional
    fun update(slug: String, userId: Long, dto: SponsorUpdateDto): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.EDIT_BRAND)
        val sponsor = access.sponsor
        val sponsorId = sponsor.id!!

        // A null field means "not shown on this form", never "clear it". A
        // partial edit must not wipe what it did not carry.
        val updated = sponsorRepository.save(
            sponsor.copy(
                name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: sponsor.name,
                legalName = dto.legalName?.trim() ?: sponsor.legalName,
                about = dto.about?.trim() ?: sponsor.about,
                category = dto.category?.let(::parseCategory) ?: sponsor.category,
                website = dto.website?.trim() ?: sponsor.website,
                headquarters = dto.headquarters?.trim() ?: sponsor.headquarters,
                accent = dto.accent?.lowercase() ?: sponsor.accent,
                perkCode = dto.perkCode?.trim() ?: sponsor.perkCode,
                perkDescription = dto.perkDescription?.trim() ?: sponsor.perkDescription,
                perkValidUntil = dto.perkValidUntil?.let(::Date) ?: sponsor.perkValidUntil,
            ),
        )

        audit(sponsorId, userId, SponsorAuditEvent.UPDATED)

        return mapper.toBrandDto(
            updated,
            access.member.role,
            sponsorMemberRepository.findAllBySponsorId(sponsorId),
        )
    }

    /** Hands the brand to a reviewer. Only an owner may put the company forward. */
    @Transactional
    fun submitForReview(slug: String, userId: Long): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.OWN)

        if (access.sponsor.status != SponsorStatus.DRAFT && access.sponsor.status != SponsorStatus.REJECTED) {
            throw ApiException(HttpStatus.CONFLICT, "This brand is not waiting to be submitted")
        }

        if (access.sponsor.category.policy == SponsorCategoryPolicy.BLOCKED) {
            throw ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "We do not carry ${access.sponsor.category.name.lowercase()} brands",
            )
        }

        val updated = sponsorRepository.save(access.sponsor.copy(status = SponsorStatus.PENDING_REVIEW))

        val sponsorId = updated.id!!

        audit(sponsorId, userId, SponsorAuditEvent.SUBMITTED)

        return mapper.toBrandDto(
            updated,
            access.member.role,
            sponsorMemberRepository.findAllBySponsorId(sponsorId),
        )
    }

    /**
     * A human at PlayChess2Earn says yes. Not a KYB check — the badge on the
     * public page is worded to match what actually happened.
     */
    @Transactional
    fun verify(slug: String, adminUserId: Long): BrandDto {
        val sponsor = sponsorRepository.findBySlug(slug)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such brand")

        if (sponsor.category.policy == SponsorCategoryPolicy.BLOCKED) {
            throw ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "A ${sponsor.category.name.lowercase()} brand cannot be verified",
            )
        }

        requireBillingMember(sponsor)

        val updated = sponsorRepository.save(
            sponsor.copy(status = SponsorStatus.VERIFIED, verifiedAt = Date()),
        )

        audit(updated.id!!, adminUserId, SponsorAuditEvent.VERIFIED)

        return adminView(updated)
    }

    /** Brands waiting for a person to read them, oldest submission first. Admin only. */
    fun pendingBrands(): List<SponsorPendingBrandDto> {
        val brands = sponsorRepository.findAllByStatus(SponsorStatus.PENDING_REVIEW)

        if (brands.isEmpty()) return emptyList()

        val ids = brands.map { it.id!! }
        // Two grouped reads for the whole queue, never one pair per brand.
        val submitted = auditRepository.latestByAction(ids, SponsorAuditEvent.SUBMITTED)
            .associate { it.sponsorId to it.at?.time }
        val counts = sponsorMemberRepository.countBySponsorIds(ids).associate { it.sponsorId to it.members.toInt() }

        // Nulls last: a brand in review with no submission on record has no
        // wait to rank by, so it never jumps ahead of one that does.
        return brands
            .sortedWith(
                compareBy<Sponsor> { submitted[it.id] == null }
                    .thenBy { submitted[it.id] }
                    .thenBy { it.id },
            )
            .map { mapper.toPendingDto(it, submitted[it.id], counts[it.id] ?: 0) }
    }

    @Transactional
    fun reject(slug: String, adminUserId: Long, reason: String?): BrandDto {
        val sponsor = sponsorRepository.findBySlug(slug)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such brand")

        val updated = sponsorRepository.save(sponsor.copy(status = SponsorStatus.REJECTED))

        audit(updated.id!!, adminUserId, SponsorAuditEvent.REJECTED, reason)

        return adminView(updated)
    }

    @Transactional
    fun close(slug: String, userId: Long): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.OWN)

        val updated = sponsorRepository.save(
            access.sponsor.copy(status = SponsorStatus.CLOSED, closedAt = Date()),
        )

        val sponsorId = updated.id!!

        audit(sponsorId, userId, SponsorAuditEvent.CLOSED)

        return mapper.toBrandDto(
            updated,
            access.member.role,
            sponsorMemberRepository.findAllBySponsorId(sponsorId),
        )
    }

    @Transactional
    fun addMember(slug: String, userId: Long, dto: SponsorMemberAddDto): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.MANAGE_MEMBERS)
        val sponsor = access.sponsor
        val sponsorId = sponsor.id!!
        val role = parseRole(dto.role)

        if (sponsorMemberRepository.countBySponsorId(sponsorId) >= properties.maxMembers) {
            throw ApiException(HttpStatus.CONFLICT, "A brand may have at most ${properties.maxMembers} members")
        }

        val invitee = userRepository.findByNickname(dto.nickname.trim())
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No player called ${dto.nickname}")

        val inviteeId = invitee.id!!

        if (sponsorMemberRepository.findBySponsorIdAndUserId(sponsorId, inviteeId) != null) {
            throw ApiException(HttpStatus.CONFLICT, "${invitee.nickname} is already on this brand")
        }

        val member =
            sponsorMemberRepository.save(
                SponsorMember(
                    sponsor = sponsor,
                    user = invitee,
                    role = role,
                    isBilling = false,
                    invitedByUserId = userId,
                    // Accepted on the spot. An invitation the invitee has to accept
                    // is a notification flow, and it lands with the rest of them.
                    acceptedAt = Date(),
                ),
            )

        audit(sponsorId, userId, SponsorAuditEvent.MEMBER_ADDED, "${invitee.nickname} as ${role.name}")

        // An event, not a call into `notification`: joining a brand's team is a
        // capability the invitee did not have a second ago, and nothing else on
        // the platform would tell them.
        eventPublisher.publishEvent(
            SponsorMemberInvitedEvent(
                userId = inviteeId,
                sponsorSlug = sponsor.slug,
                sponsorName = sponsor.name,
                invitedByUserId = userId,
                role = role.name,
                memberId = member.id,
            ),
        )

        return brandView(sponsor, access.member.role)
    }

    @Transactional
    fun changeRole(slug: String, userId: Long, targetUserId: Long, roleName: String): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.MANAGE_MEMBERS)
        val sponsor = access.sponsor
        val role = parseRole(roleName)
        val target = memberOf(sponsor, targetUserId)

        if (target.role == role) {
            return brandView(sponsor, access.member.role)
        }

        // Demoting the last owner leaves nobody able to speak for the company.
        if (target.role == SponsorRole.OWNER && role != SponsorRole.OWNER) {
            requireAnotherEligibleOwner(sponsor, target)
        }

        // Billing sits on a balance a spender is responsible for. Demote the
        // billing member and the brand would be funded by somebody with no
        // standing to commit it.
        if (target.isBilling && !role.canBeBilling) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "Move billing to another member before changing ${target.user.nickname}'s role",
            )
        }

        sponsorMemberRepository.save(target.copy(role = role))

        audit(
            sponsor.id!!,
            userId,
            SponsorAuditEvent.MEMBER_ROLE_CHANGED,
            "${target.user.nickname}: ${target.role.name} → ${role.name}",
        )

        return brandView(sponsor, access.member.role)
    }

    @Transactional
    fun removeMember(slug: String, userId: Long, targetUserId: Long): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.MANAGE_MEMBERS)
        val sponsor = access.sponsor
        val target = memberOf(sponsor, targetUserId)

        if (target.isBilling) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "${target.user.nickname} holds this brand's budget — move billing first",
            )
        }

        if (target.role == SponsorRole.OWNER) {
            requireAnotherEligibleOwner(sponsor, target)
        }

        sponsorMemberRepository.delete(target)

        audit(sponsor.id!!, userId, SponsorAuditEvent.MEMBER_REMOVED, target.user.nickname)

        return brandView(sponsor, access.member.role)
    }

    /**
     * Moves the brand's escrow onto another member's balance.
     *
     * Only meaningful between campaigns: money already held stays held by
     * whoever was billing when it was reserved, which is why
     * [SponsorCampaign.fundedByUserId] captures that person rather than reading
     * this flag at settlement.
     */
    @Transactional
    fun setBilling(slug: String, userId: Long, targetUserId: Long): BrandDto {
        val access = guard.require(slug, userId, SponsorCapability.OWN)
        val sponsor = access.sponsor
        val sponsorId = sponsor.id!!
        val target = memberOf(sponsor, targetUserId)

        if (!target.role.canBeBilling) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "A ${target.role.name.lowercase()} cannot hold the brand's budget",
            )
        }

        if (target.user.emailConfirmedAt == null) {
            throw ApiException(HttpStatus.CONFLICT, "${target.user.nickname} has not confirmed their e-mail")
        }

        // Clear first, then set: the partial unique index would refuse a second
        // billing row, and clearing after setting would leave a window with two.
        // The clear is flushed on the spot: Hibernate would otherwise write both
        // UPDATEs at commit in row order, and when the target's row comes first
        // the index sees two billing rows for an instant (EG-617).
        sponsorMemberRepository.findBySponsorIdAndIsBillingTrue(sponsorId)
            ?.takeIf { it.id != target.id }
            ?.let { sponsorMemberRepository.saveAndFlush(it.copy(isBilling = false)) }

        sponsorMemberRepository.save(target.copy(isBilling = true))

        audit(sponsorId, userId, SponsorAuditEvent.BILLING_CHANGED, target.user.nickname)

        return brandView(sponsor, access.member.role)
    }

    private fun brandView(sponsor: Sponsor, myRole: SponsorRole): BrandDto {
        val sponsorId = sponsor.id!!

        return mapper.toBrandDto(
            sponsorRepository.findById(sponsorId).orElse(sponsor),
            myRole,
            sponsorMemberRepository.findAllBySponsorId(sponsorId),
        )
    }

    /** An admin is not a member, so there is no role of theirs to report. */
    private fun adminView(sponsor: Sponsor): BrandDto = mapper.toBrandDto(
        sponsor,
        SponsorRole.ANALYST,
        sponsorMemberRepository.findAllBySponsorId(sponsor.id!!),
    )

    private fun memberOf(sponsor: Sponsor, targetUserId: Long): SponsorMember =
        sponsorMemberRepository.findBySponsorIdAndUserId(sponsor.id!!, targetUserId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "That player is not on this brand")

    /**
     * There must still be an owner with a confirmed e-mail once [leaving] is
     * gone. Confirmed, not merely present: an owner we cannot reach is the same
     * problem one step later.
     */
    private fun requireAnotherEligibleOwner(sponsor: Sponsor, leaving: SponsorMember) {
        val remains = sponsorMemberRepository
            .findAllBySponsorIdAndRole(sponsor.id!!, SponsorRole.OWNER)
            .any { it.id != leaving.id && it.user.emailConfirmedAt != null }

        if (!remains) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "A brand needs an owner with a confirmed e-mail — promote somebody first",
            )
        }
    }

    private fun requireBillingMember(sponsor: Sponsor) {
        if (sponsorMemberRepository.findBySponsorIdAndIsBillingTrue(sponsor.id!!) == null) {
            throw ApiException(HttpStatus.CONFLICT, "This brand has nobody to bill")
        }
    }

    /**
     * A slug nothing else answers to. Collisions are ordinary — two companies
     * called "Nordwing" both derive `nordwing` — so this retries with a suffix
     * rather than treating it as an error. The UNIQUE index is what actually
     * arbitrates a race.
     */
    private fun freeSlug(name: String, random: Random = Random.Default): String {
        val base = SponsorSlugGenerator.derive(name, random)

        if (base !in properties.slugReserved && !sponsorRepository.existsBySlug(base)) {
            return base
        }

        repeat(SLUG_ATTEMPTS) {
            val candidate = SponsorSlugGenerator.withSuffix(base, random)

            if (candidate !in properties.slugReserved && !sponsorRepository.existsBySlug(candidate)) {
                return candidate
            }
        }

        throw ApiException(HttpStatus.CONFLICT, "Could not find a free address for that name")
    }

    private fun parseCategory(raw: String): SponsorCategory =
        SponsorCategory.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "Unknown category: $raw")

    private fun parseRole(raw: String): SponsorRole =
        SponsorRole.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "Unknown role: $raw")

    private fun audit(sponsorId: Long, actorUserId: Long?, action: String, detail: String? = null) {
        auditRepository.save(
            SponsorAuditEvent(
                sponsorId = sponsorId,
                actorUserId = actorUserId,
                action = action,
                detail = detail,
            ),
        )
    }

    private companion object {
        const val SLUG_ATTEMPTS = 5
    }
}
