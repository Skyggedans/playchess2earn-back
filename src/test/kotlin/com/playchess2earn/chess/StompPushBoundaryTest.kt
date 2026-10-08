package com.playchess2earn.chess

import com.playchess2earn.chess.shared.web.StompPushes
import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.messaging.core.MessageSendingOperations
import java.util.regex.Pattern

/**
 * Only [StompPushes] sends a frame through a messaging template (EG-509).
 *
 * A push is best effort: while the relay has no broker it is refused, and a
 * refusal thrown at its caller answered a REST call 500 after its change was
 * made, aborted a disconnect's handling and left event publications behind.
 * [StompPushes] is where a refusal is dropped, counted and warned about; a
 * template called anywhere else throws it again.
 */
class StompPushBoundaryTest {
    @Test
    fun `nothing but StompPushes sends through a messaging template`() {
        // Checked on bytecode, so a call inside a lambda counts too.
        noClasses()
            .that()
            .haveNameNotMatching(Pattern.quote(StompPushes::class.java.name) + "(\\$.*)?")
            .should()
            .callMethodWhere(SENDS_THROUGH_A_TEMPLATE)
            .because("StompPushes is what makes a push best effort (EG-509)")
            .check(production)

        // A guard that matches nothing passes on anything: pin that the scan
        // holds the one allowed caller and that it does make the call. Asked
        // directly, because ArchUnit's own "should call" passes a class that
        // makes no calls at all.
        assertThat(production.get(StompPushes::class.java).methodCallsFromSelf.filter(SENDS_THROUGH_A_TEMPLATE::test))
            .isNotEmpty()
    }

    private companion object {
        val SENDING = setOf("send", "convertAndSend", "convertAndSendToUser")

        val SENDS_THROUGH_A_TEMPLATE =
            object : DescribedPredicate<JavaMethodCall>("a send through a messaging template") {
                override fun test(call: JavaMethodCall): Boolean =
                    call.target.name in SENDING && call.target.owner.isAssignableTo(MessageSendingOperations::class.java)
            }

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
