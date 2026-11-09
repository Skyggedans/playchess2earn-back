package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.env.ConfigTreePropertySource
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The hot-wallet keys and the master mnemonic can come from files instead of
 * environment variables (EG-698).
 *
 * An environment variable is readable by `docker inspect`, `/proc/<pid>/environ`
 * and whoever reads the host's `.env`. The app imports `/run/secrets` as a
 * config tree, so a file named like the variable -- mode 0400, mounted
 * read-only -- feeds the same `${...}` placeholder, and the variable can leave
 * `.env` for good.
 */
class SecretFilesConfigTest {
    @Test
    fun `the app imports the secrets directory as an optional config tree`() {
        val imports =
            File("src/main/resources/application.yml")
                .readLines()
                .dropWhile { !it.trimStart().startsWith("import:") }
                .takeWhile { it.startsWith("    ") || it.trimStart().startsWith("import:") }
                .joinToString("\n")

        assertThat(imports).contains("optional:configtree:/run/secrets/")
    }

    @Test
    fun `a file named like the variable fills its placeholder`(
        @TempDir secrets: Path,
    ) {
        Files.writeString(secrets.resolve("ETH_HOT_WALLET_PRIVATE_KEY"), "0xfeed\n")

        val environment = StandardEnvironment()

        environment.propertySources.addLast(ConfigTreePropertySource("secrets", secrets, ConfigTreePropertySource.Option.AUTO_TRIM_TRAILING_NEW_LINE))

        assertThat(environment.resolvePlaceholders("\${ETH_HOT_WALLET_PRIVATE_KEY:}")).isEqualTo("0xfeed")
    }

    @Test
    fun `a variable still set wins over the file, so nothing changes until it is removed`(
        @TempDir secrets: Path,
    ) {
        Files.writeString(secrets.resolve("ETH_HOT_WALLET_PRIVATE_KEY"), "0xfile")

        val environment = StandardEnvironment()

        environment.propertySources.addFirst(MapPropertySource("env", mapOf("ETH_HOT_WALLET_PRIVATE_KEY" to "0xenv")))
        environment.propertySources.addLast(ConfigTreePropertySource("secrets", secrets))

        assertThat(environment.resolvePlaceholders("\${ETH_HOT_WALLET_PRIVATE_KEY:}")).isEqualTo("0xenv")
    }

    @Test
    fun `the app container mounts the secrets directory read-only`() {
        assertThat(File("docker-compose.yml").readText()).contains("./secrets:/run/secrets:ro")
    }
}
