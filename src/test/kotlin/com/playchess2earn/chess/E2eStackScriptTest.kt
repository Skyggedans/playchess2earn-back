package com.playchess2earn.chess

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `scripts/e2e-stack.sh` runs on the stand's CI runner, beside the real site
 * (EG-858). A web E2E job that timed out on 2026-11-25 left its stack behind,
 * and Anvil, which keeps every block it mines in memory, filled the host over
 * sixteen hours and took the site down. Whatever is left behind must not be
 * able to do that again: every container the script starts has a hard memory
 * ceiling of its own.
 */
class E2eStackScriptTest {
    private val script = File("scripts/e2e-stack.sh").readText()

    @Test
    fun `every container the stack starts has a memory ceiling`() {
        val runs = script.lines().filter { it.trimStart().startsWith("docker run ") }

        assertThat(runs).isNotEmpty().allMatch { "--memory" in it }
    }

    @Test
    fun `the chain, which grows by the second, gets the tightest ceiling`() {
        val anvil = script.substringAfter("start_container \"\$ANVIL_NAME\"").substringBefore("-- --host")

        assertThat(anvil).contains("--memory \"\$ANVIL_MEMORY\"")
        assertThat(script).contains("ANVIL_MEMORY=\"\${ANVIL_MEMORY:-1g}\"")
    }
}
