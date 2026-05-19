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
        // Emits PlantUML component diagrams (overall + per-module) and an
        // Asciidoc module canvas for each module under build/spring-modulith-docs/.
        Documenter(modules).writeDocumentation()
    }
}
