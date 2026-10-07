package com.playchess2earn.chess.shared.web

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What prod's Artemis brokers let each login do (EG-534).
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

    @Test
    fun `the primary and the backup agree on who may do what`() {
        for (section in listOf("security-settings", "wildcard-addresses", "address-settings")) {
            assertThat(sectionOf(BACKUP, section)).describedAs(section).isEqualTo(sectionOf(PRIMARY, section))
        }
    }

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
