package com.playchess2earn.chess.shared.geo

import com.maxmind.db.CHMCache
import com.maxmind.db.Reader
import com.maxmind.geoip2.DatabaseReader
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * IP to country, from a local MaxMind GeoLite2 database.
 *
 * The file is maintained by a `geoipupdate` sidecar on a shared volume, so the
 * MaxMind licence key never enters this process and no tar/checksum/atomic-rename
 * logic lives in Kotlin. All this has to do is notice the file changed.
 *
 * A missing or unreadable database resolves everything to null, which
 * [GeoPolicy] turns into `geo.on-resolution-failure`. That is invisible in
 * behaviour when it fails open, which is exactly why the `geo.database.loaded`
 * gauge exists — it is the only way an operator finds out.
 *
 * Every replica holds its own reader, so every replica reloads on its own
 * (EG-522), and `geo.database.build.time` says which database each one has.
 */
@Component
class MaxMindCountryResolver(
    private val properties: GeoProperties,
    meterRegistry: MeterRegistry,
) : CountryResolver {
    private val log = LoggerFactory.getLogger(javaClass)

    private val reader = AtomicReference<DatabaseReader?>()
    private val loadedAt = AtomicLong(0)

    init {
        Gauge
            .builder("geo.database.loaded") { if (reader.get() != null) 1.0 else 0.0 }
            .description("1 when the GeoIP database is loaded, 0 when geo resolution is inert")
            .register(meterRegistry)
        Gauge
            .builder("geo.database.build.time") { builtAt() }
            .description("When the GeoIP database this replica has loaded was built, 0 when none is loaded")
            .baseUnit("seconds")
            .register(meterRegistry)

        reload()
    }

    /** When the loaded database was built, in epoch seconds; 0 with none loaded. */
    private fun builtAt(): Double {
        val database = reader.get() ?: return 0.0

        return database.metadata.buildDate.time / 1000.0
    }

    override fun countryOf(ip: String?): String? {
        val database = reader.get() ?: return null
        val address = runCatching { InetAddress.getByName(ip ?: return null) }.getOrNull() ?: return null

        // A private or unknown address simply is not in the database; that is a
        // miss, not a fault.
        return runCatching { database.country(address).country.isoCode?.uppercase() }.getOrNull()
    }

    /**
     * Picks up a database the sidecar rewrote. Without this the process keeps
     * whatever mapping it started with until the next restart.
     *
     * On every replica, with no cluster lock: the reader lives in this JVM's
     * memory, so a lock let one replica reload while the other kept its old
     * database -- or none, when the first file appeared after boot -- and the
     * two answered the same address differently (EG-522). The check is one
     * mtime read, and a second reload of the same file changes nothing.
     */
    @Scheduled(fixedDelayString = "\${geo.reload-check:PT1H}")
    fun reloadIfChanged() {
        val file = File(properties.databasePath)

        if (!file.isFile) return
        if (file.lastModified() == loadedAt.get()) return

        reload()
    }

    private fun reload() {
        val file = File(properties.databasePath)

        if (!file.isFile || !file.canRead()) {
            log.warn("GeoIP database not readable at {} — geo resolution is inert", file)
            reader.getAndSet(null)?.close()

            return
        }

        runCatching {
            DatabaseReader
                .Builder(file)
                // Memory-mapped: a ~6MB database costs no heap and needs no warm-up.
                .fileMode(Reader.FileMode.MEMORY_MAPPED)
                .withCache(CHMCache())
                .build()
        }.onSuccess { fresh ->
            reader.getAndSet(fresh)?.close()
            loadedAt.set(file.lastModified())
            log.info("GeoIP database loaded from {}", file)
        }.onFailure { error ->
            log.error("GeoIP database at {} is unreadable — geo resolution is inert", file, error)
            reader.getAndSet(null)?.close()
        }
    }
}
