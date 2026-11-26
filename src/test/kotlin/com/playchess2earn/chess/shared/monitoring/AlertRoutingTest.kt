package com.playchess2earn.chess.shared.monitoring

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * That a firing rule reaches a person (EG-465).
 *
 * The rules themselves were the easy half: before this, a firing alert showed
 * on Prometheus's `/alerts` page and on a Grafana panel, and nowhere else — so
 * a board desync at three in the morning waited for somebody to go looking.
 * These assertions pin the wiring that carries it: the scrape config knows an
 * Alertmanager, the Alertmanager has a channel, every rule says enough to act
 * on, and the channel's token is not in the repository.
 *
 * Read off the files rather than a running stack, because there is no stack to
 * run in a test — and because the files are what a deploy applies.
 */
class AlertRoutingTest {
    private val yaml = Yaml()

    private fun load(path: String): Map<*, *> = yaml.load(File(path).readText())

    private fun rules(): List<Map<*, *>> =
        (load("monitoring/alerts.yml")["groups"] as List<*>)
            .flatMap { (it as Map<*, *>)["rules"] as List<*> }
            .map { it as Map<*, *> }

    @Test
    fun `the prod scrape config sends its alerts to the alertmanager`() {
        val alerting = load("monitoring/prometheus.prod.yml")["alerting"] as Map<*, *>?
        val managers = alerting?.get("alertmanagers") as List<*>?

        assertThat(managers).describedAs("alerting.alertmanagers").isNotEmpty()
        assertThat(managers.toString()).contains("alertmanager:9093")
    }

    @Test
    fun `the alertmanager routes everything to a telegram channel, by default`() {
        val config = load("monitoring/alertmanager.yml")
        val route = config["route"] as Map<*, *>
        val receivers = config["receivers"] as List<*>

        assertThat(route["receiver"]).isEqualTo("telegram")
        assertThat(receivers).hasSizeGreaterThanOrEqualTo(1)

        val telegram = receivers.map { it as Map<*, *> }.single { it["name"] == "telegram" }

        assertThat(telegram["telegram_configs"]).describedAs("telegram_configs").isNotNull()
    }

    @Test
    fun `the channel's credentials are not in the repository`() {
        val text = File("monitoring/alertmanager.yml").readText()

        // A bot token is "<digits>:<35 or so of base64-ish>"; the chat id is a
        // bare number. Both come from the environment at container start.
        assertThat(text).describedAs("a literal bot token").doesNotContainPattern("""[0-9]{6,}:[A-Za-z0-9_-]{20,}""")
        assertThat(text).contains("bot_token_file")
    }

    @Test
    fun `a replica that stopped being scraped is an alert of its own`() {
        // Otherwise the channel is desync-only: a node that fell over says
        // nothing at all, because a dead target fires no rule about its own
        // metrics.
        val down = rules().single { it["alert"] == "ReplicaDown" }

        assertThat(down["expr"].toString()).contains("""up{job="pc2e"}""")
        assertThat(down["expr"].toString()).contains("== 0")
        assertThat(down["for"]).isEqualTo("1m")
        assertThat((down["labels"] as Map<*, *>)["severity"]).isEqualTo("critical")
    }

    @Test
    fun `every rule says what happened and what to do about it`() {
        assertThat(rules()).isNotEmpty()

        rules().forEach { rule ->
            val annotations = rule["annotations"] as Map<*, *>?

            assertThat(annotations?.get("summary"))
                .describedAs("${rule["alert"]} summary")
                .isNotNull()
            assertThat(annotations?.get("description").toString())
                .describedAs("${rule["alert"]} description")
                .hasSizeGreaterThan(40)
        }
    }

    @Test
    fun `a warning posts once, while a critical alert also says when it resolved`() {
        // A one-off warning such as GameFrozenClient read as two events when
        // its resolved message followed five minutes later (EG-811).
        val config = load("monitoring/alertmanager.yml")
        val route = config["route"] as Map<*, *>
        val receivers = config["receivers"] as List<*>

        fun sendsResolved(receiver: String): Boolean =
            receivers
                .map { it as Map<*, *> }
                .single { it["name"] == receiver }
                .let { it["telegram_configs"] as List<*> }
                .map { (it as Map<*, *>)["send_resolved"] }
                .single() == true

        val warning = (route["routes"] as List<*>?)
            ?.map { it as Map<*, *> }
            ?.singleOrNull { (it["matchers"] as List<*>?).orEmpty().contains("severity=\"warning\"") }

        assertThat(warning).describedAs("a route for severity=warning").isNotNull()
        assertThat(sendsResolved(warning!!["receiver"].toString())).isFalse()
        assertThat(sendsResolved(route["receiver"].toString())).describedAs("the default (critical) receiver").isTrue()
    }

    /**
     * The stand went down for two hours on 2026-11-26 because something on the
     * host ate its memory over sixteen hours, and no rule could see the host
     * (EG-858, EG-859). node-exporter is that eye.
     */
    @Test
    fun `the host itself is scraped, and running out of memory or disk is an alert`() {
        val compose = load("docker-compose.monitoring.yml")["services"] as Map<*, *>
        val scrapes = (load("monitoring/prometheus.prod.yml")["scrape_configs"] as List<*>).map { it as Map<*, *> }
        val byName = rules().associateBy { it["alert"] }

        assertThat(compose.keys).contains("node-exporter")
        assertThat(scrapes.single { it["job_name"] == "node" }.toString()).contains("node-exporter:9100")
        assertThat(byName["HostMemoryLow"]?.get("expr").toString()).contains("node_memory_MemAvailable_bytes")
        assertThat((byName["HostMemoryLow"]?.get("labels") as Map<*, *>?)?.get("severity")).isEqualTo("critical")
        assertThat(byName["HostDiskLow"]?.get("expr").toString()).contains("node_filesystem_avail_bytes")
    }

    /** Deposits stop when the chain's node does; players should not be first to notice (EG-859). */
    @Test
    fun `a deposit monitor that stopped moving is an alert`() {
        val stalled = rules().single { it["alert"] == "CryptoChainSyncStalled" }

        assertThat(stalled["expr"].toString()).contains("pc2e_crypto_sync_age_seconds")
        assertThat((stalled["labels"] as Map<*, *>)["severity"]).isEqualTo("critical")
    }

    /** A deposit the second chain source contradicts is never credited, and a person must look (EG-860). */
    @Test
    fun `a deposit the second chain source contradicts is a critical alert`() {
        val mismatch = rules().single { it["alert"] == "CryptoDepositContradicted" }

        assertThat(mismatch["expr"].toString()).contains("pc2e_crypto_deposit_verifications_total").contains("MISMATCH")
        assertThat((mismatch["labels"] as Map<*, *>)["severity"]).isEqualTo("critical")
    }
}

