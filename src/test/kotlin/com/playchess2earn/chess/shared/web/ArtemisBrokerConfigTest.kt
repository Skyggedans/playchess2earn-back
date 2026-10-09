package com.playchess2earn.chess.shared.web

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What prod's Artemis brokers let each login do (EG-534), and how long they
 * keep a quiet client connected (EG-512).
 *
 * The relay's client sessions and its system session log in as different
 * users (`pc2e-client` and the system user, role `amq`). A client session
 * only ever subscribes: whatever the application's STOMP rules let through,
 * the broker itself refuses it a publication, so no client frame can fan out
 * to both replicas like a server frame. The subscription needs the address
 * created and, on UNSUBSCRIBE, removed again with its queue; without
 * `deleteAddress` Artemis answers the UNSUBSCRIBE with an ERROR, and the
 * client's socket dies.
 *
 * Wildcard routing is off: no destination of ours is a pattern, and a
 * `/topic/#` subscription would otherwise hear every topic on the broker.
 */
class ArtemisBrokerConfigTest {
    @ParameterizedTest
    @ValueSource(strings = [PRIMARY, BACKUP])
    fun `a client session may subscribe and nothing more`(broker: String) {
        assertThat(permissionsOf(broker, CLIENT_ROLE))
            .containsExactlyInAnyOrder("createAddress", "deleteAddress", "createNonDurableQueue", "deleteNonDurableQueue", "consume")
    }

    @ParameterizedTest
    @ValueSource(strings = [PRIMARY, BACKUP])
    fun `the server's own session may publish and manage`(broker: String) {
        assertThat(permissionsOf(broker, SYSTEM_ROLE)).contains("send", "manage", "createAddress", "consume")
    }

    @ParameterizedTest
    @ValueSource(strings = [PRIMARY, BACKUP])
    fun `a wildcard address routes nowhere`(broker: String) {
        val routing =
            parse(broker)
                .getElementsByTagName("wildcard-addresses")
                .elements()
                .flatMap { it.getElementsByTagName("routing-enabled").elements() }

        assertThat(routing.map { it.textContent.trim() }).containsExactly("false")
    }

    /**
     * How long the broker keeps a client's connection through silence (EG-512).
     *
     * The relay's connection for a client socket carries only its SUBSCRIBEs
     * and heart-beats; moves, commands and chat go to `/app` and never touch
     * it. So nothing but the heart-beat keeps an active player's connection
     * alive, and a hidden Chrome tab fires its timers once a minute. Three
     * minutes covers that three times over; a client that never heart-beats
     * gets the same, and one asking for an hour's interval cannot hold a
     * half-open connection that long (EG-506).
     *
     * [termsFor] is Artemis 2.44's rule (StompFrameHandlerV11.HeartBeater),
     * which the EG-503 stand confirms end to end.
     */
    @ParameterizedTest
    @CsvSource(
        "$PRIMARY, 15000",
        "$BACKUP, 15000",
        "$PRIMARY, 0",
        "$BACKUP, 0",
        "$PRIMARY, 10000",
        "$PRIMARY, 3600000",
    )
    fun `a client's connection outlives three minutes of silence and no more`(
        broker: String,
        clientPing: Long,
    ) {
        assertThat(termsFor(broker, clientPing).ttl).isEqualTo(180_000)
    }

    @ParameterizedTest
    @ValueSource(strings = [PRIMARY, BACKUP])
    fun `the web client keeps its 15 s heart-beat`(broker: String) {
        assertThat(termsFor(broker, clientPing = 15_000).pingAsked).isEqualTo(15_000)
    }

    @Test
    fun `the primary and the backup agree on who may do what`() {
        for (section in listOf("security-settings", "wildcard-addresses", "address-settings", "acceptors")) {
            assertThat(sectionOf(BACKUP, section)).describedAs(section).isEqualTo(sectionOf(PRIMARY, section))
        }
    }

    /**
     * What the broker grants a STOMP client whose CONNECT heart-beat promises a
     * frame every [clientPing] ms (0: never): the connection's TTL, and the
     * interval the CONNECTED frame asks the client to heart-beat at.
     */
    private fun termsFor(
        broker: String,
        clientPing: Long,
    ): StompTerms {
        val params = acceptorParams(broker)
        val modifier = params["heartBeatToConnectionTtlModifier"]?.toDouble() ?: 2.0
        val initial = params["connectionTtl"]?.toLong() ?: 60_000
        val min = params["connectionTtlMin"]?.toLong() ?: 1_000
        val max = params["connectionTtlMax"]?.toLong() ?: Long.MAX_VALUE

        if (clientPing == 0L) return StompTerms(initial, (initial / modifier).toLong())

        val ttl = (clientPing * modifier).toLong()

        return when {
            ttl < min -> StompTerms(min, (min / modifier).toLong())
            ttl > max -> StompTerms(max, (max / modifier).toLong())
            else -> StompTerms(ttl, clientPing)
        }
    }

    /** The query of the `artemis` acceptor's URL, the one the relay connects to. */
    private fun acceptorParams(broker: String): Map<String, String> =
        parse(broker)
            .getElementsByTagName("acceptor")
            .elements()
            .single { it.getAttribute("name") == "artemis" }
            .textContent
            .trim()
            .substringAfter('?')
            .split(';')
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    private data class StompTerms(
        val ttl: Long,
        val pingAsked: Long,
    )

    /** Every permission [role] holds, on any address match. */
    private fun permissionsOf(
        broker: String,
        role: String,
    ): List<String> =
        parse(broker)
            .getElementsByTagName("permission")
            .elements()
            .filter { permission ->
                permission
                    .getAttribute("roles")
                    .split(",")
                    .map(String::trim)
                    .contains(role)
            }.map { it.getAttribute("type") }
            .distinct()

    private fun sectionOf(
        broker: String,
        section: String,
    ): String =
        parse(broker)
            .getElementsByTagName(section)
            .elements()
            .joinToString("\n") { it.textContent.lines().joinToString("") { line -> line.trim() } + attributesOf(it) }

    /** The attributes of [element] and everything under it, so two sections compare by more than their text. */
    private fun attributesOf(element: Element): String =
        element
            .getElementsByTagName("*")
            .elements()
            .joinToString("|") { child ->
                child.tagName + (0 until child.attributes.length).joinToString(",", "[", "]") { child.attributes.item(it).toString() }
            }

    private fun parse(broker: String): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(broker))

    private fun org.w3c.dom.NodeList.elements(): List<Element> = (0 until length).map { item(it) }.filterIsInstance<Element>()

    private companion object {
        const val PRIMARY = "artemis/broker-primary.xml"
        const val BACKUP = "artemis/broker-backup.xml"
        const val CLIENT_ROLE = "pc2e-client"
        const val SYSTEM_ROLE = "amq"
    }
}
