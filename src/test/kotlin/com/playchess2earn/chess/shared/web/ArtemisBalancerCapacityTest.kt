package com.playchess2earn.chess.shared.web

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * How many STOMP sessions prod's `artemis` balancer can carry (EG-506).
 *
 * The relay opens one TCP connection to the broker for every client session,
 * and in prod each of them goes through the `artemis` service: nginx, proxying
 * TCP to whichever broker is active. Every proxied session holds two of a
 * worker's connections, and two of its file descriptors, the client's side and
 * the broker's. With one worker of 1024 connections in a container of 1024
 * descriptors, the whole cluster stopped at about 505 sessions: nginx failed
 * `socket()` with EMFILE, and every player who came back after a network blip
 * got "Connection to broker closed." until a slot came free.
 *
 * The owner's target is [TARGET_SESSIONS] at the descriptor level. Read from
 * the files prod runs: `artemis/lb.nginx.conf` and the `artemis` service of
 * `docker-compose.prod.yml`, which the EG-503 stand runs too.
 */
class ArtemisBalancerCapacityTest {
    @Test
    fun `the balancer's connections hold two for each session of the target`() {
        assertThat(workerConnections() * workers())
            .describedAs("worker_connections × worker_processes in %s", BALANCER)
            .isGreaterThanOrEqualTo(2 * TARGET_SESSIONS)
    }

    /**
     * A worker needs a descriptor for every connection it holds, plus its
     * listener, its log and an upstream it is still trying after a refused
     * connect; twice the connections leaves room for all of them.
     */
    @Test
    fun `a worker may open twice as many descriptors as it holds connections`() {
        assertThat(directive("worker_rlimit_nofile")?.toLong())
            .describedAs("worker_rlimit_nofile in %s", BALANCER)
            .isNotNull()
            .isGreaterThanOrEqualTo(2 * workerConnections())
    }

    /**
     * nginx raises its workers' limit itself, soft and hard at once, and a
     * container may not raise its hard limit: without the service's own
     * `ulimits` the setrlimit fails and the workers keep the daemon's default.
     */
    @Test
    fun `the balancer's container lets the workers raise their limit that far`() {
        val nofile = balancerService()["ulimits"].asMap()["nofile"].asMap()
        val rlimit = directive("worker_rlimit_nofile")?.toLong() ?: Long.MAX_VALUE

        for (limit in listOf("soft", "hard")) {
            assertThat(nofile[limit]?.toString()?.toLongOrNull())
                .describedAs("ulimits.nofile.%s of the artemis service", limit)
                .isNotNull()
                .isGreaterThanOrEqualTo(rlimit)
        }
    }

    @Test
    fun `the balancer is the nginx that reads this configuration`() {
        assertThat(balancerService()["image"].toString()).startsWith("nginx:")
        assertThat(balancerService()["volumes"] as List<*>).contains("./$BALANCER:/etc/nginx/nginx.conf:ro")
    }

    private fun workerConnections(): Long = directive("worker_connections")?.toLong() ?: 512

    /**
     * `auto` counts as one: it is the host's CPU count, which the file does
     * not know, and nginx spreads accepted connections over its workers
     * unevenly, so one worker may end up holding most of them.
     */
    private fun workers(): Long = directive("worker_processes")?.toLongOrNull() ?: 1

    /** The value of a top-level or `events` directive, which nginx allows once. */
    private fun directive(name: String): String? {
        val values =
            Regex("""(?:^|[\s{;])$name\s+([^;\s]+)\s*;""")
                .findAll(File(BALANCER).readLines().joinToString("\n") { it.substringBefore('#') })
                .map { it.groupValues[1] }
                .toList()

        assertThat(values).describedAs("%s in %s", name, BALANCER).hasSizeLessThanOrEqualTo(1)

        return values.firstOrNull()
    }

    /**
     * The `artemis` service as `docker-compose.prod.yml` writes it. Compose's
     * own merge tags (`!reset`, `!override`) mean nothing to SnakeYAML, so
     * they are dropped before parsing.
     */
    private fun balancerService(): Map<*, *> {
        val compose = Yaml().load<Map<*, *>>(File(PROD_COMPOSE).readText().replace(Regex("!(reset|override)\\b"), ""))

        return compose["services"].asMap()["artemis"].asMap()
    }

    private fun Any?.asMap(): Map<*, *> = this as? Map<*, *> ?: emptyMap<Any, Any>()

    companion object {
        /** Concurrent STOMP sessions the cluster must carry (owner's decision, EG-506). */
        const val TARGET_SESSIONS = 10_000L

        const val BALANCER = "artemis/lb.nginx.conf"
        const val PROD_COMPOSE = "docker-compose.prod.yml"
    }
}
