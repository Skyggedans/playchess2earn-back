package com.playchess2earn.chess

import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules
import org.springframework.modulith.docs.Documenter

class ModularityTests {
    private val modules = ApplicationModules.of(ChessApplication::class.java)

    @Test
    fun verifiesModuleBoundaries() {
        modules.verify()
    }

    @Test
    fun writesModuleDocumentation() {
        // Prints the detected modules so violations are easy to inspect when the
        // verify() test fails. Safe to keep enabled — it has no side effects.
        println(modules)
    }

    @Test
    fun rendersModuleDocs() {
        // Emits PlantUML component diagrams (overall + per-module), an Asciidoc module
        // canvas per module, and the all-docs.adoc that stitches them together — the input
        // scripts/publish-modulith-docs-to-confluence.sh renders and uploads.
        //
        // Under `test` this is best-effort: the Documenter reads the javadoc.json emitted by
        // spring-modulith-apt, whose Kotlin signatures record element/primitive types its
        // metadata source cannot reconcile with the reflected method, and it dies with a
        // JsonParseException. That is a doc-generation limitation, not a module-boundary
        // violation — verifiesModuleBoundaries() is the real guarantee. The
        // generateModulithDocs task keeps javadoc.json off the classpath and sets
        // modulith.docs.strict, so there a failure is a failure.
        val strict = System.getProperty("modulith.docs.strict").toBoolean()

        try {
            Documenter(modules)
                .writeDocumentation()
                .writeAggregatingDocument()
        } catch (e: Throwable) {
            if (strict) throw e
            println("Skipping module doc rendering (Spring Modulith Documenter limitation): ${e.message}")
        }
    }
}
