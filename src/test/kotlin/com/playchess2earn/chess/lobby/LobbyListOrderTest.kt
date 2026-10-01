package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import java.util.regex.Pattern

/**
 * The keys the lobby list is ordered by (EG-374).
 *
 * The list is paginated, so its order has to be total, or a page break can show
 * one game twice and another never; and with no choice from the viewer it has
 * to be the rank's order — `commission DESC, created_at DESC, id`, EG-371 — or
 * the "#3" beside a row is not the row's place in the list.
 * [LobbyRepositoryPagingTest] walks the pages against Postgres; these pin the
 * keys themselves, and that nothing reaches the list query without them.
 */
class LobbyListOrderTest {
    @Test
    fun `with no choice from the viewer, the list sorts by the rank's keys`() {
        assertThat(keysOf(Sort.unsorted()))
            .containsExactly("commission DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `newest first is the rank's order, the creation time named once`() {
        assertThat(keysOf(Sort.by(Sort.Order.desc("createdAt"))))
            .containsExactly("commission DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `the viewer's choice comes after the boost and before the tiebreak`() {
        assertThat(keysOf(Sort.by(Sort.Order.desc("bet"))))
            .containsExactly("commission DESC", "bet DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `a key on the creator stays a path through the association`() {
        assertThat(keysOf(Sort.by(Sort.Order.desc("creator.reputation"))))
            .containsExactly("commission DESC", "creator.reputation DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `oldest first keeps the viewer's direction and still ends on the id`() {
        assertThat(keysOf(Sort.by(Sort.Order.asc("createdAt"))))
            .containsExactly("commission DESC", "createdAt ASC", "id ASC")
    }

    @Test
    fun `a viewer cannot sort the boost below everybody else`() {
        // The boost leads whatever the viewer picks: that is what its creator
        // paid for.
        assertThat(keysOf(Sort.by(Sort.Order.asc("commission"))))
            .containsExactly("commission DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `a key the game does not carry is a bad request`() {
        // The last two are what Spring Data would read as `creator.reputation`
        // and Hibernate would not: a key has to be the path itself.
        for (key in listOf("nonsense", "creator.nonsense", "creator_reputation", "creatorReputation")) {
            assertThatThrownBy { LobbyListOrder.of(Sort.by(key)) }
                .`as`(key)
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                }
        }
    }

    @Test
    fun `the page asked for keeps its number and size`() {
        val page = LobbyListOrder.of(PageRequest.of(3, 16, Sort.by(Sort.Order.desc("bet"))))

        assertThat(page.pageNumber).isEqualTo(3)
        assertThat(page.pageSize).isEqualTo(16)
        assertThat(render(page.sort))
            .containsExactly("commission DESC", "bet DESC", "createdAt DESC", "id ASC")
    }

    @Test
    fun `only filter runs the list query, so no caller can leave the tiebreak off`() {
        // `filterInGivenOrder` takes the page's sort as the whole ORDER BY; the
        // order is total only after `filter` has wrapped it. Checked on bytecode,
        // so a call inside a lambda counts too.
        noClasses()
            .that()
            .haveNameNotMatching(Pattern.quote(LobbyRepository::class.java.name) + "(\\$.*)?")
            .should()
            .callMethod(LobbyRepository::class.java, RAW_QUERY, Pageable::class.java, LobbyFilterDto::class.java)
            .because("LobbyRepository.filter is what makes the lobby's order total (EG-374)")
            .check(production)

        // A guard that matches nothing passes on anything: pin that the scan
        // holds the one allowed caller and that it does make the call. Asked
        // directly, because ArchUnit's own "should call" passes a class that
        // makes no calls at all.
        assertThat(production.get(LobbyRepository::class.java).methodCallsFromSelf.map { it.target.name })
            .contains(RAW_QUERY)
    }

    private fun keysOf(choice: Sort): List<String> = render(LobbyListOrder.of(choice))

    private fun render(sort: Sort): List<String> = sort.toList().map { "${it.property} ${it.direction}" }

    private companion object {
        const val RAW_QUERY = "filterInGivenOrder"

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
