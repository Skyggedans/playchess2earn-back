package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.shared.config.JacksonMapper
import org.springframework.modulith.events.core.EventSerializer
import java.util.function.Supplier

/**
 * The serializer that writes and reads `event_publication.serialized_event`:
 * Modulith's own, over the application's primary mapper.
 *
 * Built by reflection because the class is package-private. Its one
 * constructor takes the mapper supplier, which is all
 * `JacksonEventSerializationConfiguration` hands it.
 */
fun modulithEventSerializer(): EventSerializer {
    val mapper = JacksonMapper().mapper()
    val constructor =
        Class
            .forName("org.springframework.modulith.events.jackson.JacksonEventSerializer")
            .getDeclaredConstructor(Supplier::class.java)
            .apply { isAccessible = true }

    return constructor.newInstance(Supplier { mapper }) as EventSerializer
}
